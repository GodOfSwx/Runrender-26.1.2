package dev.runrender.runtime.server;

import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.VfxPayloads;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Authoritative server coordinator for synced RunRender effects.
 * Server never runs particle or render math; it owns IDs, anchor targets, late-join state, and lifetimes.
 */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class VfxServerRuntime {
    private static final double DEFAULT_MAX_SECONDS = 12.0;
    private static final double TICKS_PER_SECOND = ThreeBeatEnvelope.TICKS_PER_SECOND;

    private static final class VfxServerState {
        final AtomicLong nextId = new AtomicLong(1L);
        final Map<Long, ActiveEntry> active = new LinkedHashMap<>();
    }

    private static final ServerSessionStore<VfxServerState> SESSIONS = new ServerSessionStore<>(VfxServerState::new);
    private static volatile MinecraftServer lastActiveServer;

    private VfxServerRuntime() {}

    private static VfxServerState state(MinecraftServer server) {
        if (server != null) {
            lastActiveServer = server;
            return SESSIONS.get(server);
        }
        return SESSIONS.get(lastActiveServer);
    }

    private static VfxServerState findStateForEntry(long id) {
        VfxServerState current = SESSIONS.peek(lastActiveServer);
        if (current != null && current.active.containsKey(id)) {
            return current;
        }
        for (VfxServerState st : SESSIONS.snapshotValues()) {
            if (st.active.containsKey(id)) {
                return st;
            }
        }
        return null;
    }

    private static ActiveEntry findEntry(long id) {
        VfxServerState st = findStateForEntry(id);
        return st != null ? st.active.get(id) : null;
    }

    public static long start(Identifier asset, VfxAnchor anchor) {
        return start(asset, anchor, null, false, Map.of(), DEFAULT_MAX_SECONDS);
    }

    public static synchronized long start(
            Identifier asset,
            VfxAnchor anchor,
            String isolatedPhase,
            boolean loopIsolated,
            Map<String, Double> params,
            double maxDurationSeconds
    ) {
        return start(asset, anchor, isolatedPhase, loopIsolated, params, maxDurationSeconds, false, null, false);
    }

    public static long startHeldPhase(Identifier asset, VfxAnchor.EntityTarget anchor, String phase) {
        return start(asset, anchor, phase, false, Map.of(), 0.0, true, null, false);
    }

    private record BeamPose(Vec3 origin, Vec3 forward, String lengthParam, double length) {
        VfxPayloads.Control toControl(long id, long tick) {
            return beamControl(id, tick, origin, forward, lengthParam, length);
        }
    }

    private static VfxPayloads.Control beamControl(long id, long tick, Vec3 origin, Vec3 forward,
                                                   String lengthParam, double length) {
        return forward == null ? VfxPayloads.Control.setParam(id, tick, lengthParam, length)
                : VfxPayloads.Control.anchorPose(id, tick, origin, forward, lengthParam, length);
    }

    public static long startBeam(Identifier asset, VfxAnchor anchor, double durationSeconds,
                                 Vec3 origin, Vec3 forward, String lengthParam, double length) {
        return startBeam(asset, anchor, durationSeconds, origin, forward, lengthParam, length, Map.of());
    }

    public static long startBeam(Identifier asset, VfxAnchor anchor, double durationSeconds,
                                 Vec3 origin, Vec3 forward, String lengthParam, double length,
                                 Map<String, Double> extraParams) {
        Map<String, Double> merged = new LinkedHashMap<>();
        if (extraParams != null && !extraParams.isEmpty()) merged.putAll(extraParams);
        merged.put(lengthParam, length);
        return start(asset, anchor, null, false, merged, durationSeconds, false,
                new BeamPose(origin, forward, lengthParam, length), false);
    }

    public static long startMoving(Identifier asset, VfxAnchor anchor, Map<String, Double> params, double seconds) {
        if (!(anchor instanceof VfxAnchor.World)) throw new IllegalArgumentException("Expected a world anchor");
        return start(asset, anchor, null, false, params, seconds, false, null, true, null);
    }

    public static long startOrbit(Identifier asset, VfxAnchor anchor, VfxPayloads.OrbitMotion orbit,
                                  Map<String, Double> params, double maxDurationSeconds) {
        return start(asset, anchor, null, false, params, maxDurationSeconds, false, null, false, orbit);
    }

    private static synchronized long start(Identifier asset, VfxAnchor anchor, String isolatedPhase,
            boolean loopIsolated, Map<String, Double> params, double maxDurationSeconds, boolean holdAtEnd,
            BeamPose beamPose, boolean moving) {
        return start(asset, anchor, isolatedPhase, loopIsolated, params, maxDurationSeconds, holdAtEnd, beamPose, moving, null);
    }

    private static synchronized long start(Identifier asset, VfxAnchor anchor, String isolatedPhase,
            boolean loopIsolated, Map<String, Double> params, double maxDurationSeconds, boolean holdAtEnd,
            BeamPose beamPose, boolean moving, VfxPayloads.OrbitMotion orbit) {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(anchor, "anchor");

        ServerLevel level;
        byte anchorMode;
        int entityId;
        double x, y, z;
        float yaw, pitch;
        if (anchor instanceof VfxAnchor.World w) {
            level = w.level();
            anchorMode = VfxPayloads.ANCHOR_WORLD;
            entityId = -1;
            x = w.x();
            y = w.y();
            z = w.z();
            yaw = w.yawDeg();
            pitch = w.pitchDeg();
        } else {
            VfxAnchor.EntityTarget et = (VfxAnchor.EntityTarget) anchor;
            if (!(et.entity().level() instanceof ServerLevel sl)) {
                throw new IllegalArgumentException("Entity anchor must belong to a ServerLevel");
            }
            level = sl;
            anchorMode = et.fromHand()
                    ? (et.offHand() ? VfxPayloads.ANCHOR_ENTITY_OFFHAND : VfxPayloads.ANCHOR_ENTITY_HAND)
                    : (et.fromEyes() ? VfxPayloads.ANCHOR_ENTITY_EYES : VfxPayloads.ANCHOR_ENTITY);
            entityId = et.entity().getId();
            x = et.entity().getX();
            y = et.fromEyes() || et.fromHand() ? et.entity().getEyeY() : et.entity().getY();
            z = et.entity().getZ();
            yaw = et.entity().getYRot();
            pitch = (et.fromEyes() || et.fromHand()) ? et.entity().getXRot() : 0.0f;
            if (et.fixedYaw() != null) {
                anchorMode = VfxPayloads.ANCHOR_ENTITY_FIXED_YAW;
                yaw = et.fixedYaw();
            }
        }

        VfxServerState st = state(level.getServer());
        long id = st.nextId.getAndIncrement();
        long maxTicks = Math.max(1L, Math.round(Math.max(0.25, maxDurationSeconds) * TICKS_PER_SECOND));
        long now = level.getGameTime();
        long expiresAt = holdAtEnd ? Long.MAX_VALUE : now + maxTicks;
        ChunkPos chunk = ChunkPos.containing(BlockPos.containing(x, y, z));
        ActiveEntry entry = new ActiveEntry(
                id, level, level.dimension(), chunk, asset,
                isolatedPhase == null ? "" : isolatedPhase, loopIsolated,
                now, expiresAt, anchorMode, entityId, x, y, z, yaw, pitch, params,
                anchor instanceof VfxAnchor.EntityTarget t ? t.rightOffset() : 0,
                anchor instanceof VfxAnchor.EntityTarget t ? t.upOffset() : 0,
                anchor instanceof VfxAnchor.EntityTarget t ? t.forwardOffset() : 0,
                holdAtEnd, orbit);
        if (beamPose != null) entry.anchorPose = beamPose.toControl(id, now);
        if (moving) entry.anchorPose = VfxPayloads.Control.worldPosition(id, now, new Vec3(x, y, z));
        st.active.put(id, entry);

        VfxPayloads.Start payload = entry.toStartPayload();
        broadcastToTrackers(entry, payload);
        return id;
    }

    /** A distinct tracker with the original clock and replay log, not a fresh cast animation. */
    static synchronized long forkPlayback(ServerLevel level, long sourceId) {
        if (sourceId <= 0) return -1L;
        VfxServerState st = SESSIONS.peek(level.getServer());
        ActiveEntry src = st == null ? null : st.active.get(sourceId);
        if (src == null || src.level != level || level.getGameTime() >= src.expiresAtGameTime) return -1L;
        long id = st.nextId.getAndIncrement();
        ActiveEntry copy = new ActiveEntry(id, level, src.dimension, src.chunkPos, src.asset, src.isolatedPhase,
                src.loopIsolated, src.startGameTime, src.expiresAtGameTime, src.anchorMode, src.entityId,
                src.x, src.y, src.z, src.yaw, src.pitch, src.params, src.rightOffset, src.upOffset, src.forwardOffset,
                src.holdAtEnd, src.orbit);
        copy.motion = src.motion;
        if (src.replayAnchor != null) {
            var a = src.replayAnchor;
            copy.replayAnchor = new ReplayAnchor(a.mode(), a.entity(), a.pose() == null ? null : rebind(id, a.pose()));
        }
        for (var c : src.history) copy.history.add(rebind(id, c));
        if (src.anchorPose != null) copy.anchorPose = rebind(id, src.anchorPose);
        var start = copy.toStartPayload();
        st.active.put(id, copy);
        try {
            broadcastToTrackers(copy, start);
        } catch (RuntimeException ex) {
            st.active.remove(id);
            try { broadcastToTrackers(copy, VfxPayloads.Control.stop(id)); }
            catch (RuntimeException ignored) { ex.addSuppressed(ignored); }
            throw ex;
        }
        return id;
    }

    private static VfxPayloads.Control rebind(long id, VfxPayloads.Control c) {
        return new VfxPayloads.Control(id, c.action(), c.gameTime(), c.textArg(), c.numericArg(), c.targetPoint(), c.worldForward(), c.motion());
    }

    // Tracking follows the current motion. Start must still reconstruct the *original*
    // anchor first, or a new watcher would orbit retroactively from the cast tick.
    private record ReplayAnchor(byte mode, int entity, VfxPayloads.Control pose) {}

    static synchronized void changeMotion(long id, Vec3 point, Vec3 forward, Entity owner,
                                          VfxPayloads.OrbitMotion orbit) {
        var entry = findEntry(id);
        if (entry == null) return;
        if (owner != null && owner.level() != entry.level) throw new IllegalArgumentException("Wrong motion level");
        long now = entry.level.getGameTime();
        changeMotion(entry, point, forward, owner, new VfxPayloads.Motion(now, owner == null ? -1 : owner.getId(), orbit));
    }

    private static void changeMotion(ActiveEntry entry, Vec3 point, Vec3 forward, Entity owner,
                                     VfxPayloads.Motion motion) {
        var control = VfxPayloads.Control.motion(entry.id, entry.level.getGameTime(), point, forward, motion);
        var oldOwner = entry.anchorMode == VfxPayloads.ANCHOR_WORLD ? null : entry.level.getEntity(entry.entityId);
        var previous = motionWatchers(entry, oldOwner);
        if (entry.replayAnchor == null) {
            entry.replayAnchor = new ReplayAnchor(entry.anchorMode, entry.entityId, entry.anchorPose);
        }
        entry.motion = motion;
        entry.anchorMode = owner == null ? VfxPayloads.ANCHOR_WORLD : VfxPayloads.ANCHOR_ENTITY;
        entry.entityId = motion.entityId();
        entry.chunkPos = ChunkPos.containing(BlockPos.containing(point));
        entry.anchorPose = null;
        appendHistoryCapped(entry.history, control);
        var next = motionWatchers(entry, owner);
        VfxPayloads.Start start = null;
        for (var player : next) {
            if (previous.contains(player)) PacketDistributor.sendToPlayer(player, control);
            else {
                if (start == null) start = entry.toStartPayload();
                PacketDistributor.sendToPlayer(player, start);
            }
        }
        for (var player : previous) {
            if (!next.contains(player)) PacketDistributor.sendToPlayer(player, VfxPayloads.Control.stop(entry.id));
        }
    }

    private static Set<ServerPlayer> motionWatchers(ActiveEntry entry, Entity owner) {
        var map = entry.level.getChunkSource().chunkMap;
        if (owner == null && entry.anchorMode != VfxPayloads.ANCHOR_WORLD) {
            // Removed owner: seenBy is no longer reliable. Re-send Start at the new center.
            return Set.of();
        }
        var players = new LinkedHashSet<>(owner == null
                ? map.getPlayers(entry.chunkPos, false) : map.getPlayersWatching(owner));
        if (owner instanceof ServerPlayer self) players.add(self);
        return players;
    }

    public static synchronized void moveWorld(long id, Vec3 origin) {
        ActiveEntry entry = findEntry(id);
        if (entry == null || entry.anchorPose == null || entry.anchorPose.action() != VfxPayloads.ControlAction.WORLD_POSITION
                || origin.equals(entry.anchorPose.targetPoint())) return;
        updateWorldPoseAndBroadcast(entry, origin);
    }

    public static synchronized void freezeWorldPosition(long id, Vec3 origin) {
        ActiveEntry entry = findEntry(id);
        if (entry == null || origin == null) return;
        if (entry.motion != null && entry.motion.orbit() != null) {
            // HOLD_LAST_POSITION changes ownership, not the angular/radial clock.
            changeMotion(entry, origin, null, null, new VfxPayloads.Motion(entry.motion.epoch(), -1, entry.motion.orbit()));
            return;
        }
        if (entry.anchorMode != VfxPayloads.ANCHOR_WORLD) {
            Entity oldEntity = entry.level.getEntity(entry.entityId);
            entry.anchorMode = VfxPayloads.ANCHOR_WORLD;
            entry.entityId = -1;
            entry.x = origin.x;
            entry.y = origin.y;
            entry.z = origin.z;
            entry.anchorPose = VfxPayloads.Control.worldPosition(id, entry.level.getGameTime(), origin);
            entry.chunkPos = ChunkPos.containing(BlockPos.containing(origin));
            if (oldEntity != null) {
                // NeoForge returns seenBy only. Initial entity broadcasts include the player itself.
                var previous = entry.level.getChunkSource().chunkMap.getPlayersWatching(oldEntity);
                transferWorldWatchers(entry, previous, oldEntity instanceof ServerPlayer self ? self : null);
            } else {
                // An already removed entity no longer has a reliable watcher list.
                PacketDistributor.sendToPlayersTrackingChunk(entry.level, entry.chunkPos, entry.anchorPose);
            }
            return;
        }
        entry.x = origin.x;
        entry.y = origin.y;
        entry.z = origin.z;
        updateWorldPoseAndBroadcast(entry, origin);
    }

    private static void updateWorldPoseAndBroadcast(ActiveEntry entry, Vec3 origin) {
        long id = entry.id;
        entry.anchorPose = VfxPayloads.Control.worldPosition(id, entry.level.getGameTime(), origin);
        ChunkPos destination = ChunkPos.containing(BlockPos.containing(origin));
        if (entry.chunkPos.equals(destination)) {
            broadcastToTrackers(entry, entry.anchorPose);
            return;
        }
        var map = entry.level.getChunkSource().chunkMap;
        var old = map.getPlayers(entry.chunkPos, false);
        entry.chunkPos = destination;
        transferWorldWatchers(entry, old, null);
    }

    private static void transferWorldWatchers(ActiveEntry entry, List<ServerPlayer> old, ServerPlayer self) {
        var next = entry.level.getChunkSource().chunkMap.getPlayers(entry.chunkPos, false);
        VfxPayloads.Start start = null;
        for (ServerPlayer player : next) {
            if (player == self || old.contains(player)) PacketDistributor.sendToPlayer(player, entry.anchorPose);
            else {
                if (start == null) start = entry.toStartPayload();
                PacketDistributor.sendToPlayer(player, start);
            }
        }
        for (ServerPlayer player : old) {
            if (!next.contains(player)) PacketDistributor.sendToPlayer(player, VfxPayloads.Control.stop(entry.id));
        }
        if (self != null && !old.contains(self) && !next.contains(self)) {
            PacketDistributor.sendToPlayer(self, VfxPayloads.Control.stop(entry.id));
        }
    }

    public static synchronized boolean signal(long instanceId, String signalName) {
        return signal(instanceId, signalName, null);
    }

    public static synchronized void redirectFlight(long id, long tick, double fraction, Vec3 origin, Vec3 direction) {
        ActiveEntry entry = findEntry(id);
        if (entry != null) recordControl(entry, new VfxPayloads.Control(id, VfxPayloads.ControlAction.REDIRECT,
                tick, "", fraction, origin, direction));
    }

    public static synchronized boolean signal(long instanceId, String signalName, Vec3 targetPoint) {
        return signal(instanceId, signalName, targetPoint, null);
    }

    public static synchronized boolean signal(long instanceId, String signalName, Vec3 targetPoint, Vec3 explicitForward) {
        ActiveEntry entry = findEntry(instanceId);
        if (entry == null || signalName == null || signalName.isBlank()) return false;
        if (targetPoint != null && (!Double.isFinite(targetPoint.x)
                || !Double.isFinite(targetPoint.y) || !Double.isFinite(targetPoint.z))) return false;
        Vec3 worldForward = explicitForward;
        if (worldForward == null && targetPoint != null && entry.anchorMode != VfxPayloads.ANCHOR_WORLD) {
            Entity target = entry.level.getEntity(entry.entityId);
            if (target != null) worldForward = target.getLookAngle();
        }
        recordControl(entry, VfxPayloads.Control.signal(
                instanceId, entry.level.getGameTime(), signalName, targetPoint, worldForward));
        return true;
    }

    /** A manual hold can outlive its finite playback. Never claim another server's numeric ID. */
    static synchronized boolean prepareChargeRelease(ServerPlayer owner, long instanceId, Identifier asset,
                                                     double remainingSeconds) {
        ServerLevel level = owner.level();
        VfxServerState st = SESSIONS.peek(level.getServer());
        ActiveEntry entry = st == null ? null : st.active.get(instanceId);
        if (entry == null || entry.level != level || entry.anchorMode == VfxPayloads.ANCHOR_WORLD
                || entry.entityId != owner.getId() || entry.holdAtEnd || !entry.asset.equals(asset)) return false;
        if (level.getGameTime() >= entry.expiresAtGameTime) {
            // Release may run before this tick's expiry sweep. Retire only this owner's entry.
            st.active.remove(instanceId);
            broadcastToTrackers(entry, VfxPayloads.Control.stop(instanceId));
            return false;
        }
        lastActiveServer = level.getServer(); // The following param and signal use the original handle.
        return extendMinimumSeconds(entry, remainingSeconds);
    }

    public static synchronized boolean extendMinimumSeconds(long instanceId, double remainingSeconds) {
        return extendMinimumSeconds(findEntry(instanceId), remainingSeconds);
    }

    private static boolean extendMinimumSeconds(ActiveEntry entry, double remainingSeconds) {
        if (entry == null || !Double.isFinite(remainingSeconds) || remainingSeconds <= 0.0) return false;
        if (entry.holdAtEnd || entry.expiresAtGameTime == Long.MAX_VALUE) return true;
        long now = entry.level.getGameTime();
        long minExpiry = now + Math.max(1L, Math.round(remainingSeconds * TICKS_PER_SECOND));
        if (minExpiry > entry.expiresAtGameTime) {
            entry.expiresAtGameTime = minExpiry;
            broadcastToTrackers(entry, VfxPayloads.Control.extend(entry.id, minExpiry));
        }
        return true;
    }

    public static synchronized int signalAll(String signalName) {
        VfxServerState st = SESSIONS.peek(lastActiveServer);
        if (st == null || signalName == null || signalName.isBlank() || st.active.isEmpty()) return 0;
        int count = 0;
        for (ActiveEntry entry : st.active.values()) {
            recordControl(entry, VfxPayloads.Control.signal(entry.id, entry.level.getGameTime(), signalName, null));
            count++;
        }
        return count;
    }

    public static synchronized boolean setParam(long instanceId, String paramName, double value) {
        ActiveEntry entry = findEntry(instanceId);
        if (entry == null || paramName == null || paramName.isBlank() || !Double.isFinite(value)) return false;
        var beam = entry.anchorPose;
        if (beam != null && paramName.equals(beam.textArg())) {
            publishBeamState(entry, beam.targetPoint(), beam.worldForward(), paramName, Math.max(0.0, value));
            return true;
        }
        recordControl(entry, VfxPayloads.Control.setParam(instanceId, entry.level.getGameTime(), paramName, value));
        return true;
    }

    public static synchronized void updateBeamAnchor(long id, Vec3 origin, Vec3 forward,
                                                      String lengthParam, double length) {
        ActiveEntry entry = findEntry(id);
        if (entry != null) publishBeamState(entry, origin, forward, lengthParam, length);
    }

    private static void publishBeamState(ActiveEntry entry, Vec3 origin, Vec3 forward, String lengthParam, double length) {
        var previous = entry.anchorPose;
        if (previous != null && previous.numericArg() == length && previous.textArg().equals(lengthParam)
                && Objects.equals(previous.worldForward(), forward)
                && (forward == null || previous.targetPoint().equals(origin))) return;
        entry.anchorPose = beamControl(entry.id, entry.level.getGameTime(), origin, forward, lengthParam, length);
        broadcastToTrackers(entry, entry.anchorPose);
    }

    public static synchronized boolean stop(long instanceId) {
        VfxServerState st = findStateForEntry(instanceId);
        ActiveEntry removed = st != null ? st.active.remove(instanceId) : null;
        if (removed == null) return false;
        broadcastToTrackers(removed, VfxPayloads.Control.stop(instanceId));
        return true;
    }

    public static synchronized int stopAll() {
        VfxServerState st = SESSIONS.peek(lastActiveServer);
        if (st == null || st.active.isEmpty()) return 0;
        int count = st.active.size();
        for (ActiveEntry entry : st.active.values()) {
            broadcastToTrackers(entry, VfxPayloads.Control.stop(entry.id));
        }
        st.active.clear();
        return count;
    }

    public static synchronized int activeCount() {
        VfxServerState st = SESSIONS.peek(lastActiveServer);
        return st != null ? st.active.size() : 0;
    }

    private static void recordControl(ActiveEntry entry, VfxPayloads.Control control) {
        appendHistoryCapped(entry.history, control);
        broadcastToTrackers(entry, control);
    }

    static void appendHistoryCapped(List<VfxPayloads.Control> history, VfxPayloads.Control control) {
        if (control.action() == VfxPayloads.ControlAction.SET_PARAM && !history.isEmpty()) {
            var last = history.getLast();
            // Only adjacent writes to the same parameter at the same instant are interchangeable.
            // Older writes affect simulation; a signal or redirect may observe the earlier value.
            if (last.action() == VfxPayloads.ControlAction.SET_PARAM
                    && last.instanceId() == control.instanceId()
                    && last.gameTime() == control.gameTime()
                    && last.textArg().equals(control.textArg())) {
                history.set(history.size() - 1, control);
                return;
            }
        }
        while (history.size() >= VfxPayloads.MAX_HISTORY) {
            history.remove(replayEvictionIndex(history, control));
        }
        history.add(control);
    }

    // Overflow is approximate: keep the latest motion and each parameter's latest write
    // at its original position, not in Start.params (which would apply it at time zero).
    // Search only a full, bounded history; no per-instance index or temporary collection.
    private static int replayEvictionIndex(List<VfxPayloads.Control> history, VfxPayloads.Control incoming) {
        int oldestTransient = -1;
        for (int i = 0; i < history.size(); i++) {
            var old = history.get(i);
            if (old.motion() == null && old.action() != VfxPayloads.ControlAction.SET_PARAM) {
                if (oldestTransient < 0) oldestTransient = i;
                continue;
            }
            // Prefer a superseded write or motion over losing a signal or redirect.
            for (int j = i + 1; j <= history.size(); j++) {
                var newer = j == history.size() ? incoming : history.get(j);
                if (newer.action() == old.action()
                        && (old.motion() != null || old.textArg().equals(newer.textArg()))) return i;
            }
        }
        if (oldestTransient >= 0) return oldestTransient;
        // Distinct current values alone fill the packet. Drop the oldest parameter,
        // never the sole surviving motion change.
        return history.getFirst().motion() == null ? 0 : 1;
    }

    // Let the engine turn a departed orbit anchor into HOLD_LAST_POSITION before expiry.
    @SubscribeEvent(priority = EventPriority.LOW)
    public static synchronized void onServerTick(ServerTickEvent.Post event) {
        VfxServerState st = SESSIONS.peek(event.getServer());
        if (st == null || st.active.isEmpty()) return;
        var iterator = st.active.entrySet().iterator();
        while (iterator.hasNext()) {
            ActiveEntry entry = iterator.next().getValue();
            long now = entry.level.getGameTime();
            boolean expired = now >= entry.expiresAtGameTime;
            boolean missingEntity = false;
            if (entry.anchorMode != VfxPayloads.ANCHOR_WORLD) {
                Entity target = entry.level.getEntity(entry.entityId);
                missingEntity = target == null || !target.isAddedToLevel();
                if (!missingEntity) {
                    entry.chunkPos = ChunkPos.containing(target.blockPosition());
                }
            }
            if (expired || missingEntity) {
                broadcastToTrackers(entry, VfxPayloads.Control.stop(entry.id));
                iterator.remove();
            }
        }
    }

    @SubscribeEvent
    public static synchronized void onChunkWatch(ChunkWatchEvent.Sent event) {
        VfxServerState st = SESSIONS.peek(event.getLevel().getServer());
        if (st == null || st.active.isEmpty()) return;
        ServerPlayer player = event.getPlayer();
        ResourceKey<Level> dim = event.getLevel().dimension();
        ChunkPos pos = event.getPos();
        long now = event.getLevel().getGameTime();
        for (ActiveEntry entry : st.active.values()) {
            if (entry.isLiveInChunk(dim, pos, now)) {
                PacketDistributor.sendToPlayer(player, entry.toStartPayload());
            }
        }
    }

    @SubscribeEvent
    public static synchronized void onChunkUnWatch(ChunkWatchEvent.UnWatch event) {
        ServerLevel level = event.getLevel();
        VfxServerState st = SESSIONS.peek(level.getServer());
        if (st == null || st.active.isEmpty()) return;
        ServerPlayer player = event.getPlayer();
        ChunkPos pos = event.getPos();
        // ChunkMap fires UnWatch before replacing the view and clearing pending sends.
        // Skip known unsent chunks, dimension changes and listeners leaving play.
        if (player.level() != level || !player.connection.isAcceptingMessages()
                || !level.getChunkSource().chunkMap.isChunkTracked(player, pos.x(), pos.z())) return;
        ResourceKey<Level> dim = level.dimension();
        long now = level.getGameTime();
        for (ActiveEntry entry : st.active.values()) {
            if (entry.isLiveInChunk(dim, pos, now)) {
                // Only this watcher leaves. Other viewers and re-entry still need the live entry.
                PacketDistributor.sendToPlayer(player, VfxPayloads.Control.stop(entry.id));
            }
        }
    }

    @SubscribeEvent
    public static synchronized void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        Entity target = event.getTarget();
        MinecraftServer server = target.level() instanceof ServerLevel sl ? sl.getServer() : null;
        VfxServerState st = SESSIONS.peek(server);
        if (st == null || st.active.isEmpty()) return;
        ResourceKey<Level> dim = target.level().dimension();
        long now = target.level().getGameTime();
        int targetId = target.getId();
        for (ActiveEntry entry : st.active.values()) {
            if (entry.anchorMode != VfxPayloads.ANCHOR_WORLD
                    && entry.entityId == targetId
                    && entry.dimension.equals(dim)
                    && now < entry.expiresAtGameTime) {
                PacketDistributor.sendToPlayer(player, entry.toStartPayload());
            }
        }
    }

    @SubscribeEvent
    public static synchronized void onStopTracking(PlayerEvent.StopTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
                || !(event.getTarget().level() instanceof ServerLevel level)
                || player == event.getTarget() || player.level() != level || player.connection == null
                || !player.connection.isAcceptingMessages()) return;
        var st = SESSIONS.peek(level.getServer());
        if (st == null) return;
        for (var entry : st.active.values()) {
            // Plain entity attachments have their own client-side lifetime. A transitioned
            // orbit was originally a world effect, so the previous source cannot retire it.
            if (entry.motion != null && entry.level == level && entry.anchorMode != VfxPayloads.ANCHOR_WORLD
                    && entry.entityId == event.getTarget().getId()) {
                PacketDistributor.sendToPlayer(player, VfxPayloads.Control.stop(entry.id));
            }
        }
    }

    @SubscribeEvent
    public static synchronized void onServerStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        lastActiveServer = server;
        SESSIONS.remove(server);
    }

    @SubscribeEvent
    public static synchronized void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        SESSIONS.remove(server);
        SESSIONS.remove(null);
        if (lastActiveServer == server) {
            lastActiveServer = null;
        }
    }

    private static void broadcastToTrackers(ActiveEntry entry, net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        if (entry.anchorMode == VfxPayloads.ANCHOR_WORLD) {
            PacketDistributor.sendToPlayersTrackingChunk(entry.level, entry.chunkPos, payload);
            return;
        }
        Entity entity = entry.level.getEntity(entry.entityId);
        if (entity != null) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(entity, payload);
        } else {
            PacketDistributor.sendToPlayersTrackingChunk(entry.level, entry.chunkPos, payload);
        }
    }

    private static final class ActiveEntry {
        final long id;
        final ServerLevel level;
        final ResourceKey<Level> dimension;
        ChunkPos chunkPos;
        final Identifier asset;
        final String isolatedPhase;
        final boolean loopIsolated;
        final long startGameTime;
        long expiresAtGameTime;
        byte anchorMode;
        int entityId;
        double x, y, z;
        final float yaw, pitch;
        final Map<String, Double> params;
        final double rightOffset;
        final double upOffset;
        final double forwardOffset;
        final boolean holdAtEnd;
        final VfxPayloads.OrbitMotion orbit;
        final List<VfxPayloads.Control> history = new ArrayList<>();
        VfxPayloads.Control anchorPose;
        ReplayAnchor replayAnchor;
        VfxPayloads.Motion motion;

        ActiveEntry(
                long id, ServerLevel level, ResourceKey<Level> dimension, ChunkPos chunkPos, Identifier asset,
                String isolatedPhase, boolean loopIsolated, long startGameTime, long expiresAtGameTime,
                byte anchorMode, int entityId, double x, double y, double z, float yaw, float pitch,
                Map<String, Double> params, double rightOffset, double upOffset, double forwardOffset,
                boolean holdAtEnd, VfxPayloads.OrbitMotion orbit
        ) {
            this.id = id;
            this.level = level;
            this.dimension = dimension;
            this.chunkPos = chunkPos;
            this.asset = asset;
            this.isolatedPhase = isolatedPhase;
            this.loopIsolated = loopIsolated;
            this.startGameTime = startGameTime;
            this.expiresAtGameTime = expiresAtGameTime;
            this.anchorMode = anchorMode;
            this.entityId = entityId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.rightOffset = rightOffset;
            this.upOffset = upOffset;
            this.forwardOffset = forwardOffset;
            this.holdAtEnd = holdAtEnd;
            this.orbit = orbit;
            this.params = params == null ? new LinkedHashMap<>() : new LinkedHashMap<>(params);
        }

        boolean isLiveInChunk(ResourceKey<Level> dim, ChunkPos pos, long now) {
            return anchorMode == VfxPayloads.ANCHOR_WORLD && dimension.equals(dim)
                    && chunkPos.equals(pos) && now < expiresAtGameTime;
        }

        VfxPayloads.Start toStartPayload() {
            return new VfxPayloads.Start(
                    id, asset, isolatedPhase, loopIsolated, startGameTime, expiresAtGameTime,
                    replayAnchor == null ? anchorMode : replayAnchor.mode(),
                    replayAnchor == null ? entityId : replayAnchor.entity(),
                    x, y, z, yaw, pitch, params, history, forwardOffset, holdAtEnd,
                    replayAnchor == null ? anchorPose : replayAnchor.pose(), rightOffset, upOffset, orbit);
        }
    }
}
