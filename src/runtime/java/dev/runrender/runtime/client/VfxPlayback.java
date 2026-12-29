package dev.runrender.runtime.client;

import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.model.CoordSpace;
import dev.runrender.model.Epsilons;
import dev.runrender.model.Orientation;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec.Ribbon.Style;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.*;
import dev.runrender.runtime.BlockSurfaceSweep;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.network.VfxPayloads;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.SurfaceContact;
import dev.runrender.simulation.TerrainSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.*;
import java.util.function.BooleanSupplier;

import static dev.runrender.runtime.client.VfxGeometry.color;

/** Client-side playback controller driving one Core Next SkillSession with entity/world anchoring and studio controls. */
public final class VfxPlayback {
    public static final double TICK_SECONDS = 1.0 / ThreeBeatEnvelope.TICKS_PER_SECOND;
    public static final int MIN_VFX_FPS = 120;
    public static final int SUBSTEPS_PER_TICK = MIN_VFX_FPS / (int) ThreeBeatEnvelope.TICKS_PER_SECOND;
    public static final double SUBSTEP_SECONDS = TICK_SECONDS / SUBSTEPS_PER_TICK;
    private static final BooleanSupplier LIVE_DISTORTION = DistortionPipeline::isAvailable;

    private final long id;
    private final Identifier asset;
    private final SkillDefinition definition;
    private SkillSession session;
    private final VfxGeometry geometry;
    private RibbonSpline ribbonSpline;
    private DynamicSpace space;
    private final WorkbenchAnchor editingAnchor;
    private final RenderSnapshot interp;
    private FrameInterpolator.MeshSelection meshSelection;
    private boolean deferVelocityBasis;
    private int radialEstimate = -1;
    private double cullExtent = -1;
    private RenderSnapshot[] subSnapshots = new RenderSnapshot[SUBSTEPS_PER_TICK + 1];
    private TimelineScrub timelineScrub;
    // Lazy-initialized only when CPU volumetric slicing fallback actually runs (saves ~224 KiB per non-CPU-volume VFX).
    private VolumeSlicer volumeSlicer;
    private VolumeSlicer.QuadOutput volumeQuads;
    private final Map<String, Identifier> textureCache = new HashMap<>();
    private final double[] particleBasis = new double[9];
    private final Vector3f trailForward = new Vector3f();
    private boolean farTrailLod;

    private boolean looping;
    private long serverStartTick = Long.MIN_VALUE;
    private long serverExpiryTick = Long.MAX_VALUE;
    private long simulatedServerTick;
    // A partial reconstruction is not a valid render frame. Keep its target across clock corrections.
    private long catchupTargetTick = Long.MIN_VALUE;
    private long lastCatchupGameTime = Long.MIN_VALUE;
    private boolean replaySyncedInputs;
    private boolean boundaryInputs;
    private boolean pendingStartCue;
    private boolean heldAtEnd;
    private boolean plainEntityAttachment;
    private VfxPayloads.Control pendingBeamState;
    private VfxPayloads.Control appliedBeamState;
    private VfxPayloads.Control pendingWorldPosition;
    private VfxPayloads.Control appliedWorldPosition;
    private long worldPositionTick = Long.MIN_VALUE;
    private long latestMotionTick = Long.MIN_VALUE;
    private VfxPayloads.Start castSource;

    VfxPlayback(
            long id,
            Identifier asset,
            SkillDefinition definition,
            String isolatedPhase,
            boolean loopIsolated,
            int anchorEntityId,
            boolean fromEyes,
            Vec3 origin,
            Placement placement,
            Map<String, Double> initialParams
    ) {
        this.id = id;
        this.asset = asset;
        this.definition = definition;
        this.geometry = new VfxGeometry(id);
        this.looping = loopIsolated;
        this.space = new DynamicSpace(origin, placement, anchorEntityId, fromEyes);
        this.space.bindCurrentClientLevel();
        this.editingAnchor = new WorkbenchAnchor(origin, space.viewFwdX, space.viewFwdZ);

        boolean hasOutput = false;
        for (SkillDefinition.PhaseSpec phase : definition.phases().values()) {
            for (SkillDefinition.ElementSpec el : phase.elements()) {
                if (el.visual() != null || el.emitter() != null) hasOutput = true;
                if (el.material().texture() != null) {
                    textureCache.computeIfAbsent(el.material().texture(), Identifier::parse);
                }
            }
        }
        if (!hasOutput) {
            throw new IllegalArgumentException("VDF has no visual or particle output: " + asset);
        }

        this.session = createSession(space);
        if (initialParams != null) initialParams.forEach(session::setParam);
        if (isolatedPhase != null && !isolatedPhase.isBlank()) {
            this.session.startAtPhase(isolatedPhase, true);
            this.session.setLoopIsolatedPhase(loopIsolated);
        } else {
            this.session.start();
        }
        this.interp = session.newRenderSnapshot();
        for (int i = 0; i < subSnapshots.length; i++) {
            subSnapshots[i] = session.newRenderSnapshot();
        }
        captureInitialSubSnapshots();
    }

    private SkillSession createSession(DynamicSpace target) {
        var result = SkillSession.create(definition, target);
        // An isolated preview may later cross a handoff. Each session owns its transform.
        result.setAnchorHandoffListener((from, to, anchor, wx, wy, wz) -> {
            if (target.anchorEntityId < 0) target.anchorToWorld(wx, wy, wz);
        });
        return result;
    }

    public long id() { return id; }
    public Identifier asset() { return asset; }
    public SkillDefinition definition() { return definition; }
    public VfxGeometry geometry() { return geometry; }
    public boolean isEntityAnchored() { return space.anchorEntityId >= 0; }
    boolean stopsWithTrackedEntity(int entityId) {
        return plainEntityAttachment && space.anchorEntityId == entityId && !session.isTrailingDrain();
    }
    double distanceSqTo(double x, double y, double z) {
        double dx = space.ox - x;
        double dy = space.oy - y;
        double dz = space.oz - z;
        return dx * dx + dy * dy + dz * dz;
    }
    boolean hasCpuVolumeBuffersAllocated() { return volumeSlicer != null || volumeQuads != null; }
    public boolean isPaused() { return session.state() == SkillSession.State.PAUSED; }
    public boolean isPhaseLocked() { return session.isPhaseLocked(); }
    public boolean isLooping() { return looping; }
    public String currentPhase() { return session.currentPhaseId(); }
    public double phaseTime() { return session.phaseTime(); }
    public double phaseDuration() { return session.phaseDuration(); }
    double timelineDuration() { return session.effectTimelineDuration(); }
    double timelineTime() {
        return Math.min(session.isPhaseLocked() ? session.phaseTime() : session.effectTime(), timelineDuration());
    }
    public double effectTime() { return session.effectTime(); }
    int sessionTickCount() { return session.tickCount(); }
    public SkillSession.State state() { return session.state(); }

    public List<String> phaseIds() {
        return List.copyOf(definition.phases().keySet());
    }

    public Map<String, SkillDefinition.ParamSpec> paramSpecs() {
        return definition.params();
    }

    public double paramValue(String name) {
        return session.param(name);
    }

    public double offsetX() { return space.offX; }
    public double offsetY() { return space.offY; }
    public double offsetZ() { return space.offZ; }
    public double yawOffsetDeg() { return space.yawDeg; }

    /** Apply the whole edit before replaying a paused preview; slider events can repeat a snapped value. */
    void setTransform(double dx, double dy, double dz, double yawDeg) {
        boolean rotate = space.yawDeg != yawDeg;
        if (!rotate && space.offX == dx && space.offY == dy && space.offZ == dz) return;
        cancelTimelineScrub();
        space.offX = dx;
        space.offY = dy;
        space.offZ = dz;
        if (rotate) space.setYawOffsetDeg(yawDeg);
        if (isPaused()) seekTo(session.effectTime());
    }

    public void setPositionOffset(double dx, double dy, double dz) {
        setTransform(dx, dy, dz, space.yawDeg);
    }

    public void setYawOffsetDeg(double deg) {
        setTransform(space.offX, space.offY, space.offZ, deg);
    }

    public void resetTransform() {
        setTransform(0.0, 0.0, 0.0, 0.0);
    }

    public List<String> availableSignals() {
        List<String> out = new ArrayList<>();
        SkillDefinition.PhaseSpec phase = definition.phase(session.currentPhaseId());
        for (SkillDefinition.TransitionSpec tr : phase.transitions()) {
            if (tr.trigger() == SkillDefinition.TransitionTrigger.SIGNAL && tr.signal() != null) {
                out.add(tr.signal());
            }
        }
        return out;
    }

    void throwIfFailed() {
        if (session.state() == SkillSession.State.FAILED) throw session.failure();
    }

    public boolean tick(ClientLevel level) {
        boolean synced = serverStartTick != Long.MIN_VALUE;
        long gameTime = synced ? level.getGameTime() : 0L;
        if (synced && gameTime >= serverExpiryTick) return false;
        if (synced && session.state() == SkillSession.State.COMPLETED && !replaySyncedInputs && !boundaryInputs) {
            simulatedServerTick = Math.max(simulatedServerTick, gameTime);
            return true;
        }
        space.setLevel(level);
        space.syncWithEntity(level);
        throwIfFailed();
        if (session.state() == SkillSession.State.PAUSED) {
            return true;
        }
        if (synced) {
            advanceSynced(gameTime);
        } else if (session.state() == SkillSession.State.RUNNING) {
            space.shiftTickAnchor();
            stepOneGameTickWithSubsteps(TICK_SECONDS, space.anchorEntityId >= 0);
        }
        throwIfFailed();
        return synced || session.state() == SkillSession.State.RUNNING || session.state() == SkillSession.State.PAUSED;
    }

    void syncAnchor(ClientLevel level, double forwardOffset) {
        syncAnchor(level, 0.0, 0.0, forwardOffset);
    }

    void syncAnchor(ClientLevel level, double rightOffset, double upOffset, double forwardOffset) {
        boolean offsetChanged = space.forwardOffset != forwardOffset
                || space.rightOffset != rightOffset
                || space.upOffset != upOffset;
        space.rightOffset = rightOffset;
        space.upOffset = upOffset;
        space.forwardOffset = forwardOffset;
        space.syncWithEntity(level);
        if (space.orbitMotion != null && session.tickCount() == 0) {
            space.applyOrbitSubstep(0.0, 1.0);
        }
        if (offsetChanged && session.tickCount() == 0 && serverStartTick == Long.MIN_VALUE) {
            seekSessionWithSubsteps(0.0);
        } else if (session.tickCount() == 0) {
            space.captureBothTickAnchors();
        }
    }

    void syncEntityPose(Vec3 origin, float yawDeg, float pitchDeg) {
        if (space.anchorEntityId < 0 || space.handoffFrozen || space.serverPose || space.followWorld) return;
        space.syncLivePoseYawPitch(origin.x, origin.y, origin.z, yawDeg, space.fromEyes ? pitchDeg : 0.0f);
    }

    void useFixedEntityYaw(float yaw) {
        space.fixedEntityYaw = yaw;
    }

    void useHandAnchor(boolean offHand) {
        space.useHandAnchor(offHand);
    }

    void configureOrbit(VfxPayloads.OrbitMotion orbit, Vec3 initialCenter) {
        space.configureOrbit(orbit, initialCenter);
        space.captureBothTickAnchors();
        seekSessionWithSubsteps(0.0);
    }

    void extendServerExpiry(long expiresAtGameTime) {
        this.serverExpiryTick = Math.max(this.serverExpiryTick, expiresAtGameTime);
    }

    void beginSynced(VfxPayloads.Start start, long gameTime) {
        beginSynced(start, gameTime, null);
    }

    void beginSynced(VfxPayloads.Start start, long gameTime, VfxPlayback previous) {
        // A duplicate tracking snapshot replaces the simulation, not the one-shot impulse.
        pendingStartCue = previous == null || previous.serverStartTick != start.startGameTime()
                || previous.pendingStartCue;
        heldAtEnd = start.holdAtEnd();
        plainEntityAttachment = start.anchorMode() != VfxPayloads.ANCHOR_WORLD
                && start.anchorPose() == null && start.orbit() == null;
        if (heldAtEnd) session.holdIsolatedEnd();
        castSource = start;
        serverStartTick = start.startGameTime();
        serverExpiryTick = start.expiresAtGameTime();
        simulatedServerTick = serverStartTick;
        // If the packet arrived ahead of the client clock, hide the provisional frame.
        // Rebuild t=0 once at activation so an entity that moved while waiting is sampled there.
        replaySyncedInputs = gameTime < serverStartTick;
        catchupTargetTick = replaySyncedInputs ? serverStartTick : Long.MIN_VALUE;
        lastCatchupGameTime = Long.MIN_VALUE;
        if (start.anchorPose() != null) {
            if (start.anchorPose().action() == VfxPayloads.ControlAction.WORLD_POSITION) {
                if (space.orbitMotion != null) {
                    space.freezeOrbitCenter(start.anchorPose().targetPoint());
                } else {
                    space.serverWorldMotion = true;
                    applyWorldPosition(start.anchorPose());
                }
            } else {
                applyBeamState(start.anchorPose());
            }
            space.captureBothTickAnchors();
            seekSessionWithSubsteps(0.0);
        }
        for (var input : start.history()) acceptSyncedInput(input, true);
        advanceSynced(gameTime);
    }

    void playStartCueIfDue(long gameTime, Vec3 listener) {
        if (!pendingStartCue || gameTime < serverStartTick) return;
        pendingStartCue = false;
        if (listener == null || gameTime >= serverExpiryTick || gameTime - serverStartTick > 4L || !isRenderable()) return;
        Vec3 origin = space.initialOrigin;
        ClientCameraShake.onVfxCue(asset, origin.x, origin.y, origin.z, listener.x, listener.y, listener.z);
    }

    void acceptSyncedInput(VfxPayloads.Control input) {
        acceptSyncedInput(input, false);
    }

    private void acceptSyncedInput(VfxPayloads.Control input, boolean startHistory) {
        // A world/beam pose, redirect or targeted signal can detach this effect. Preserve it
        // even if the entity leaves before this control is processed by the next simulation step.
        if (input.targetPoint() != null) plainEntityAttachment = false;
        if (input.action() == VfxPayloads.ControlAction.WORLD_POSITION) {
            if (input.gameTime() <= latestMotionTick) return; // An old moving source cannot freeze a new orbit.
            if (space.orbitMotion != null) {
                if (input.gameTime() >= worldPositionTick) {
                    worldPositionTick = input.gameTime();
                    space.freezeOrbitCenter(input.targetPoint());
                }
                return;
            }
            long latest = pendingWorldPosition == null ? worldPositionTick : pendingWorldPosition.gameTime();
            if (appliedBeamState == null && input.gameTime() >= latest) pendingWorldPosition = input;
            return;
        }
        if (input.action() == VfxPayloads.ControlAction.ANCHOR_POSE || (appliedBeamState != null
                && input.action() == VfxPayloads.ControlAction.SET_PARAM
                && input.textArg().equals(appliedBeamState.textArg()))) {
            long latest = pendingBeamState != null ? pendingBeamState.gameTime()
                    : appliedBeamState == null ? Long.MIN_VALUE : appliedBeamState.gameTime();
            if (input.gameTime() >= latest) {
                pendingBeamState = input;
                if (input.gameTime() <= simulatedServerTick) applyPendingBeamState(true);
            }
            return;
        }
        double elapsed = Math.max(0L, input.gameTime() - serverStartTick) * TICK_SECONDS;
        switch (input.action()) {
            case SIGNAL -> session.scheduleSignal(elapsed, new SignalPayload(input.textArg(), Map.of(),
                    toCoreVector(input.targetPoint()), toCoreVector(input.worldForward())));
            case SET_PARAM -> {
                // Stage size updates can target assets with no matching parameter. Nothing
                // enters the session timeline in that case, so there is nothing to rewind.
                if (!definition.params().containsKey(input.textArg())) return;
                session.scheduleParam(elapsed, input.textArg(), input.numericArg());
            }
            case MOTION -> {
                if (input.motion().epoch() < serverStartTick || input.gameTime() < latestMotionTick) return;
                latestMotionTick = input.gameTime();
                long epochOffset = input.motion().epoch() - serverStartTick;
                session.scheduleAnchorChange(elapsed, transform ->
                        ((DynamicSpace) transform).changeMotion(input, epochOffset));
            }
            case REDIRECT -> session.scheduleAnchor(elapsed + input.numericArg() * TICK_SECONDS,
                    toCoreVector(input.targetPoint()), toCoreVector(input.worldForward()), isWorldTurn(input, startHistory));
            case STOP, ANCHOR_POSE, WORLD_POSITION, EXTEND -> throw new IllegalArgumentException("Unexpected timed VFX input");
        }
        boolean atTickStart = input.action() != VfxPayloads.ControlAction.REDIRECT || input.numericArg() == 0;
        if (input.gameTime() < simulatedServerTick) replaySyncedInputs = true;
        if (input.gameTime() == simulatedServerTick && atTickStart) boundaryInputs = true;
    }

    private boolean isWorldTurn(VfxPayloads.Control turn, boolean startHistory) {
        // Stage interactions publish a world position first, then a whole-tick turn.
        // A tracking Start carries only the latest position, possibly several ticks later.
        var pose = pendingWorldPosition != null ? pendingWorldPosition : appliedWorldPosition;
        if (turn.numericArg() != 0 || pose == null) return false;
        return (startHistory && pose.gameTime() > turn.gameTime())
                || (pose.gameTime() == turn.gameTime() && pose.targetPoint().equals(turn.targetPoint()));
    }

    private static dev.runrender.model.Vec3 toCoreVector(Vec3 point) {
        return point == null ? null : new dev.runrender.model.Vec3(point.x, point.y, point.z);
    }

    // One second covers short corrections in a single update. Longer histories yield after
    // 120 fixed substeps per playback, regardless of the age of the instance.
    private static final int MAX_SYNC_TICKS_PER_UPDATE = 20;

    void advanceSynced(long gameTime) {
        // A Start packet and the client tick can land in the same game tick. Do not drain
        // a second chunk of a long replay before the clock advances.
        if (gameTime < serverStartTick || gameTime == lastCatchupGameTime) return;
        if (pendingBeamState != null && pendingBeamState.gameTime() <= gameTime) {
            applyPendingBeamState(gameTime <= simulatedServerTick);
        }
        long targetTick = Math.max(catchupTargetTick, Math.max(simulatedServerTick, gameTime));
        if (pendingWorldPosition != null && pendingWorldPosition.gameTime() <= targetTick) {
            boolean moved = applyWorldPosition(pendingWorldPosition);
            if (moved && targetTick == simulatedServerTick && !replaySyncedInputs && !session.isTrailingDrain()) {
                // No step remains to publish this correction. Duplicates must keep the previous interpolation.
                refreshAnchorFrame();
            }
            pendingWorldPosition = null;
        }
        if (boundaryInputs) {
            boundaryInputs = false;
            // A motion change can arrive after this client's tick. Flush the ordered
            // controls at dt=0 instead of hiding a long-lived instance during a rewind.
            // A competing automatic transition / completion still requires replay.
            if (!replaySyncedInputs && latestMotionTick == simulatedServerTick
                    && session.state() == SkillSession.State.RUNNING && !session.isTrailingDrain()
                    && (session.phaseTime() > Epsilons.TIME || simulatedServerTick == serverStartTick)
                    && Math.abs(session.effectTime() - (simulatedServerTick - serverStartTick) * TICK_SECONDS) <= Epsilons.TIME) {
                session.tick(0.0);
                captureInitialSubSnapshots();
            } else {
                replaySyncedInputs = true;
            }
        }
        // A forward gap does not invalidate the simulation. Only newly inserted historical
        // inputs rewind it; SkillSession retains the ordered input timeline across the reset.
        if (replaySyncedInputs) {
            seekSessionWithSubsteps(0.0);
            simulatedServerTick = serverStartTick;
            replaySyncedInputs = false;
        }
        for (int work = 0; work < MAX_SYNC_TICKS_PER_UPDATE && simulatedServerTick < targetTick
                && session.state() == SkillSession.State.RUNNING; work++) {
            space.orbitTickOffset = simulatedServerTick - serverStartTick;
            // A replay may have consumed the turn after we received the latest position.
            if (space.followWorld && appliedWorldPosition != null && worldPositionTick == simulatedServerTick + 1) {
                space.useWorldPosition(appliedWorldPosition.targetPoint());
            }
            space.shiftTickAnchor();
            if (heldAtEnd && session.phaseTime() >= session.phaseDuration()) {
                // The isolated pose is frozen; only its effect clock and timed inputs advance.
                stepOneGameTickWithSubsteps((targetTick - simulatedServerTick) * TICK_SECONDS, false);
                simulatedServerTick = targetTick;
                break;
            }
            stepOneGameTickWithSubsteps(TICK_SECONDS,
                    space.hasMotionSource() || space.orbitMotion != null,
                    simulatedServerTick + 1 == targetTick);
            simulatedServerTick++;
        }
        // Completed instances stay addressable for a late signal, but have no more work now.
        if (session.state() == SkillSession.State.COMPLETED) simulatedServerTick = targetTick;
        catchupTargetTick = simulatedServerTick < targetTick ? targetTick : Long.MIN_VALUE;
        lastCatchupGameTime = simulatedServerTick < targetTick ? gameTime : Long.MIN_VALUE;
    }

    private boolean applyWorldPosition(VfxPayloads.Control move) {
        appliedWorldPosition = move;
        worldPositionTick = move.gameTime();
        // A moving turn consumes future positions at their tick boundary, including during replay.
        if (space.followWorld ? worldPositionTick > simulatedServerTick : !space.serverWorldMotion) return false;
        return space.useWorldPosition(move.targetPoint());
    }

    private void applyPendingBeamState(boolean alreadySimulated) {
        boolean hadServerPose = space.serverPose;
        applyBeamState(pendingBeamState);
        pendingBeamState = null;
        if (alreadySimulated || hadServerPose != space.serverPose) {
            refreshAnchorFrame();
        }
    }

    private void refreshAnchorFrame() {
        // Match the anchor baseline to the refreshed geometry for every render fraction.
        space.captureBothTickAnchors();
        session.refreshSnapshot();
        captureInitialSubSnapshots();
    }

    private void applyBeamState(VfxPayloads.Control pose) {
        appliedBeamState = pose;
        if (pose.action() == VfxPayloads.ControlAction.ANCHOR_POSE) {
            space.useServerPose(pose.targetPoint(), Placement.facing(pose.worldForward()));
        } else if (space.serverPose) {
            space.serverPose = false;
            space.syncWithEntity(space.terrainLevel);
        }
        session.setSyncedParam(pose.textArg(), pose.numericArg());
    }

    public void setPaused(boolean paused) {
        cancelTimelineScrub();
        session.setPaused(paused);
    }

    public void stepTicks(int delta) {
        if (delta == 0) return;
        cancelTimelineScrub();
        boolean wasPaused = isPaused();
        if (delta > 0) {
            if (wasPaused) session.setPaused(false);
            for (int i = 0; i < delta && session.state() == SkillSession.State.RUNNING; i++) {
                stepOneGameTickWithSubsteps(TICK_SECONDS, false);
            }
            if (wasPaused) session.setPaused(true);
        } else {
            double target = Math.max(0.0, session.effectTime() + delta * TICK_SECONDS);
            seekSessionWithSubsteps(target);
            session.setLoopIsolatedPhase(looping);
            if (wasPaused) session.setPaused(true);
        }
    }

    public Vec3 worldAnchorPosition() {
        return new Vec3(anchorWorldX(), anchorWorldY(), anchorWorldZ());
    }

    double anchorWorldX() { return space.ox + space.worldOffX(); }
    double anchorWorldY() { return space.oy + space.worldOffY(); }
    double anchorWorldZ() { return space.oz + space.worldOffZ(); }

    WorkbenchAnchor editingAnchor() {
        return editingAnchor;
    }

    public boolean isFromEyes() {
        return space.fromEyes;
    }

    public void stepOneTick() {
        stepTicks(1);
    }

    public void restart() {
        cancelTimelineScrub();
        if (session.isPhaseLocked()) {
            session.startAtPhase(session.currentPhaseId(), true);
            session.setLoopIsolatedPhase(looping);
        } else {
            session.start();
        }
        captureInitialSubSnapshots();
    }

    public void isolatePhase(String phaseId, boolean lock, boolean loop) {
        if (!definition.phases().containsKey(phaseId)) return;
        cancelTimelineScrub();
        this.looping = loop;
        session.startAtPhase(phaseId, lock);
        session.setLoopIsolatedPhase(loop);
        captureInitialSubSnapshots();
    }

    public void setLooping(boolean loop) {
        if (looping != loop) cancelTimelineScrub();
        this.looping = loop;
        session.setLoopIsolatedPhase(loop);
    }

    public void seekTo(double seconds) {
        cancelTimelineScrub();
        boolean wasPaused = isPaused();
        seekSessionWithSubsteps(Math.max(0.0, seconds));
        session.setLoopIsolatedPhase(looping);
        if (wasPaused) session.setPaused(true);
    }

    void scrubTimeline(double fraction) {
        seekTo(session.effectTimeAtEffectFraction(fraction));
        session.setPaused(true); // Also pause when seeking back from a completed preview.
    }

    TimelineScrub beginTimelineScrub() {
        cancelTimelineScrub();
        if (serverStartTick != Long.MIN_VALUE || latestMotionTick != Long.MIN_VALUE || space.orbitMotion != null) return null;
        return timelineScrub = new TimelineScrub();
    }

    void cancelTimelineScrub() {
        if (timelineScrub != null) timelineScrub.cancel();
    }

    /** Private seek state is never exposed to the world renderer or the next ordinary tick. */
    final class TimelineScrub {
        private final boolean resumeAfter = session.state() == SkillSession.State.RUNNING;
        private SkillSession staging;
        private DynamicSpace stagedSpace;
        private RenderSnapshot[] stagedSnapshots;
        private double requested = Double.NaN, planned = Double.NaN, applied = Double.NaN;
        private boolean released, prefixFlushed, longSeek, zeroSeek;
        private int prefixSteps, prefixDone, sample;
        private double remainder;

        TimelineScrub() {
            session.setPaused(true);
        }

        VfxPlayback owner() { return VfxPlayback.this; }
        boolean active() { return timelineScrub == this; }
        boolean dragging() { return active() && !released; }
        boolean pending() { return Double.isFinite(requested) && requested != applied; }
        double fraction() { return requested; }

        void request(double fraction) {
            if (dragging() && Double.isFinite(fraction)) requested = Math.clamp(fraction, 0.0, 1.0);
        }

        void release(double fraction) {
            if (!dragging()) return;
            request(fraction); // GLFW can supply a final coordinate without another drag callback.
            released = true;
            if (!pending()) cancel();
        }

        void cancel() {
            if (!active()) return;
            timelineScrub = null;
            staging = null;
            stagedSpace = null;
            stagedSnapshots = null;
            if (resumeAfter) session.setPaused(false);
        }

        /** Returns true only when this slice committed a complete preview. */
        boolean advance(int maxSteps, long maxNanos) {
            if (!active() || !pending() || maxSteps <= 0) return false;
            long started = System.nanoTime();
            if (requested != planned) plan();
            for (int step = 0; step < maxSteps && System.nanoTime() - started < maxNanos; step++) {
                if (staging.state() == SkillSession.State.FAILED) {
                    cancel(); // keep the previous good preview on a replay-only failure
                    return false;
                }
                if (prefixDone < prefixSteps && staging.state() == SkillSession.State.RUNNING) {
                    staging.tick(SUBSTEP_SECONDS);
                    prefixDone++;
                    continue;
                }
                if (!prefixFlushed) {
                    prefixFlushed = true;
                    if (zeroSeek || (remainder > Epsilons.TIME && staging.state() == SkillSession.State.RUNNING)) {
                        staging.tick(zeroSeek ? 0.0 : remainder);
                        continue;
                    }
                }
                if (stagedSnapshots[sample] == null) stagedSnapshots[sample] = staging.newRenderSnapshot();
                if (longSeek && sample > 0 && staging.state() == SkillSession.State.RUNNING) {
                    // Keep the identical final tick partition used by seekSessionWithSubsteps.
                    double dt = sample == SUBSTEPS_PER_TICK
                            ? Math.max(0.0, TICK_SECONDS - SUBSTEP_SECONDS * (SUBSTEPS_PER_TICK - 1))
                            : SUBSTEP_SECONDS;
                    staging.tickBuffered(dt);
                    if (staging.state() == SkillSession.State.FAILED) {
                        cancel();
                        return false;
                    }
                }
                stagedSnapshots[sample++].copyFrom(staging.currentSnapshot());
                if (sample == stagedSnapshots.length) {
                    publish();
                    return true;
                }
            }
            return false;
        }

        private void plan() {
            double target = session.effectTimeAtEffectFraction(requested);
            longSeek = target >= TICK_SECONDS;
            double prefix = longSeek ? target - TICK_SECONDS : target;
            zeroSeek = prefix == 0.0;
            prefixSteps = (int) Math.floor(prefix / SUBSTEP_SECONDS);
            remainder = prefix - prefixSteps * SUBSTEP_SECONDS;
            if (staging == null) {
                stagedSpace = new DynamicSpace(space.initialOrigin, space.initialPlacement, space.anchorEntityId, space.fromEyes);
                staging = createSession(stagedSpace);
                stagedSnapshots = new RenderSnapshot[SUBSTEPS_PER_TICK + 1];
                prefixFlushed = true;
            }
            // A forward retarget may keep whole prefix steps, but never a fractional remainder or final tick.
            if (prefixFlushed || prefixSteps < prefixDone) {
                stagedSpace.copyLocalReplaySeed(space);
                staging.prepareReplayFrom(session);
                prefixDone = 0;
                prefixFlushed = false;
            }
            sample = 0;
            planned = requested;
        }

        private void publish() {
            SkillSession storedSession = session;
            session = staging;
            staging = storedSession;
            DynamicSpace storedSpace = space;
            space = stagedSpace;
            stagedSpace = storedSpace;
            RenderSnapshot[] storedSnapshots = subSnapshots;
            subSnapshots = stagedSnapshots;
            stagedSnapshots = storedSnapshots;
            radialEstimate = -1;
            cullExtent = -1;
            session.setPaused(true);
            applied = planned;
            if (released) cancel();
        }
    }

    VfxPlayback reloadedPreview(SkillDefinition edited) {
        cancelTimelineScrub();
        Vec3 origin = space.initialOrigin;
        Placement placement = space.initialPlacement;
        if (isEntityAnchored() && !space.handoffFrozen) {
            origin = new Vec3(space.ox, space.oy, space.oz);
            placement = space.currentPlacement();
        }
        var updated = new VfxPlayback(id, asset, edited, null, looping, space.anchorEntityId, space.fromEyes,
                origin, placement, Map.of());
        updated.setTransform(offsetX(), offsetY(), offsetZ(), yawOffsetDeg());
        updated.space.setLevel(space.terrainLevel);
        if (!updated.session.restorePreviewFrom(session, SUBSTEP_SECONDS)) return null;
        updated.captureInitialSubSnapshots();
        return updated;
    }

    public void setParam(String name, double value) {
        cancelTimelineScrub();
        session.setParam(name, value);
    }

    public boolean signal(String signalName) {
        cancelTimelineScrub();
        return session.signal(SignalPayload.of(signalName));
    }

    public void stop() {
        cancelTimelineScrub();
        pendingStartCue = false;
        session.stop();
    }

    boolean isRenderable() {
        return catchupTargetTick == Long.MIN_VALUE
                && (session.state() == SkillSession.State.RUNNING || session.state() == SkillSession.State.PAUSED);
    }

    private void captureInitialSubSnapshots() {
        radialEstimate = -1;
        cullExtent = -1;
        var curr = session.currentSnapshot();
        for (RenderSnapshot snap : subSnapshots) {
            snap.copyFrom(curr);
        }
    }

    private void stepOneGameTickWithSubsteps(double tickDuration, boolean syncSubstepPose) {
        stepOneGameTickWithSubsteps(tickDuration, syncSubstepPose, true);
    }

    private void stepOneGameTickWithSubsteps(double tickDuration, boolean syncSubstepPose, boolean captureFrame) {
        if (tickDuration <= 0.0) return;
        radialEstimate = -1;
        cullExtent = -1;
        if (captureFrame) {
            // The preceding endpoint is already the exact start sample. Its old start
            // buffer is free for this tick's final write, even after hidden replay ticks.
            RenderSnapshot scratch = subSnapshots[0];
            subSnapshots[0] = subSnapshots[SUBSTEPS_PER_TICK];
            subSnapshots[SUBSTEPS_PER_TICK] = scratch;
        }
        double baseSubDt = tickDuration / SUBSTEPS_PER_TICK;
        for (int s = 0; s < SUBSTEPS_PER_TICK; s++) {
            double subDt = (s == SUBSTEPS_PER_TICK - 1)
                    ? Math.max(0.0, tickDuration - baseSubDt * (SUBSTEPS_PER_TICK - 1))
                    : baseSubDt;
            // A world handoff owns the pose from this substep onward. Keep the orbit
            // configured so a rewind can still reconstruct the motion before the handoff.
            if (syncSubstepPose && !space.handoffFrozen) {
                double subFrac = (double) (s + 1) / SUBSTEPS_PER_TICK;
                if (space.orbitMotion != null) {
                    double tick = space.orbitTickOffset - space.orbitEpochOffset;
                    double elapsed = tickDuration == TICK_SECONDS ? (tick + subFrac) * TICK_SECONDS
                            : tick * TICK_SECONDS + subFrac * tickDuration;
                    space.applyOrbitSubstep(elapsed, subFrac);
                } else {
                    space.applySubstepFraction(subFrac);
                }
            }
            if (session.state() == SkillSession.State.RUNNING) {
                session.tickBuffered(subDt);
            }
            // A historical tick only needs its last snapshot as the next tick's baseline.
            if (captureFrame || s + 1 == SUBSTEPS_PER_TICK) subSnapshots[s + 1].copyFrom(session.currentSnapshot());
        }
    }

    // A late correction replays from cast, never from the motion active at receipt.
    // Restore the original source before SkillSession resets and consumes tick-zero inputs.
    private void rewindMotion(double targetSeconds) {
        space.anchorEntityId = castSource.anchorEntityId();
        if (castSource.anchorMode() == VfxPayloads.ANCHOR_WORLD) space.anchorEntityId = -1;
        space.orbitMotion = null;
        space.orbitEpochOffset = 0;
        space.changedMotion = false;
        space.hasLivePose = false;
        space.serverPose = false;
        space.serverWorldMotion = false;
        space.resetForReplay();
        var pose = castSource.anchorPose();
        if (castSource.orbit() != null) {
            Vec3 center = new Vec3(castSource.x(), castSource.y(), castSource.z());
            space.configureOrbit(castSource.orbit(), center);
            if (pose != null && pose.action() == VfxPayloads.ControlAction.WORLD_POSITION) {
                space.freezeOrbitCenter(pose.targetPoint());
            }
            space.syncWithEntity(space.terrainLevel);
            space.applyOrbitSubstep(0.0, 1.0);
        } else if (pose != null && pose.action() == VfxPayloads.ControlAction.WORLD_POSITION) {
            space.serverWorldMotion = true;
            var latest = appliedWorldPosition != null ? appliedWorldPosition : pose;
            space.useWorldPosition(latest.targetPoint());
        } else {
            space.syncWithEntity(space.terrainLevel);
            if (appliedBeamState != null) applyBeamState(appliedBeamState);
        }
        session.seekTo(0.0, SUBSTEP_SECONDS);
        captureInitialSubSnapshots();
        // Network catch-up calls this only at t=0, then uses its normal per-update limit.
        // A manual seek must also sample intermediate motion, not only its final pose.
        for (long i = 0; i * TICK_SECONDS < targetSeconds && session.state() == SkillSession.State.RUNNING; i++) {
            double dt = Math.min(TICK_SECONDS, targetSeconds - i * TICK_SECONDS);
            if (dt < 1e-10) break;
            space.orbitTickOffset = i;
            space.shiftTickAnchor();
            stepOneGameTickWithSubsteps(dt, space.hasMotionSource() || space.orbitMotion != null);
        }
    }

    private void seekSessionWithSubsteps(double targetSeconds) {
        if (latestMotionTick != Long.MIN_VALUE) {
            if (!Double.isFinite(targetSeconds)) throw new IllegalArgumentException("Non-finite seek");
            rewindMotion(targetSeconds);
            return;
        }
        if (targetSeconds < TICK_SECONDS) {
            if (space.orbitMotion != null) {
                space.applyOrbitSubstep(targetSeconds, 1.0);
                space.captureBothTickAnchors();
            }
            session.seekTo(targetSeconds, SUBSTEP_SECONDS);
            captureInitialSubSnapshots();
            return;
        }
        double prefix = targetSeconds - TICK_SECONDS;
        if (space.orbitMotion != null) {
            space.applyOrbitSubstep(prefix, 0.0);
            space.captureBothTickAnchors();
        }
        session.seekTo(prefix, SUBSTEP_SECONDS);
        subSnapshots[SUBSTEPS_PER_TICK].copyFrom(session.currentSnapshot());
        stepOneGameTickWithSubsteps(TICK_SECONDS, space.orbitMotion != null);
    }

    VfxGeometry extract(CameraRenderState state, float fraction) {
        return extract(state, fraction, GpuMeshCache.isGpuAvailable());
    }

    VfxGeometry extract(CameraRenderState state, float fraction, boolean useGpuMeshes) {
        return extract(state, fraction, useGpuMeshes, null);
    }

    boolean inView(PlaybackFrustum frustum) {
        // A live hand/entity pose can move after the tick snapshots. Never reject it from stale bounds.
        // The cheap inner box also avoids scanning snapshots at all for on-screen anchors.
        if (isEntityAnchored() || frustum.intersects(space.ox, space.oy, space.oz, 6)) return true;
        if (cullExtent < 0) cullExtent = measureExtent();
        return frustum.intersects(space.ox, space.oy, space.oz, cullExtent);
    }

    private double offset(double x, double y, double z) {
        return maxAbs(x - space.ox, y - space.oy, z - space.oz);
    }

    private static double maxAbs(double x, double y, double z) {
        return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
    }

    private double meshRadius(String name, boolean flip) {
        var game = Minecraft.getInstance();
        return ObjMeshCache.resolve(game == null ? null : game.getResourceManager(), texId(name), flip).boundingRadius();
    }

    /** Bound the entire tick, not just the last pose. Keep displacement and size independent
     * so interpolation, rotating bases and long trails cannot escape the box between samples. */
    private double measureExtent() {
        double reach = 0, padding = 6; // also covers the largest terrain light radius
        double maxScale = 0, maxShape = 0;
        for (var snap : subSnapshots) {
            var e = snap.elements();
            for (int i = 0; i < e.count(); i++) {
                if (!e.active(i)) continue;
                reach = Math.max(reach, offset(e.x(i), e.y(i), e.z(i)));
                double scale = maxAbs(e.scaleX(i), e.scaleY(i), e.scaleZ(i));
                if (e.visualKind(i) == FrameBuffer.KIND_MESH) {
                    // An exactly sampled curve can leave the box of its substep endpoints.
                    // Keep it visible until we have a conservative bound for that interval.
                    if (e.hasMeshPath(i)) return Double.POSITIVE_INFINITY;
                    padding = Math.max(padding, scale * meshRadius(e.meshResource(i), e.axialBeam(i)));
                } else {
                    maxScale = Math.max(maxScale, scale);
                    maxShape = Math.max(maxShape, Math.abs(e.geomWidth(i)) + Math.abs(e.geomHeight(i)));
                }
            }
            var p = snap.particles();
            for (int i = 0; i < p.count(); i++) {
                reach = Math.max(reach, offset(p.x(i), p.y(i), p.z(i)));
                double radius = p.meshResource(i) == null ? 1 : meshRadius(p.meshResource(i), p.meshFlipV(i));
                padding = Math.max(padding, radius * Math.abs(p.size(i)));
            }
            var t = snap.trails();
            for (int i = 0; i < t.pointCount(); i++) {
                reach = Math.max(reach, offset(t.x(i), t.y(i), t.z(i)));
                padding = Math.max(padding, 2 * Math.abs(t.width(i)));
            }
            var r = snap.ribbons();
            for (int i = 0; i < r.pointCount(); i++) {
                // Allow spline overshoot between control points.
                reach = Math.max(reach, 2 * offset(r.x(i), r.y(i), r.z(i)));
                padding = Math.max(padding, 2 * Math.abs(r.width(i)));
            }
            var a = snap.arcs();
            for (int i = 0; i < a.totalNodeCount(); i++) {
                reach = Math.max(reach, offset(a.x(i), a.y(i), a.z(i)));
                // Core half-width, corona (up to 14x) and end caps.
                padding = Math.max(padding, 22 * Math.abs(a.width(i)));
            }
            var v = snap.volumes();
            for (int i = 0; i < v.count(); i++) {
                var spec = v.spec(i);
                if (spec == null) continue;
                reach = Math.max(reach, offset(v.x(i), v.y(i), v.z(i)));
                double size = maxAbs(v.scaleX(i), v.scaleY(i), v.scaleZ(i));
                double scale = Math.max(0.05, size * Math.max(0.01, spec.scaleOverLife().maximum()));
                padding = Math.max(padding, scale * (2 * spec.radius() + spec.height()));
            }
        }
        return reach + Math.max(padding, maxScale * maxShape) + 0.25;
    }

    double cameraDistanceSq(CameraRenderState state) {
        double dx = space.ox - state.pos.x;
        double dy = space.oy - state.pos.y;
        double dz = space.oz - state.pos.z;
        return dx * dx + dy * dy + dz * dz;
    }

    int estimateParticleCount() {
        return session.currentSnapshot().particles().count();
    }

    /** The last tick is a cheap density estimate. Interpolated draws still check the exact budget. */
    int estimateRadials() {
        if (radialEstimate >= 0) return radialEstimate;
        int limit = VfxFrameBudget.FULL_DETAIL_RADIALS * 2 + 1;
        var snapshot = session.currentSnapshot();
        var elements = snapshot.elements();
        int count = 0;
        for (int i = 0; i < elements.count() && count < limit; i++) {
            byte kind = elements.visualKind(i);
            if (elements.active(i) && (kind == FrameBuffer.KIND_RADIAL_CAMERA || kind == FrameBuffer.KIND_RADIAL_ELEMENT)) count++;
        }
        var particles = snapshot.particles();
        for (int i = 0; i < particles.count() && count < limit; i++) {
            if (particles.texture(i) == null && particles.meshResource(i) == null) count++;
        }
        radialEstimate = count;
        return count;
    }

    VfxGeometry extract(CameraRenderState state, float fraction, boolean useGpuMeshes, VfxFrameBudget frame) {
        return extract(state, fraction, useGpuMeshes, frame, LIVE_DISTORTION);
    }

    // Allows headless geometry tests to exercise a render capability without a GPU.
    VfxGeometry extract(CameraRenderState state, float fraction, boolean useGpuMeshes, VfxFrameBudget frame,
                        BooleanSupplier distortionAvailable) {
        geometry.begin(state, frame);
        if (state.pos != null) geometry.setCameraSortDistanceSq(cameraDistanceSq(state));
        if (isRenderable() && (space.changedMotion || appliedBeamState == null || appliedBeamState.numericArg() > 0.0)) {
            float alpha = session.state() == SkillSession.State.PAUSED ? 1.0F : Math.clamp(fraction, 0.0F, 1.0F);
            float scaled = alpha * SUBSTEPS_PER_TICK;
            int subIdx = Math.min(SUBSTEPS_PER_TICK - 1, (int) scaled);
            double subAlpha = Math.clamp(scaled - subIdx, 0.0, 1.0);
            long splitStart = VfxPerfMonitor.beginSample();
            // ParticleMeshPlan consumes the same private sample synchronously in finish().
            // Keep eager interpolation for entity/Orbit poses, vanilla and non-planned draws.
            deferVelocityBasis = frame != null && frame.particleMeshes != null && frame.particleMeshes.deferVelocityBasis
                    && useGpuMeshes && space.anchorEntityId < 0 && space.orbitMotion == null
                    && subSnapshots[subIdx + 1].particles().count() > 0;
            if (deferVelocityBasis) {
                if (meshSelection == null) meshSelection = new FrameInterpolator.MeshSelection();
                meshSelection.prepare(subSnapshots[subIdx], subSnapshots[subIdx + 1], subAlpha, interp);
            } else {
                session.sampleBetween(subSnapshots[subIdx], subSnapshots[subIdx + 1], subAlpha, interp);
            }
            long splitAfterSample = splitStart != 0L ? System.nanoTime() : 0L;
            long geomMark = VfxPerfMonitor.beginGeometrySample(splitAfterSample);
            if (session.state() != SkillSession.State.PAUSED) {
                space.applySubTickEntityPose(interp, alpha, fraction);
            }
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.POSE);
            submitElements(interp.elements(), useGpuMeshes, frame, distortionAvailable, geomMark != 0L);
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.ELEMENTS);
            farTrailLod = VfxPerfMonitor.isTrailLodEnabled() && state.pos != null && state.orientation != null
                    && state.projectionMatrix != null && ParticleTrailLod.distant(farTrailLod,
                            geometry.cameraSortDistanceSq(), state.projectionMatrix.m11());
            if (farTrailLod) state.orientation.transform(trailForward.set(0, 0, -1));
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.LOD);
            submitRibbons(interp.ribbons(), interp.elements().effectTime());
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.RIBBON);
            submitArcs(interp.arcs());
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.ARC);
            submitParticles(interp.particles(), useGpuMeshes, frame);
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.PARTICLE);
            submitTrails(interp.trails(), state.pos);
            geomMark = VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.TRAIL);
            int volumeCount = VfxRenderToggle.VOLUME.active() ? interp.volumes().count() : 0;
            if (volumeCount > 0 && (frame == null || frame.fits(4))) {
                submitVolumes(state, interp.volumes());
                VfxPerfMonitor.markGeometryStage(geomMark, VfxGeometryFrameSample.VOLUME);
            }
            if (geomMark != 0L) {
                VfxPerfMonitor.noteGeometryWork(interp.ribbons().pointCount(), interp.trails().pointCount(),
                        interp.particles().count(), volumeCount,
                        geometry.ribbonQuads, geometry.particleTrailQuads);
            }
            if (splitStart != 0L) VfxPerfMonitor.endPlaybackSplit(splitStart, splitAfterSample);
        }
        return geometry;
    }

    private void submitElements(FrameBuffer fb, boolean useGpuMeshes, VfxFrameBudget frame,
                                BooleanSupplier distortionAvailable, boolean timeMeshes) {
        int n = fb.count();
        // Resolve only on the first distortion element; most playbacks never use this pass.
        boolean checkedDistortion = false, drawDistortion = false;
        boolean lightPool = VfxRenderToggle.LIGHT_POOL.active();
        double bestLightScore = 0.0;
        double bestLx = 0, bestLy = 0, bestLz = 0;
        float bestLr = 0f;
        int bestLArgb = 0;
        for (int i = 0; i < n; i++) {
            if (!fb.active(i)) continue;
            if (frame != null && !frame.fits(4)) break;
            byte kind = fb.visualKind(i);
            // A hidden volume must not win the element light selection before submitVolumes.
            if (kind == FrameBuffer.KIND_VOLUME_SMOKE && !VfxRenderToggle.VOLUME.active()) continue;
            float dissolve = fb.meshDissolve(i);
            if (dissolve >= 1.0f) continue;
            if (lightPool && kind != FrameBuffer.KIND_DISTORTION && kind != FrameBuffer.KIND_ARC) {
                double a = fb.a(i) * (1.0 - dissolve);
                double lum = (fb.r(i) * 0.30 + fb.g(i) * 0.59 + fb.b(i) * 0.11) * a;
                double score = lum * (fb.additive(i) ? 1.35 : 0.85);
                if (score > bestLightScore && score > 0.18) {
                    bestLightScore = score;
                    bestLx = fb.x(i);
                    bestLy = fb.y(i);
                    bestLz = fb.z(i);
                    double estSpan = Math.max(fb.geomWidth(i) * Math.abs(fb.scaleX(i)),
                            fb.geomHeight(i) * Math.abs(fb.scaleY(i)));
                    bestLr = (float) Math.clamp(2.2 + estSpan * 0.65, 2.2, 4.6);
                    bestLArgb = color(Math.min(1.0, a), fb.r(i), fb.g(i), fb.b(i));
                }
            }
            if (kind == FrameBuffer.KIND_RADIAL_CAMERA || kind == FrameBuffer.KIND_RADIAL_ELEMENT) {
                double diameter = fb.geomWidth(i);
                geometry.radial(fb.x(i), fb.y(i), fb.z(i), diameter * fb.scaleX(i), diameter * fb.scaleY(i),
                        fb.geomHeight(i) / diameter, kind == FrameBuffer.KIND_RADIAL_ELEMENT ? fb.rawBasis() : null,
                        i * 9, color(fb.a(i), fb.r(i), fb.g(i), fb.b(i)), fb.additive(i));
                continue;
            }
            if (kind == FrameBuffer.KIND_MESH) {
                long meshStart = timeMeshes ? System.nanoTime() : 0L;
                try {
                    var meshId = texId(fb.meshResource(i));
                    if (meshId == null) continue;
                    Minecraft game = Minecraft.getInstance();
                    ResourceManager rm = game != null ? game.getResourceManager() : null;
                    ObjMesh objMesh = ObjMeshCache.resolve(rm, meshId, fb.axialBeam(i));
                    if (objMesh.quadCount() == 0) continue;
                    var texture = texId(fb.texture(i));
                    if (texture == null && objMesh.defaultTextureMap() != null) {
                        texture = ObjMeshCache.resolveDefaultTexture(rm, meshId, objMesh.defaultTextureMap());
                    }
                    int argb = color(fb.a(i), fb.r(i), fb.g(i), fb.b(i));
                    double ageSec = fb.age(i);
                    float scrollU = (float) (fb.meshScrollU(i) * ageSec);
                    float scrollV = (float) (fb.meshScrollV(i) * ageSec);
                    var dissolveSpec = fb.meshDissolveSpec(i);
                    if (useGpuMeshes && objMesh.triangleCount() > 0) {
                        geometry.gpuMesh(objMesh, texture, fb.x(i), fb.y(i), fb.z(i),
                                fb.scaleX(i), fb.scaleY(i), fb.scaleZ(i),
                                fb.rawBasis(), i * 9, argb, fb.geomWidth(i), fb.geomHeight(i), fb.additive(i),
                                scrollU, scrollV, 1f, 1f, dissolve, dissolveSpec);
                    } else if (dissolveSpec != null) {
                        geometry.meshDissolveFallback(objMesh, texture, fb.x(i), fb.y(i), fb.z(i),
                                fb.scaleX(i), fb.scaleY(i), fb.scaleZ(i), fb.rawBasis(), i * 9,
                                argb, fb.geomWidth(i), fb.geomHeight(i), fb.additive(i), scrollU, scrollV, dissolve);
                    } else {
                        boolean translucent = !fb.additive(i) && net.minecraft.util.ARGB.alpha(argb) < GpuMeshCache.TRANSLUCENT_ALPHA_THRESHOLD;
                        var batch = geometry.meshBatch(texture, fb.additive(i), translucent);
                        geometry.mesh(batch, objMesh, fb.x(i), fb.y(i), fb.z(i),
                                fb.scaleX(i), fb.scaleY(i), fb.scaleZ(i),
                                fb.rawBasis(), i * 9, argb, fb.geomWidth(i), fb.geomHeight(i), fb.additive(i),
                                scrollU, scrollV);
                    }
                } finally {
                    VfxPerfMonitor.markGeometryStage(meshStart, VfxGeometryFrameSample.ELEMENT_MESH);
                }
                continue;
            }
            if (kind == FrameBuffer.KIND_DISTORTION) {
                if (!checkedDistortion) {
                    drawDistortion = distortionAvailable.getAsBoolean();
                    checkedDistortion = true;
                }
                if (!drawDistortion) continue;
                geometry.distortion(fb.x(i), fb.y(i), fb.z(i),
                        fb.scaleX(i), fb.scaleY(i), fb.scaleZ(i),
                        fb.rawBasis(), i * 9,
                        color(fb.a(i), fb.r(i), fb.g(i), fb.b(i)),
                        fb.geomWidth(i), fb.geomHeight(i),
                        fb.meshScrollV(i), fb.meshScrollU(i),
                        (int) Math.round(fb.spinAngle(i)), fb.axialBeam(i),
                        fb.age(i), fb.duration(i));
                continue;
            }
            if (kind != FrameBuffer.KIND_BILLBOARD && kind != FrameBuffer.KIND_PLANE) continue;
            var texture = texId(fb.texture(i));
            var batch = geometry.batch(texture, fb.additive(i));
            int argb = color(fb.a(i), fb.r(i), fb.g(i), fb.b(i));
            double width = fb.geomWidth(i) * fb.scaleX(i);
            double height = fb.geomHeight(i) * fb.scaleY(i);

            if (kind == FrameBuffer.KIND_PLANE) {
                geometry.plane(batch, fb.x(i), fb.y(i), fb.z(i), width, height, fb.rawBasis(), i * 9, argb);
            } else if (fb.axialBeam(i)) {
                if (texture == null) {
                    geometry.beam(geometry.capsuleBatch(fb.additive(i)), fb.x(i), fb.y(i), fb.z(i),
                            fb.basisAt(i, 6), fb.basisAt(i, 7), fb.basisAt(i, 8),
                            width, height, argb);
                } else {
                    geometry.beginStrip();
                    geometry.stripPoint(fb.x(i), fb.y(i), fb.z(i), width, argb);
                    geometry.stripPoint(
                            fb.x(i) + fb.basisAt(i, 6) * height,
                            fb.y(i) + fb.basisAt(i, 7) * height,
                            fb.z(i) + fb.basisAt(i, 8) * height,
                            width, argb);
                    geometry.beamQuads += geometry.finishStrip(batch);
                }
            } else if (geometry.billboard(batch, fb.x(i), fb.y(i), fb.z(i), width, height, fb.spinAngle(i), argb)) {
                geometry.billboards++;
            }
        }
        if (bestLightScore > 0.0) {
            geometry.setDynamicLight(bestLx, bestLy, bestLz, bestLr, bestLArgb);
        }
    }

    private void submitRibbons(RibbonBuffer rb, double time) {
        int strips = rb.stripCount();
        for (int s = 0; s < strips; s++) {
            if (!geometry.canBatch(4)) break;
            int len = rb.stripLength(s);
            if (len < 2) continue;
            if (rb.subdivisions(s) > 0) {
                if (ribbonSpline == null) ribbonSpline = new RibbonSpline();
                var style = rb.style(s);
                float scroll = rb.uvScroll(s), twist = rb.twistRate(s);
                boolean boundSlashUv = rb.slashSubdivisions(s) > 0 && scroll == 0;
                var smoothed = ribbonSpline.smooth(rb, s);
                var tex = style == Style.AUTO
                        ? texId(rb.texture(s)) : RibbonTextures.texture(style);
                boolean additive = rb.additive(s) && ShaderPackCompat.mode() == ShaderPackCompat.Mode.AUTO
                        && ShaderPackCompat.useCustomGpuPipelines();
                var batch = boundSlashUv ? geometry.batch(tex, additive) : geometry.repeatingRibbonBatch(tex, additive);
                if (boundSlashUv && twist == 0) {
                    geometry.ribbonQuads += submitSlash(geometry, batch, smoothed);
                } else {
                    geometry.ribbonQuads += submitEnhancedRibbon(batch, smoothed, rb, s, time, boundSlashUv);
                }
                continue;
            }
            int start = rb.stripStart(s);
            var tex = texId(rb.texture(s));
            var batch = geometry.batch(tex, rb.additive(s));
            byte facing = rb.facingMode(s);
            geometry.beginStrip(rb.tileLength(s));
            for (int k = 0; k < len; k++) {
                int p = start + k;
                geometry.stripPoint(rb.x(p), rb.y(p), rb.z(p), rb.width(p),
                        color(rb.a(p), rb.r(p), rb.g(p), rb.b(p)),
                        rb.nx(p), rb.ny(p), rb.nz(p), rb.dist(p));
            }
            if (facing == RibbonBuffer.FACING_TUBE) {
                geometry.ribbonQuads += geometry.finishTubeStrip(batch, rb.tubeSides(s));
            } else if (facing == RibbonBuffer.FACING_SURFACE) {
                geometry.ribbonQuads += (tex == null && rb.additive(s))
                        ? geometry.finishSurfaceGlowStrip(batch, 0.34)
                        : geometry.finishSurfaceStrip(batch);
            } else {
                geometry.ribbonQuads += (tex == null && rb.additive(s))
                        ? geometry.finishGlowStrip(batch, 0.34)
                        : geometry.finishStrip(batch);
            }
        }
    }

    private int submitEnhancedRibbon(VfxGeometry.QuadBatch batch, RibbonBuffer smoothed, RibbonBuffer source,
                                     int s, double time, boolean boundedSlashUv) {
        geometry.beginAnimatedRibbon(source.tileLength(s), source.twistRate(s), source.uvScroll(s), time, boundedSlashUv);
        for (int p = 0; p < smoothed.pointCount(); p++) {
            geometry.stripPoint(smoothed.x(p), smoothed.y(p), smoothed.z(p), smoothed.width(p),
                    color(smoothed.a(p), smoothed.r(p), smoothed.g(p), smoothed.b(p)),
                    smoothed.nx(p), smoothed.ny(p), smoothed.nz(p), smoothed.dist(p));
        }
        return switch (source.facingMode(s)) {
            case RibbonBuffer.FACING_CROSS -> geometry.finishCrossStrip(batch);
            case RibbonBuffer.FACING_TUBE -> {
                // Only built-in materials with exactly one generated row per source interval.
                int lodPoints = farTrailLod && source.subdivisions(s) == 2 && source.style(s) != Style.AUTO
                        ? source.stripLength(s) : 0;
                yield geometry.finishTubeStrip(batch, source.tubeSides(s), lodPoints, trailForward);
            }
            default -> geometry.finishSurfaceStrip(batch);
        };
    }

    static int submitSlash(VfxGeometry geometry, VfxGeometry.QuadBatch batch, RibbonBuffer smoothed) {
        // Use monotonic, bounded arc-length UVs. Index-based UVs would jump when the tail loses a row.
        geometry.beginStrip(1.0f);
        for (int p = 0; p < smoothed.pointCount(); p++) {
            double length = Math.max(0, smoothed.dist(p));
            double v = length / (length + 3.0);
            geometry.stripPoint(smoothed.x(p), smoothed.y(p), smoothed.z(p), smoothed.width(p),
                    color(smoothed.a(p), smoothed.r(p), smoothed.g(p), smoothed.b(p)),
                    smoothed.nx(p), smoothed.ny(p), smoothed.nz(p), v);
        }
        return geometry.finishSurfaceStrip(batch);
    }

    private void submitArcs(ArcBuffer ab) {
        int strips = ab.stripCount();
        for (int s = 0; s < strips; s++) {
            if (!geometry.canBatch(4)) break;
            int len = ab.nodeCount(s);
            if (len < 2) continue;
            int start = ab.nodeStart(s);
            var texture = texId(ab.texture(s));
            geometry.beginStrip();
            for (int k = 0; k < len; k++) {
                int p = start + k;
                geometry.stripPoint(ab.x(p), ab.y(p), ab.z(p), ab.width(p),
                        color(ab.a(p), ab.r(p), ab.g(p), ab.b(p)), ab.heat(p));
            }
            if (texture == null) {
                geometry.arcQuads += geometry.finishArcStrip(
                        ab.additive(s), ab.coreRatio(s), ab.glowRatio(s), ab.branchDepth(s));
            } else {
                var batch = geometry.batch(texture, ab.additive(s));
                geometry.arcQuads += geometry.finishStrip(batch);
            }
        }
    }

    void emitParticleMesh(int i, ObjMesh mesh, Identifier meshId, ResourceManager rm) {
        var pb = interp.particles();
        var tex = particleMeshTexture(pb, i, mesh, meshId, rm);
        int argb = color(pb.a(i), pb.r(i), pb.g(i), pb.b(i));
        float sz = pb.size(i);
        setParticleBasis(pb, i);
        float u = pb.u0(i), v = pb.v0(i);
        geometry.gpuMesh(mesh, tex, pb.x(i), pb.y(i), pb.z(i), sz, sz, sz, particleBasis, 0,
                argb, pb.meshShading(i), pb.meshRim(i), pb.additive(i), u, v, pb.u1(i) - u, pb.v1(i) - v);
    }

    private Identifier particleMeshTexture(ParticleBuffer pb, int i, ObjMesh mesh, Identifier meshId,
                                           ResourceManager rm) {
        var tex = texId(pb.texture(i));
        return tex != null || mesh.defaultTextureMap() == null ? tex
                : ObjMeshCache.resolveDefaultTexture(rm, meshId, mesh.defaultTextureMap());
    }

    private void setParticleBasis(ParticleBuffer pb, int i) {
        if (pb.orientMode(i) == ParticleBuffer.ORIENT_VELOCITY) {
            // Shared by plan winners and immediate non-triangle fallback.
            if (deferVelocityBasis) {
                meshSelection.resolveVelocityBasis(i, particleBasis);
            } else {
                float[] basis = pb.rawBasis();
                for (int k = 0; k < 9; k++) particleBasis[k] = basis[i * 9 + k];
            }
        } else {
            Orientation.setIdentity(particleBasis, 0);
            Orientation.rotateEuler(particleBasis, 0, pb.rotX(i), pb.rotY(i), pb.rotZ(i));
        }
    }

    private void submitParticles(ParticleBuffer pb, boolean useGpuMeshes, VfxFrameBudget frame) {
        int count = pb.count();
        Minecraft game = null;
        ResourceManager rm = null;
        ParticleMeshPlan plan = frame == null || !useGpuMeshes ? null : frame.particleMeshes;
        for (int i = 0; i < count; i++) {
            if (frame != null && !frame.tryParticleScan()) break;
            if (!useGpuMeshes && !geometry.canBatch(4)) break;
            int argb = color(pb.a(i), pb.r(i), pb.g(i), pb.b(i));
            if ((argb >>> 24) == 0) continue;
            float sz = pb.size(i);
            String meshRaw = pb.meshResource(i);
            if (meshRaw != null) {
                if (Math.abs(sz) < 1e-6) continue;
                if (game == null) {
                    game = Minecraft.getInstance();
                    rm = game != null ? game.getResourceManager() : null;
                }
                var meshId = texId(meshRaw);
                if (meshId == null) continue;
                ObjMesh objMesh = ObjMeshCache.resolve(rm, meshId, pb.meshFlipV(i));
                if (objMesh.quadCount() == 0) continue;
                // Preserve the HUD's mesh candidate count; admission is a separate quota.
                geometry.particles++;
                boolean gpuMesh = useGpuMeshes && objMesh.triangleCount() > 0;
                if (plan != null && gpuMesh && !plan.inView(pb, i, objMesh)) continue;
                if (plan != null && gpuMesh) {
                    // Neither ranking nor budget needs the texture. Resolve it only for winners.
                    frame.admitParticle();
                    plan.offer(pb, i, objMesh, meshId, rm);
                    continue;
                }
                var tex = particleMeshTexture(pb, i, objMesh, meshId, rm);
                setParticleBasis(pb, i);
                float u0 = pb.u0(i), v0 = pb.v0(i);
                float du = pb.u1(i) - u0, dv = pb.v1(i) - v0;
                boolean additive = pb.additive(i);
                int meshQuadsBefore = geometry.meshQuads;
                if (gpuMesh) {
                    geometry.gpuMesh(objMesh, tex, pb.x(i), pb.y(i), pb.z(i), sz, sz, sz, particleBasis, 0,
                            argb, pb.meshShading(i), pb.meshRim(i), additive, u0, v0, du, dv);
                } else {
                    boolean translucent = !additive && net.minecraft.util.ARGB.alpha(argb) < GpuMeshCache.TRANSLUCENT_ALPHA_THRESHOLD;
                    geometry.mesh(geometry.meshBatch(tex, additive, translucent), objMesh,
                            pb.x(i), pb.y(i), pb.z(i), sz, sz, sz, particleBasis, 0,
                            argb, pb.meshShading(i), pb.meshRim(i), additive, u0, v0, du, dv);
                }
                if (frame != null && geometry.meshQuads != meshQuadsBefore) frame.admitParticle();
                continue;
            }
            var tex = texId(pb.texture(i));
            if (tex == null) {
                if (sz > 0) {
                    int radialQuadsBefore = geometry.radialQuads;
                    geometry.radial(pb.x(i), pb.y(i), pb.z(i), sz, sz, 0.0, null, 0, argb, pb.additive(i));
                    geometry.particles++;
                    if (frame != null && geometry.radialQuads != radialQuadsBefore) frame.admitParticle();
                }
            } else {
                int batchVerticesBefore = geometry.batchVertexCount();
                if (geometry.billboard(geometry.batch(tex, pb.additive(i)), pb.x(i), pb.y(i), pb.z(i),
                        sz, sz, pb.rotZ(i), argb, pb.u0(i), pb.v0(i), pb.u1(i), pb.v1(i))) {
                    geometry.particles++;
                    if (frame != null && geometry.batchVertexCount() != batchVerticesBefore) frame.admitParticle();
                }
            }
        }
    }

    private void submitTrails(TrailBuffer tb, Vec3 eye) {
        int strips = tb.stripCount();
        if (strips == 0) return;
        int skipped = 0;
        for (int s = 0; s < strips; s++) {
            if (!geometry.canBatch(4)) break;
            int len = tb.stripLength(s);
            if (len < 2) continue;
            int start = tb.stripStart(s);
            var tex = texId(tb.stripTexture(s));
            var batch = geometry.batch(tex, tb.stripAdditive(s));
            boolean thin = farTrailLod && ParticleTrailLod.eligible(tb, s, eye.x, eye.y, eye.z,
                    trailForward.x, trailForward.y, trailForward.z);
            geometry.beginStrip();
            for (int k = 0; k < len; k++) {
                if (thin && ParticleTrailLod.skip(tb, s, k, eye.x, eye.y, eye.z)) {
                    skipped++;
                    continue;
                }
                int p = start + k;
                geometry.stripPoint(tb.x(p), tb.y(p), tb.z(p), tb.width(p),
                        color(tb.a(p), tb.r(p), tb.g(p), tb.b(p)));
            }
            geometry.particleTrailQuads += (tex == null && tb.stripAdditive(s))
                    ? geometry.finishGlowStrip(batch, 0.34)
                    : geometry.finishStrip(batch);
        }
        if (skipped != 0) VfxPerfMonitor.noteTrailLodReduction(skipped);
    }

    private void submitVolumes(CameraRenderState state, VolumeBuffer vb) {
        long sample = VfxPerfMonitor.beginVolumeSample();
        submitVolumes(state, vb, VolumeRaymarchPipeline.isRaymarchAvailable(), SoftVolumePipeline.isSoftVolumeAvailable());
        VfxPerfMonitor.endVolumeExtract(sample);
    }

    void submitVolumes(CameraRenderState state, VolumeBuffer vb, boolean raymarchAvailable, boolean softAvailable) {
        int volCount = vb.count();
        if (volCount == 0) return;

        // Cast a soft dynamic terrain light glow from the first emissive volume if no element already set one
        if (VfxRenderToggle.LIGHT_POOL.active() && !geometry.hasDynamicLight()) {
            var sp0 = vb.spec(0);
            if (sp0 != null && sp0.emission() > 0.25) {
                double ld = sp0.densityOverLife().sample(vb.lifeProgress(0));
                if (ld > 0.05) {
                    int col = color(Math.min(1.0, ld), sp0.coreColor().x(), sp0.coreColor().y(), sp0.coreColor().z());
                    geometry.setDynamicLight(vb.x(0), vb.y(0), vb.z(0),
                            (float) Math.clamp(sp0.radius() * 1.15, 2.2, 5.4), col);
                }
            }
        }

        int firstFallback = 0;
        if (raymarchAvailable) {
            double[] rawBasis = vb.rawBasis();
            for (; firstFallback < volCount; firstFallback++) {
                int i = firstFallback;
                if (vb.spec(i) == null) continue;
                if (!geometry.raymarchVolume(vb.spec(i), vb.x(i), vb.y(i), vb.z(i),
                        vb.scaleX(i), vb.scaleY(i), vb.scaleZ(i),
                        rawBasis, i * 9, vb.lifeProgress(i), vb.time(i))) break;
            }
            if (firstFallback == volCount) return;
        }

        boolean useSoftVolume = softAvailable && geometry.remainingVolumeQuads(true) > 0;
        int limit = geometry.remainingVolumeQuads(useSoftVolume);
        if (volumeSlicer == null) {
            volumeSlicer = new VolumeSlicer();
            volumeQuads = VolumeSlicer.QuadOutput.cameraRelative(raymarchAvailable ? 129 : 2048);
        }
        long sliceStart = VfxPerfMonitor.beginVolumeSample();
        if (raymarchAvailable) {
            // Keep overflow cheap even if every volume after the quota uses slices.
            volumeSlicer.sliceOverflow(vb, firstFallback, state.pos.x, state.pos.y, state.pos.z,
                    volumeQuads, Math.min(129, limit + 1));
        } else {
            volumeSlicer.sliceInto(vb, state.pos.x, state.pos.y, state.pos.z, volumeQuads, limit + 1);
        }
        long sliceElapsed = sliceStart != 0L ? System.nanoTime() - sliceStart : 0L;
        int qCount = volumeQuads.quadCount();
        if (qCount == 0) {
            if (sliceStart != 0L) VfxPerfMonitor.noteVolumeSlice(sliceElapsed, 0, 0, raymarchAvailable);
            return;
        }
        int verticesBefore = sliceStart != 0L ? geometry.batchVertexCount() : 0;
        int softBefore = sliceStart != 0L ? geometry.softVolumeQuadCount() : 0;

        var smokeBatch = useSoftVolume ? null : geometry.batch(null);
        int accepted = Math.min(qCount, raymarchAvailable ? Math.min(limit, 128) : limit);
        if (accepted < qCount) geometry.noteVolumeTruncation();
        for (int q = 0; q < accepted; q++) {
            int v = q * 4;
            int c0 = color(volumeQuads.va(v),     volumeQuads.vr(v),     volumeQuads.vg(v),     volumeQuads.vb(v));
            int c1 = color(volumeQuads.va(v + 1), volumeQuads.vr(v + 1), volumeQuads.vg(v + 1), volumeQuads.vb(v + 1));
            int c2 = color(volumeQuads.va(v + 2), volumeQuads.vr(v + 2), volumeQuads.vg(v + 2), volumeQuads.vb(v + 2));
            int c3 = color(volumeQuads.va(v + 3), volumeQuads.vr(v + 3), volumeQuads.vg(v + 3), volumeQuads.vb(v + 3));
            if (useSoftVolume) {
                geometry.softVolumeQuadRelative(
                        volumeQuads.vx(v),     volumeQuads.vy(v),     volumeQuads.vz(v),     c0,
                        volumeQuads.vx(v + 1), volumeQuads.vy(v + 1), volumeQuads.vz(v + 1), c1,
                        volumeQuads.vx(v + 2), volumeQuads.vy(v + 2), volumeQuads.vz(v + 2), c2,
                        volumeQuads.vx(v + 3), volumeQuads.vy(v + 3), volumeQuads.vz(v + 3), c3);
            } else {
                geometry.volumeQuadRelative(smokeBatch,
                        volumeQuads.vx(v),     volumeQuads.vy(v),     volumeQuads.vz(v),     c0,
                        volumeQuads.vx(v + 1), volumeQuads.vy(v + 1), volumeQuads.vz(v + 1), c1,
                        volumeQuads.vx(v + 2), volumeQuads.vy(v + 2), volumeQuads.vz(v + 2), c2,
                        volumeQuads.vx(v + 3), volumeQuads.vy(v + 3), volumeQuads.vz(v + 3), c3);
            }
        }
        if (sliceStart != 0L) {
            VfxPerfMonitor.noteVolumeSlice(sliceElapsed, (geometry.batchVertexCount() - verticesBefore) / 4,
                    geometry.softVolumeQuadCount() - softBefore, raymarchAvailable);
        }
    }

    private Identifier texId(String raw) {
        return raw == null ? null : textureCache.computeIfAbsent(raw, Identifier::parse);
    }

    public record Placement(Vec3 right, Vec3 up, Vec3 forward) {
        public static Placement facing(Vec3 look) {
            Vec3 fwd = look.lengthSqr() < 1e-8 ? new Vec3(0, 0, 1) : look.normalize();
            Vec3 r = new Vec3(fwd.z, 0, -fwd.x).normalize();
            if (r.lengthSqr() == 0) r = new Vec3(1, 0, 0);
            return new Placement(r, fwd.cross(r), fwd);
        }

        public static Placement horizontal(float yawDeg) {
            return fromYawPitch(yawDeg, 0.0f);
        }

        public static Placement fromYawPitch(float yawDeg, float pitchDeg) {
            double yaw = Math.toRadians(yawDeg);
            double pitch = Math.toRadians(pitchDeg);
            double cp = Math.cos(pitch);
            Vec3 look = new Vec3(-Math.sin(yaw) * cp, -Math.sin(pitch), Math.cos(yaw) * cp);
            Vec3 right = new Vec3(Math.cos(yaw), 0, Math.sin(yaw));
            return new Placement(right, look.cross(right), look);
        }
    }

    static final class DynamicSpace implements SpaceTransform {
        final Vec3 initialOrigin;
        final Placement initialPlacement;
        int anchorEntityId;
        final boolean fromEyes;
        private final LevelTerrainSampler terrainSampler = new LevelTerrainSampler();
        private ClientLevel terrainLevel;
        double ox, oy, oz;
        double rightOffset, upOffset, forwardOffset;
        double offX, offY, offZ;
        double yawDeg, cosYaw = 1.0, sinYaw = 0.0;
        double viewRightX = -1.0, viewRightZ = 0.0, viewFwdX = 0.0, viewFwdZ = 1.0;
        private double rightX, rightY, rightZ, upX, upY, upZ, fwdX, fwdY, fwdZ;
        private boolean hasLivePose;
        private double liveOx, liveOy, liveOz;
        private double liveRx, liveRy, liveRz, liveUx, liveUy, liveUz, liveFx, liveFy, liveFz;
        private boolean handoffFrozen;
        private boolean serverPose;
        private boolean serverWorldMotion;
        private boolean followWorld;
        private VfxPayloads.OrbitMotion orbitMotion;
        private boolean orbitFrozenCenter;
        private double prevOrbitCenterX, prevOrbitCenterY, prevOrbitCenterZ;
        private double orbitCenterX, orbitCenterY, orbitCenterZ;
        private long orbitTickOffset;
        private long orbitEpochOffset;
        private boolean changedMotion;
        private final double[] orbitPoseScratch = new double[6];
        private static final double[] IDENTITY_BASIS = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        private float fixedEntityYaw = Float.NaN;
        private boolean fromHand;
        private boolean offHand;
        private final double[] handPoseScratch = new double[6];
        private boolean hasTickHistory;
        private double prevRawOx, prevRawOy, prevRawOz;
        private double currRawOx, currRawOy, currRawOz;
        private double prevTickOx, prevTickOy, prevTickOz;
        private double currTickOx, currTickOy, currTickOz;
        private final double[] prevRawBasis = new double[9];
        private final double[] currRawBasis = new double[9];
        private final double[] subRawBasis = new double[9];
        private final double[] prevTickBasis = new double[9];
        private final double[] currTickBasis = new double[9];
        private final double[] interpTickBasis = new double[9];
        private final double[] liveBasis = new double[9];
        private final double[] deltaRot = new double[9];
        private final double[] qTmpA = new double[4];
        private final double[] qTmpB = new double[4];

        DynamicSpace(Vec3 origin, Placement p, int anchorEntityId, boolean fromEyes) {
            this.initialOrigin = origin;
            this.initialPlacement = p;
            this.ox = origin.x;
            this.oy = origin.y;
            this.oz = origin.z;
            setBasisVectors(p.right, p.up, p.forward);
            this.anchorEntityId = anchorEntityId;
            this.fromEyes = fromEyes;
            syncHorizontalView();
            captureBothTickAnchors();
        }

        private void setBasisVectors(Vec3 r, Vec3 u, Vec3 f) {
            this.rightX = r.x; this.rightY = r.y; this.rightZ = r.z;
            this.upX = u.x;    this.upY = u.y;    this.upZ = u.z;
            this.fwdX = f.x;   this.fwdY = f.y;   this.fwdZ = f.z;
        }

        private void setBasisFromYawPitch(float yawDeg, float pitchDeg) {
            double yaw = Math.toRadians(yawDeg);
            double pitch = Math.toRadians(pitchDeg);
            double sy = Math.sin(yaw);
            double cy = Math.cos(yaw);
            double sp = Math.sin(pitch);
            double cp = Math.cos(pitch);
            double fx = -sy * cp;
            double fy = -sp;
            double fz = cy * cp;
            double rx = cy;
            double rz = sy;
            this.rightX = rx;            this.rightY = 0.0;                   this.rightZ = rz;
            this.upX = fy * rz;          this.upY = fz * rx - fx * rz;        this.upZ = -fy * rx;
            this.fwdX = fx;              this.fwdY = fy;                      this.fwdZ = fz;
        }

        private void snapshotLivePoseFromCurrent() {
            this.liveOx = this.ox;
            this.liveOy = this.oy;
            this.liveOz = this.oz;
            this.liveRx = this.rightX; this.liveRy = this.rightY; this.liveRz = this.rightZ;
            this.liveUx = this.upX;    this.liveUy = this.upY;    this.liveUz = this.upZ;
            this.liveFx = this.fwdX;   this.liveFy = this.fwdY;   this.liveFz = this.fwdZ;
            this.hasLivePose = true;
        }

        Placement currentPlacement() {
            return new Placement(
                    new Vec3(rightX, rightY, rightZ),
                    new Vec3(upX, upY, upZ),
                    new Vec3(fwdX, fwdY, fwdZ));
        }

        void syncHorizontalView() {
            this.viewFwdX = -rightZ;
            this.viewFwdZ = rightX;
            this.viewRightX = -rightX;
            this.viewRightZ = -rightZ;
        }

        double worldOffX() { return viewRightX * offX + viewFwdX * offZ; }
        double worldOffY() { return offY; }
        double worldOffZ() { return viewRightZ * offX + viewFwdZ * offZ; }

        void setYawOffsetDeg(double deg) {
            this.yawDeg = deg;
            double rad = Math.toRadians(deg);
            this.cosYaw = Math.cos(rad);
            this.sinYaw = Math.sin(rad);
        }

        void setOrigin(double x, double y, double z) {
            this.ox = x;
            this.oy = y;
            this.oz = z;
        }

        void resetOrigin() {
            this.ox = initialOrigin.x;
            this.oy = initialOrigin.y;
            this.oz = initialOrigin.z;
        }

        @Override
        public void anchorToWorld(double x, double y, double z) {
            setOrigin(x - worldOffX(), y - worldOffY(), z - worldOffZ());
            followWorld = false;
            handoffFrozen = true;
        }

        @Override
        public void beginWorldMotion(dev.runrender.model.Vec3 origin, dev.runrender.model.Vec3 forward) {
            anchorToWorld(origin.x(), origin.y(), origin.z(), forward);
            followWorld = true;
            handoffFrozen = false;
            captureBothTickAnchors();
        }

        @Override
        public void anchorToWorld(double x, double y, double z, dev.runrender.model.Vec3 worldForward) {
            if (worldForward != null) {
                Placement facing = Placement.facing(new Vec3(worldForward.x(), worldForward.y(), worldForward.z()));
                setBasisVectors(facing.right(), facing.up(), facing.forward());
                syncHorizontalView();
            }
            anchorToWorld(x, y, z);
        }

        @Override
        public void resetForReplay() {
            if (hasLivePose) {
                this.ox = liveOx;
                this.oy = liveOy;
                this.oz = liveOz;
                this.rightX = liveRx; this.rightY = liveRy; this.rightZ = liveRz;
                this.upX = liveUx;    this.upY = liveUy;    this.upZ = liveUz;
                this.fwdX = liveFx;   this.fwdY = liveFy;   this.fwdZ = liveFz;
            } else {
                resetOrigin();
                this.ox += forwardOffset * initialPlacement.forward.x
                        + upOffset * initialPlacement.up.x
                        + rightOffset * (-initialPlacement.right.x);
                this.oy += forwardOffset * initialPlacement.forward.y
                        + upOffset * initialPlacement.up.y
                        + rightOffset * (-initialPlacement.right.y);
                this.oz += forwardOffset * initialPlacement.forward.z
                        + upOffset * initialPlacement.up.z
                        + rightOffset * (-initialPlacement.right.z);
                setBasisVectors(initialPlacement.right, initialPlacement.up, initialPlacement.forward);
            }
            syncHorizontalView();
            followWorld = false;
            handoffFrozen = false;
            captureBothTickAnchors();
        }

        void setLevel(ClientLevel level) {
            if (level != null) this.terrainLevel = level;
        }

        void copyLocalReplaySeed(DynamicSpace source) {
            anchorEntityId = source.anchorEntityId;
            terrainLevel = source.terrainLevel;
            rightOffset = source.rightOffset;
            upOffset = source.upOffset;
            forwardOffset = source.forwardOffset;
            offX = source.offX;
            offY = source.offY;
            offZ = source.offZ;
            yawDeg = source.yawDeg;
            cosYaw = source.cosYaw;
            sinYaw = source.sinYaw;
            fixedEntityYaw = source.fixedEntityYaw;
            fromHand = source.fromHand;
            offHand = source.offHand;
            hasLivePose = source.hasLivePose;
            liveOx = source.liveOx; liveOy = source.liveOy; liveOz = source.liveOz;
            liveRx = source.liveRx; liveRy = source.liveRy; liveRz = source.liveRz;
            liveUx = source.liveUx; liveUy = source.liveUy; liveUz = source.liveUz;
            liveFx = source.liveFx; liveFy = source.liveFy; liveFz = source.liveFz;
        }

        void bindCurrentClientLevel() {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.level != null) this.terrainLevel = mc.level;
            } catch (RuntimeException ignored) {
                // Safe no-op in headless unit tests.
            }
        }

        @Override
        public boolean sampleTerrain(double worldX, double refY, double worldZ,
                                     double stepUp, double maxDrop, TerrainSample out) {
            return terrainSampler.sampleMinecraft(terrainLevel, worldX, refY, worldZ, stepUp, maxDrop, out);
        }

        @Override
        public boolean sweepBlocks(double x, double y, double z, double endX, double endY, double endZ,
                                   SurfaceContact out) {
            return BlockSurfaceSweep.current().sweep(terrainLevel, x, y, z, endX, endY, endZ, out);
        }

        void changeMotion(VfxPayloads.Control input, long epochOffset) {
            var source = input.motion();
            changedMotion = true;
            anchorEntityId = source.entityId();
            handoffFrozen = false;
            serverPose = false;
            serverWorldMotion = false;
            followWorld = false;
            orbitEpochOffset = epochOffset;
            if (source.orbit() == null) {
                orbitMotion = null;
                Vec3 p = input.targetPoint();
                anchorToWorld(p.x, p.y, p.z, toCoreVector(input.worldForward()));
            } else {
                configureOrbit(source.orbit(), input.targetPoint());
                if (input.gameTime() != source.epoch()) {
                    applyOrbitSubstep((input.gameTime() - source.epoch()) * TICK_SECONDS, 1.0);
                }
                // Live: the transition point is authoritative at t=0. During late
                // catch-up subsequent samples can use the currently tracked center.
                syncWithEntity(terrainLevel);
            }
            captureBothTickAnchors();
        }

        void configureOrbit(VfxPayloads.OrbitMotion orbit, Vec3 initialCenter) {
            this.orbitMotion = orbit;
            this.orbitFrozenCenter = anchorEntityId < 0;
            this.prevOrbitCenterX = initialCenter.x;
            this.prevOrbitCenterY = initialCenter.y;
            this.prevOrbitCenterZ = initialCenter.z;
            this.orbitCenterX = initialCenter.x;
            this.orbitCenterY = initialCenter.y;
            this.orbitCenterZ = initialCenter.z;
            applyOrbitSubstep(0.0, 1.0);
        }

        void freezeOrbitCenter(Vec3 frozenCenter) {
            this.orbitFrozenCenter = true;
            this.prevOrbitCenterX = frozenCenter.x;
            this.prevOrbitCenterY = frozenCenter.y;
            this.prevOrbitCenterZ = frozenCenter.z;
            this.orbitCenterX = frozenCenter.x;
            this.orbitCenterY = frozenCenter.y;
            this.orbitCenterZ = frozenCenter.z;
        }

        void applyOrbitSubstep(double elapsedSeconds, double subFraction) {
            if (orbitMotion == null) return;
            double f = Math.clamp(subFraction, 0.0, 1.0);
            double cx = prevOrbitCenterX + (orbitCenterX - prevOrbitCenterX) * f;
            double cy = prevOrbitCenterY + (orbitCenterY - prevOrbitCenterY) * f;
            double cz = prevOrbitCenterZ + (orbitCenterZ - prevOrbitCenterZ) * f;
            OrbitMotionMath.computePose(
                    cx, cy, cz,
                    orbitMotion.baseAngleDeg(),
                    orbitMotion.startRadius(), orbitMotion.endRadius(),
                    orbitMotion.angularSpeedDegPerSec(), orbitMotion.heightOffset(),
                    elapsedSeconds, orbitMotion.durationSeconds(), orbitPoseScratch);
            this.ox = orbitPoseScratch[0];
            this.oy = orbitPoseScratch[1];
            this.oz = orbitPoseScratch[2];
            double tanX = orbitPoseScratch[3], tanZ = orbitPoseScratch[5];
            float tanYaw = (float) OrbitMotionMath.baseYawDegFromDir(tanX, tanZ);
            setBasisFromYawPitch(tanYaw, 0.0f);
            snapshotLivePoseFromCurrent();
            syncHorizontalView();
        }

        void syncWithEntity(ClientLevel level) {
            if (orbitMotion != null) {
                if (level != null) this.terrainLevel = level;
                if (!orbitFrozenCenter && anchorEntityId >= 0 && this.terrainLevel != null) {
                    Entity target = this.terrainLevel.getEntity(anchorEntityId);
                    if (target != null) {
                        prevOrbitCenterX = target.xo;
                        prevOrbitCenterY = target.yo;
                        prevOrbitCenterZ = target.zo;
                        orbitCenterX = target.getX();
                        orbitCenterY = target.getY();
                        orbitCenterZ = target.getZ();
                    }
                }
                return;
            }
            if (anchorEntityId < 0 || level == null || handoffFrozen || serverPose || followWorld) return;
            Entity target = level.getEntity(anchorEntityId);
            if (target == null) return;
            syncEntityAnchor(target);
        }

        void useHandAnchor(boolean offHand) {
            this.fromHand = true;
            this.offHand = offHand;
        }

        void syncEntityAnchor(Entity target) {
            if (fromHand) {
                sampleHandAnchor(target, 1.0F);
                syncLivePoseYawPitch(handPoseScratch[0], handPoseScratch[1], handPoseScratch[2],
                        target.getViewYRot(1.0F), target.getViewXRot(1.0F));
                return;
            }
            float yaw = fromEyes ? target.getYRot() : (Float.isNaN(fixedEntityYaw) ? target.getYRot() : fixedEntityYaw);
            float pitch = fromEyes ? target.getXRot() : 0.0f;
            syncLivePoseYawPitch(target.getX(), fromEyes ? target.getEyeY() : target.getY(), target.getZ(), yaw, pitch);
        }

        // The thrust pose uses the entity's view yaw/pitch for its forward axis. Use those
        // angles directly at both sample rates, including when looking straight up or down.
        private void sampleHandAnchor(Entity target, float fraction) {
            ClientEntityAttachedVfx.sampleLiveWeaponPose(
                    target, offHand, fraction, 0.0, 1.0, EnginePayloads.TRAIL_THRUST, handPoseScratch);
        }

        void useServerPose(Vec3 origin, Placement placement) {
            serverPose = true;
            followWorld = false;
            handoffFrozen = false;
            syncLivePose(origin.x, origin.y, origin.z, placement);
        }

        boolean useWorldPosition(Vec3 origin) {
            if (handoffFrozen) return false;
            if (followWorld) {
                // World positions are absolute. Retain the turn's basis, not the old entity's offsets.
                boolean moved = ox != origin.x || oy != origin.y || oz != origin.z;
                setOrigin(origin.x, origin.y, origin.z);
                return moved;
            }
            double oldX = liveOx, oldY = liveOy, oldZ = liveOz;
            syncLivePose(origin.x, origin.y, origin.z, initialPlacement);
            return liveOx != oldX || liveOy != oldY || liveOz != oldZ;
        }

        void syncLivePoseYawPitch(double x, double y, double z, float yawDeg, float pitchDeg) {
            if (handoffFrozen) return;
            setBasisFromYawPitch(yawDeg, pitchDeg);
            finishSyncLivePose(x, y, z);
        }

        void syncLivePose(double x, double y, double z, Placement p) {
            if (handoffFrozen) return;
            setBasisVectors(p.right, p.up, p.forward);
            finishSyncLivePose(x, y, z);
        }

        private void finishSyncLivePose(double x, double y, double z) {
            double fOff = serverPose ? 0.0 : forwardOffset;
            double rOff = serverPose ? 0.0 : rightOffset;
            double uOff = serverPose ? 0.0 : upOffset;
            this.ox = x + fOff * fwdX + uOff * upX + rOff * (-rightX);
            this.oy = y + fOff * fwdY + uOff * upY + rOff * (-rightY);
            this.oz = z + fOff * fwdZ + uOff * upZ + rOff * (-rightZ);
            snapshotLivePoseFromCurrent();
            syncHorizontalView();
        }

        void captureBothTickAnchors() {
            currRawOx = ox;
            currRawOy = oy;
            currRawOz = oz;
            writeRawBasis(currRawBasis);
            prevRawOx = currRawOx;
            prevRawOy = currRawOy;
            prevRawOz = currRawOz;
            System.arraycopy(currRawBasis, 0, prevRawBasis, 0, 9);

            currTickOx = ox + worldOffX();
            currTickOy = oy + worldOffY();
            currTickOz = oz + worldOffZ();
            writeCombinedBasis(rightX, rightY, rightZ, upX, upY, upZ, fwdX, fwdY, fwdZ, currTickBasis);
            prevTickOx = currTickOx;
            prevTickOy = currTickOy;
            prevTickOz = currTickOz;
            System.arraycopy(currTickBasis, 0, prevTickBasis, 0, 9);
            hasTickHistory = true;
        }

        void shiftTickAnchor() {
            if (!hasTickHistory) {
                captureBothTickAnchors();
                return;
            }
            prevRawOx = currRawOx;
            prevRawOy = currRawOy;
            prevRawOz = currRawOz;
            System.arraycopy(currRawBasis, 0, prevRawBasis, 0, 9);
            currRawOx = ox;
            currRawOy = oy;
            currRawOz = oz;
            writeRawBasis(currRawBasis);

            prevTickOx = currTickOx;
            prevTickOy = currTickOy;
            prevTickOz = currTickOz;
            System.arraycopy(currTickBasis, 0, prevTickBasis, 0, 9);
            currTickOx = ox + worldOffX();
            currTickOy = oy + worldOffY();
            currTickOz = oz + worldOffZ();
            writeCombinedBasis(rightX, rightY, rightZ, upX, upY, upZ, fwdX, fwdY, fwdZ, currTickBasis);
        }

        private boolean hasMotionSource() {
            return anchorEntityId >= 0 || serverWorldMotion || followWorld;
        }

        void applySubstepFraction(double tickFraction) {
            if (!hasMotionSource() || handoffFrozen || !hasTickHistory) return;
            double t = Math.clamp(tickFraction, 0.0, 1.0);
            this.ox = prevRawOx + (currRawOx - prevRawOx) * t;
            this.oy = prevRawOy + (currRawOy - prevRawOy) * t;
            this.oz = prevRawOz + (currRawOz - prevRawOz) * t;
            FrameInterpolator.slerpBasis(prevRawBasis, 0, currRawBasis, 0, t, qTmpA, qTmpB, subRawBasis, 0);
            this.rightX = subRawBasis[0]; this.rightY = subRawBasis[1]; this.rightZ = subRawBasis[2];
            this.upX    = subRawBasis[3]; this.upY    = subRawBasis[4]; this.upZ    = subRawBasis[5];
            this.fwdX   = subRawBasis[6]; this.fwdY   = subRawBasis[7]; this.fwdZ   = subRawBasis[8];
            syncHorizontalView();
        }

        private void writeRawBasis(double[] out) {
            out[0] = rightX; out[1] = rightY; out[2] = rightZ;
            out[3] = upX;    out[4] = upY;    out[5] = upZ;
            out[6] = fwdX;   out[7] = fwdY;   out[8] = fwdZ;
        }

        void applySubTickEntityPose(RenderSnapshot snapshot, double tickAlpha, float fraction) {
            if (orbitMotion != null && hasTickHistory && !handoffFrozen) {
                if (!orbitFrozenCenter && anchorEntityId >= 0 && terrainLevel != null) {
                    Entity target = terrainLevel.getEntity(anchorEntityId);
                    if (target != null) {
                        double simCx = prevOrbitCenterX + (orbitCenterX - prevOrbitCenterX) * tickAlpha;
                        double simCy = prevOrbitCenterY + (orbitCenterY - prevOrbitCenterY) * tickAlpha;
                        double simCz = prevOrbitCenterZ + (orbitCenterZ - prevOrbitCenterZ) * tickAlpha;
                        double liveX = net.minecraft.util.Mth.lerp(fraction, target.xo, target.getX());
                        double liveY = net.minecraft.util.Mth.lerp(fraction, target.yo, target.getY());
                        double liveZ = net.minecraft.util.Mth.lerp(fraction, target.zo, target.getZ());
                        double dx = liveX - simCx;
                        double dy = liveY - simCy;
                        double dz = liveZ - simCz;
                        if (dx * dx + dy * dy + dz * dz > 1.0e-12) {
                            snapshot.elements().applyAnchorDelta(
                                    simCx, simCy, simCz,
                                    liveX, liveY, liveZ, IDENTITY_BASIS);
                            snapshot.volumes().applyAnchorDelta(
                                    simCx, simCy, simCz,
                                    liveX, liveY, liveZ, IDENTITY_BASIS);
                        }
                    }
                }
                return;
            }
            if (anchorEntityId < 0 || handoffFrozen || serverPose || followWorld || terrainLevel == null || !hasTickHistory) return;
            Entity target = terrainLevel.getEntity(anchorEntityId);
            if (target == null) return;
            applyEntityAnchor(snapshot, tickAlpha, fraction, target);
        }

        void applyEntityAnchor(RenderSnapshot snapshot, double tickAlpha, float fraction, Entity target) {
            if (fromHand) {
                sampleHandAnchor(target, fraction);
                applyLiveEntityPoseToSnapshot(snapshot, tickAlpha, handPoseScratch[0], handPoseScratch[1],
                        handPoseScratch[2], target.getViewYRot(fraction), target.getViewXRot(fraction));
                return;
            }
            double liveX = net.minecraft.util.Mth.lerp(fraction, target.xo, target.getX());
            double liveY = net.minecraft.util.Mth.lerp(fraction, target.yo, target.getY())
                    + (fromEyes ? target.getEyeHeight() : 0.0);
            double liveZ = net.minecraft.util.Mth.lerp(fraction, target.zo, target.getZ());
            float yaw = Float.isNaN(fixedEntityYaw) ? target.getViewYRot(fraction) : fixedEntityYaw;
            float pitch = fromEyes ? target.getViewXRot(fraction) : 0.0F;
            applyLiveEntityPoseToSnapshot(snapshot, tickAlpha, liveX, liveY, liveZ, yaw, pitch);
        }

        void applyLiveEntityPoseToSnapshot(
                RenderSnapshot snapshot, double tickAlpha,
                double baseX, double baseY, double baseZ, float yawDeg, float pitchDeg
        ) {
            if (!hasTickHistory) return;
            double yawRad = Math.toRadians(yawDeg);
            double pitchRad = Math.toRadians(pitchDeg);
            double cp = Math.cos(pitchRad);
            double fx = -Math.sin(yawRad) * cp;
            double fy = -Math.sin(pitchRad);
            double fz = Math.cos(yawRad) * cp;
            double rx = Math.cos(yawRad);
            double rz = Math.sin(yawRad);
            double ux = fy * rz;
            double uy = fz * rx - fx * rz;
            double uz = -fy * rx;

            double liveOffX = (-rx) * offX + (-rz) * offZ;
            double liveOffZ = (-rz) * offX + rx * offZ;
            double liveAx = baseX + forwardOffset * fx + upOffset * ux + rightOffset * (-rx) + liveOffX;
            double liveAy = baseY + forwardOffset * fy + upOffset * uy + offY;
            double liveAz = baseZ + forwardOffset * fz + upOffset * uz + rightOffset * (-rz) + liveOffZ;
            writeCombinedBasis(rx, 0.0, rz, ux, uy, uz, fx, fy, fz, liveBasis);

            double t = Math.clamp(tickAlpha, 0.0, 1.0);
            double tickAx = prevTickOx + (currTickOx - prevTickOx) * t;
            double tickAy = prevTickOy + (currTickOy - prevTickOy) * t;
            double tickAz = prevTickOz + (currTickOz - prevTickOz) * t;
            FrameInterpolator.slerpBasis(prevTickBasis, 0, currTickBasis, 0, t, qTmpA, qTmpB, interpTickBasis, 0);

            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    deltaRot[col * 3 + row] = liveBasis[row] * interpTickBasis[col]
                            + liveBasis[3 + row] * interpTickBasis[3 + col]
                            + liveBasis[6 + row] * interpTickBasis[6 + col];
                }
            }

            snapshot.elements().applyAnchorDelta(tickAx, tickAy, tickAz, liveAx, liveAy, liveAz, deltaRot);
            snapshot.volumes().applyAnchorDelta(tickAx, tickAy, tickAz, liveAx, liveAy, liveAz, deltaRot);
        }

        private void writeCombinedBasis(
                double rx, double ry, double rz,
                double ux, double uy, double uz,
                double fx, double fy, double fz,
                double[] out
        ) {
            if (this.yawDeg != 0.0) {
                double nrx = rx * cosYaw - rz * sinYaw, nrz = rx * sinYaw + rz * cosYaw;
                double nux = ux * cosYaw - uz * sinYaw, nuz = ux * sinYaw + uz * cosYaw;
                double nfx = fx * cosYaw - fz * sinYaw, nfz = fx * sinYaw + fz * cosYaw;
                rx = nrx; rz = nrz;
                ux = nux; uz = nuz;
                fx = nfx; fz = nfz;
            }
            out[0] = rx; out[1] = ry; out[2] = rz;
            out[3] = ux; out[4] = uy; out[5] = uz;
            out[6] = fx; out[7] = fy; out[8] = fz;
        }

        @Override
        public void resolvePoint(CoordSpace coordSpace, double[] p, int o) {
            double lx = p[o], ly = p[o + 1], lz = p[o + 2];
            double wx, wy, wz;
            if (coordSpace == CoordSpace.WORLD) {
                wx = lx;
                wy = ly;
                wz = lz;
            } else {
                wx = rightX * lx + upX * ly + fwdX * lz;
                wy = rightY * lx + upY * ly + fwdY * lz;
                wz = rightZ * lx + upZ * ly + fwdZ * lz;
            }
            if (yawDeg != 0.0) {
                double rx = wx * cosYaw - wz * sinYaw;
                double rz = wx * sinYaw + wz * cosYaw;
                wx = rx;
                wz = rz;
            }
            p[o] = ox + worldOffX() + wx;
            p[o + 1] = oy + worldOffY() + wy;
            p[o + 2] = oz + worldOffZ() + wz;
        }

        @Override
        public void resolveVector(CoordSpace coordSpace, double[] v, int o) {
            double lx = v[o], ly = v[o + 1], lz = v[o + 2];
            double wx, wy, wz;
            if (coordSpace == CoordSpace.WORLD) {
                wx = lx;
                wy = ly;
                wz = lz;
            } else {
                wx = rightX * lx + upX * ly + fwdX * lz;
                wy = rightY * lx + upY * ly + fwdY * lz;
                wz = rightZ * lx + upZ * ly + fwdZ * lz;
            }
            if (yawDeg != 0.0) {
                double rx = wx * cosYaw - wz * sinYaw;
                double rz = wx * sinYaw + wz * cosYaw;
                wx = rx;
                wz = rz;
            }
            v[o] = wx;
            v[o + 1] = wy;
            v[o + 2] = wz;
        }

        @Override
        public void resolveBasis(CoordSpace coordSpace, double[] b, int o) {
            if (coordSpace == CoordSpace.WORLD && yawDeg == 0.0) return;
            for (int col = 0; col < 3; col++) {
                resolveVector(coordSpace, b, o + col * 3);
            }
        }
    }
}
