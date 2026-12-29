package dev.runrender.runtime.server;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.ChargeSessionManager;
import dev.runrender.engine.rules.CombatTriggerGate;
import dev.runrender.engine.rules.ComboChainTracker;
import dev.runrender.engine.rules.DamageImmunityTracker;
import dev.runrender.engine.rules.EnergyPool;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.engine.rules.SkillChargeTracker;
import dev.runrender.engine.rules.SpawnPatternCalculator;
import dev.runrender.engine.rules.StageInteractionResolver;
import dev.runrender.engine.rules.StatusTracker;
import dev.runrender.engine.rules.SustainTracker;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;

/**
 * All mutable server-side skill simulation state owned by a single {@link net.minecraft.server.MinecraftServer}
 * via {@link ServerSessionStore}.
 */
final class EngineServerState {
    // Allocated only by the privileged trace command; server-thread confined.
    CastTrace trace;
    PendingWindup tracedWindup;

    boolean tracing(StageInstance inst) {
        return trace != null && inst != null && trace.matches(inst.context.castId());
    }

    void clearTrace() {
        trace = null;
        tracedWindup = null;
    }

    void tickTrace(long now) {
        if (trace == null) return;
        if (trace.expired(now)) { clearTrace(); return; }
        if (!trace.open()) { tracedWindup = null; return; }
        if (now - trace.start >= CastTrace.CAPTURE_TICKS) {
            trace.stop("capture timeout");
            tracedWindup = null;
            return;
        }
        if (tracedWindup != null) {
            if (pendingWindups.get(trace.owner) == tracedWindup) return;
            tracedWindup = null;
            trace.stop("windup cancelled");
            return;
        }
        for (int i = 0; i < activeStages.size(); i++) if (tracing(activeStages.get(i))) return;
        for (int i = 0; i < pendingSalvos.size(); i++) if (trace.matches(pendingSalvos.get(i).context().castId())) return;
        trace.stop("finished");
    }

    final EnergyPool energy = new EnergyPool(SkillCatalog.config());
    final ChargeSessionManager charges = new ChargeSessionManager();
    final SkillChargeTracker skillCharges = new SkillChargeTracker();
    final RecastTracker recasts = new RecastTracker();
    final ComboChainTracker combos = new ComboChainTracker();
    final SustainTracker sustains = new SustainTracker();
    final DamageImmunityTracker immunity = new DamageImmunityTracker();
    final CombatTriggerGate triggers = new CombatTriggerGate();
    final StatusTracker status = new StatusTracker();
    final Map<UUID, ServerLevel> statusLevels = new HashMap<>();
    final Map<UUID, WeakReference<LivingEntity>> statusEntities = new HashMap<>();
    final Map<UUID, Integer> sentEntityStatusMasks = new HashMap<>();
    final Map<String, TagKey<DamageType>> damageTags = new HashMap<>();
    final Map<String, Identifier> parsedAssets = new HashMap<>();
    final Set<String> invalidAssets = new HashSet<>();
    final Map<UUID, String> selectedSkills = new HashMap<>();
    final Map<UUID, EngineHudSync.SentPreview> sentPreviews = new HashMap<>();
    final Map<UUID, WeakReference<ServerPlayer>> knownPlayers = new HashMap<>();
    final Map<UUID, EnginePayloads.HudSync> sentHuds = new HashMap<>();
    final Map<UUID, EnginePayloads.DockSync> sentDocks = new HashMap<>();
    final List<String> hudPassivesScratch = new ArrayList<>(12);
    final Map<UUID, EngineServerRuntime.LockedTarget> lockedTargets = new HashMap<>();
    final Map<UUID, BufferedPress> bufferedPresses = new HashMap<>();
    final Map<UUID, ControlLockState> controlLocks = new HashMap<>();
    final Map<UUID, PendingWindup> pendingWindups = new HashMap<>();
    final Map<UUID, SkillPoseSync.PoseOwner> skillPoses = new HashMap<>();
    final List<ComboChainTracker.ExpiredCombo> expiredCombosScratch = new ArrayList<>();
    final List<SustainTracker.StopEvent> sustainStoppedScratch = new ArrayList<>();
    final List<SustainTracker.ActiveSustain> sustainRepeatsScratch = new ArrayList<>();
    final List<UUID> lockPruneScratch = new ArrayList<>();
    final List<PendingWindup> windupReadyScratch = new ArrayList<>();
    final List<BufferedPress> bufferCheckScratch = new ArrayList<>();
    final List<StageInstance> dueStageClones = new ArrayList<>();
    final CasterEchoService casterEchoes = new CasterEchoService();
    final List<StageInstance> activeStages = new ArrayList<>();
    final StagePairIndex stagePairIndex = new StagePairIndex();
    final StageInteractionResolver.PairTracker stageInteractions = new StageInteractionResolver.PairTracker();
    private final LongOpenHashSet retiredStageIds = new LongOpenHashSet();
    private final LongPredicate retiredStage = retiredStageIds::contains;
    private long lastRetiredStageId;
    private int stagePairBatchDepth;
    final List<StageInteractionResolver.MatchedInteraction> stageMatchScratch = new ArrayList<>();
    final List<LivingEntity> nearbyCountScratch = new ArrayList<>();
    final List<PendingSalvo> pendingSalvos = new ArrayList<>();
    final List<List<SpawnPatternCalculator.SpawnSlot>> spawnSlotsPool = createSpawnSlotsPool();
    int spawnSlotsDepth = 0;
    final List<ChainResolver.StageRelayNode> chainStageRelaysScratch = new ArrayList<>();
    final Map<UUID, DisplacementService.ForcedMotionEntry> forcedMotions = new HashMap<>();
    final List<UUID> forcedMotionPruneScratch = new ArrayList<>();
    final List<DisplacementService.ForcedMotionEntry> forcedMotionStepScratch = new ArrayList<>();
    final List<StatusTracker.StatusSnapshot> statusSnapshotsScratch = new ArrayList<>();
    final List<UUID> resourceSyncScratch = new ArrayList<>();
    final Set<UUID> fullHudSyncScratch = new ObjectOpenHashSet<>();
    final List<StatusTracker.PulseEvent> statusPulsesScratch = new ArrayList<>();
    final List<StatusTracker.ExpiredEvent> statusExpiredScratch = new ArrayList<>();
    final List<StatusTracker.ExpiredEvent> shieldBrokenScratch = new ArrayList<>();
    final List<StatusTracker.VfxRenewal> statusVfxRenewalsScratch = new ArrayList<>();
    final List<DetonationScratchFrame> detonationScratchPool = createDetonationScratchPool();
    int detonationDepth = 0;
    final List<UUID> statusPruneIdsScratch = new ArrayList<>();
    final List<DetectorScratchFrame> detectorScratchPool = createDetectorScratchPool();
    int detectorScratchDepth = 0;
    final BallisticMotionMath.StepResult motionStepScratch = new BallisticMotionMath.StepResult();
    final double[] motionPosScratch = new double[3];
    final double[] orbitPoseScratch = new double[6];
    final BlockPos.MutableBlockPos terrainPosScratch = new BlockPos.MutableBlockPos();
    final SkillAimQueries.OrbSweep terrainSweepScratch = new SkillAimQueries.OrbSweep();
    final double[] vecScratch = new double[3];
    final ExprContext exprScratch = new ExprContext();
    final ConditionSpec.EnvironmentFacts envScratch = new ConditionSpec.EnvironmentFacts();
    final List<StatusTracker.ExpiredEvent> cleanseScratch = new ArrayList<>();
    final Map<UUID, Set<String>> grantedPassives = new HashMap<>();
    boolean grantedPassivesLoaded = false;
    final List<List<String>> passiveEvalScratchPool = createPassiveScratchPool();
    int passiveHookDepth = 0;
    static final int MAX_PASSIVE_HOOK_DEPTH = 4;
    int suppressDamageOnHitDepth = 0;
    record PreHitHpEntry(float hpPlusAbsorption, long gameTime, DamageSource source) {}

    final Map<UUID, Deque<PreHitHpEntry>> preHitHpStacks = new HashMap<>();
    final Set<String> exprWarnedKeys = new HashSet<>();
    long nextActiveInstanceId = 1L;
    long nextSustainSessionId = 1L;
    long nextWindupPoseToken = 1L;

    record BufferedPress(
            UUID playerUuid,
            String skillId,
            int correlationId,
            long expiresTick
    ) {}

    record ControlLockState(
            int lockMask,
            long startedTick,
            long expiresTick,
            int durationTicks
    ) {
        boolean isExpired(long nowTick) {
            return nowTick >= expiresTick;
        }
    }

    record PendingWindup(
            ServerLevel level,
            UUID casterUuid,
            SkillSpec spec,
            int stageIndex,
            double chargeRatio,
            double energySpent,
            boolean isComboStep,
            int comboStepIndex,
            long sustainSessionId,
            boolean cancelable,
            long releaseTick
    ) {}

    // Transition siblings keep cast identity without retargeting a stationary intermediate stage.
    record TransitionSibling(UUID castLockedTargetUuid, String entrySignal) {}

    record PendingSalvo(
            ServerLevel level,
            UUID casterUuid,
            WeakReference<Entity> casterRef,
            SkillSpec spec,
            int stageIndex,
            StageContext context,
            SpawnPatternCalculator.SpawnSlot slot,
            Vec3 eyes,
            Vec3 baseAim,
            Vec3 sweepAim,
            UUID lockedTargetUuid,
            long releaseTick,
            int comboStepIndex,
            long sustainSessionId,
            boolean trackCasterEyes,
            TransitionSibling sibling
    ) {
        PendingSalvo(
                ServerLevel level,
                UUID casterUuid,
                WeakReference<Entity> casterRef,
                SkillSpec spec,
                int stageIndex,
                StageContext context,
                SpawnPatternCalculator.SpawnSlot slot,
                Vec3 eyes,
                Vec3 baseAim,
                Vec3 sweepAim,
                UUID lockedTargetUuid,
                long releaseTick,
                int comboStepIndex
        ) {
            this(level, casterUuid, casterRef, spec, stageIndex, context, slot, eyes, baseAim, sweepAim,
                    lockedTargetUuid, releaseTick, comboStepIndex, 0L, false, null);
        }

        PendingSalvo(
                ServerLevel level,
                UUID casterUuid,
                WeakReference<Entity> casterRef,
                SkillSpec spec,
                int stageIndex,
                StageContext context,
                SpawnPatternCalculator.SpawnSlot slot,
                Vec3 eyes,
                Vec3 baseAim,
                Vec3 sweepAim,
                UUID lockedTargetUuid,
                long releaseTick
        ) {
            this(level, casterUuid, casterRef, spec, stageIndex, context, slot, eyes, baseAim, sweepAim,
                    lockedTargetUuid, releaseTick, 0, 0L, false, null);
        }
    }

    static final class DetectorScratchFrame {
        final List<TargetSelector.Candidate> candidates = new ArrayList<>();
        final List<ChainResolver.StrikeEvent> chainStrikes = new ArrayList<>();
        final int[] indices = new int[256];
        private int[] beamIndices = indices;

        // Beam contacts are filtered before capping. Never change other detectors' scratch capacity.
        int[] beamIndices(int count) {
            if (beamIndices.length < count) beamIndices = new int[Math.max(count, beamIndices.length * 2)];
            return beamIndices;
        }

        void clear() {
            candidates.clear();
            chainStrikes.clear();
        }
    }

    static final class DetonationScratchFrame {
        final List<StatusTracker.DetonateResult> results = new ArrayList<>();
        final List<String> triggerIds = new ArrayList<>();

        void clear() {
            results.clear();
            triggerIds.clear();
        }
    }

    private static List<List<SpawnPatternCalculator.SpawnSlot>> createSpawnSlotsPool() {
        List<List<SpawnPatternCalculator.SpawnSlot>> pool = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            pool.add(new ArrayList<>(8));
        }
        return pool;
    }

    List<SpawnPatternCalculator.SpawnSlot> acquireSpawnSlots() {
        if (spawnSlotsDepth >= spawnSlotsPool.size()) {
            spawnSlotsPool.add(new ArrayList<>(8));
        }
        List<SpawnPatternCalculator.SpawnSlot> slots = spawnSlotsPool.get(spawnSlotsDepth++);
        slots.clear();
        return slots;
    }

    void releaseSpawnSlots() {
        if (spawnSlotsDepth > 0) {
            spawnSlotsDepth--;
            spawnSlotsPool.get(spawnSlotsDepth).clear();
        }
    }

    private static List<DetectorScratchFrame> createDetectorScratchPool() {
        List<DetectorScratchFrame> pool = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            pool.add(new DetectorScratchFrame());
        }
        return pool;
    }

    DetectorScratchFrame acquireDetectorScratch() {
        if (detectorScratchDepth >= detectorScratchPool.size()) {
            detectorScratchPool.add(new DetectorScratchFrame());
        }
        DetectorScratchFrame frame = detectorScratchPool.get(detectorScratchDepth++);
        frame.clear();
        return frame;
    }

    void releaseDetectorScratch() {
        if (detectorScratchDepth > 0) {
            detectorScratchDepth--;
            detectorScratchPool.get(detectorScratchDepth).clear();
        }
    }

    private static List<DetonationScratchFrame> createDetonationScratchPool() {
        List<DetonationScratchFrame> pool = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            pool.add(new DetonationScratchFrame());
        }
        return pool;
    }

    DetonationScratchFrame acquireDetonationScratch() {
        if (detonationDepth >= detonationScratchPool.size()) {
            detonationScratchPool.add(new DetonationScratchFrame());
        }
        DetonationScratchFrame frame = detonationScratchPool.get(detonationDepth++);
        frame.clear();
        return frame;
    }

    private static List<List<String>> createPassiveScratchPool() {
        List<List<String>> pool = new ArrayList<>(MAX_PASSIVE_HOOK_DEPTH + 1);
        for (int i = 0; i <= MAX_PASSIVE_HOOK_DEPTH; i++) {
            pool.add(new ArrayList<>(8));
        }
        return pool;
    }

    void releaseDetonationScratch() {
        if (detonationDepth > 0) {
            detonationDepth--;
            detonationScratchPool.get(detonationDepth).clear();
        }
    }

    long allocateInstanceId() {
        return nextActiveInstanceId++;
    }

    void beginStagePairBatch() {
        stagePairBatchDepth++;
    }

    // Only permanent departures can wait: a transition reuses the ID and can interact again this tick.
    void retireStagePairs(long id) {
        if (stageInteractions.isEmpty()) return;
        if (stagePairBatchDepth == 0) {
            // Recasts can exit outside either sweep; no later flush is guaranteed.
            stageInteractions.clearStage(id);
            return;
        }
        lastRetiredStageId = id;
        retiredStageIds.add(id);
    }

    void endStagePairBatch() {
        if (stagePairBatchDepth > 0) stagePairBatchDepth--;
        if (stagePairBatchDepth != 0 || retiredStageIds.isEmpty()) return;
        try {
            if (retiredStageIds.size() == 1) stageInteractions.clearStage(lastRetiredStageId);
            else stageInteractions.clearStages(retiredStage);
        } finally {
            retiredStageIds.clear();
        }
    }

    void resetAll() {
        clearTrace();
        casterEchoes.clear();
        activeStages.clear();
        stageInteractions.clearAll();
        retiredStageIds.clear();
        stagePairBatchDepth = 0;
        stageMatchScratch.clear();
        pendingSalvos.clear();
        dueStageClones.clear();
        nearbyCountScratch.clear();
        for (int i = 0; i < spawnSlotsPool.size(); i++) spawnSlotsPool.get(i).clear();
        spawnSlotsDepth = 0;
        for (int i = 0; i < detectorScratchPool.size(); i++) detectorScratchPool.get(i).clear();
        detectorScratchDepth = 0;
        chainStageRelaysScratch.clear();
        forcedMotions.clear();
        forcedMotionPruneScratch.clear();
        forcedMotionStepScratch.clear();
        shieldBrokenScratch.clear();
        statusSnapshotsScratch.clear();
        charges.clearAll();
        skillCharges.clearAll();
        recasts.clearAll();
        combos.clearAll();
        sustains.clearAll();
        bufferedPresses.clear();
        controlLocks.clear();
        pendingWindups.clear();
        skillPoses.clear();
        expiredCombosScratch.clear();
        sustainStoppedScratch.clear();
        sustainRepeatsScratch.clear();
        lockPruneScratch.clear();
        windupReadyScratch.clear();
        bufferCheckScratch.clear();
        immunity.clear();
        triggers.clearAll();
        status.clearAll();
        statusLevels.clear();
        statusEntities.clear();
        sentEntityStatusMasks.clear();
        damageTags.clear();
        parsedAssets.clear();
        invalidAssets.clear();
        energy.clear();
        selectedSkills.clear();
        sentPreviews.clear();
        knownPlayers.clear();
        sentHuds.clear();
        sentDocks.clear();
        hudPassivesScratch.clear();
        lockedTargets.clear();
        resourceSyncScratch.clear();
        fullHudSyncScratch.clear();
        statusPulsesScratch.clear();
        statusExpiredScratch.clear();
        statusVfxRenewalsScratch.clear();
        detonationDepth = 0;
        for (DetonationScratchFrame frame : detonationScratchPool) {
            frame.clear();
        }
        statusPruneIdsScratch.clear();
        exprScratch.reset();
        envScratch.reset();
        cleanseScratch.clear();
        grantedPassives.clear();
        grantedPassivesLoaded = false;
        for (List<String> list : passiveEvalScratchPool) {
            list.clear();
        }
        passiveHookDepth = 0;
        suppressDamageOnHitDepth = 0;
        preHitHpStacks.clear();
        exprWarnedKeys.clear();
    }

    void pushPreHitHp(UUID targetUuid, float hpPlusAbsorption, long gameTime, DamageSource source) {
        if (targetUuid == null) return;
        Deque<PreHitHpEntry> stack = preHitHpStacks.computeIfAbsent(targetUuid, ignored -> new ArrayDeque<>(4));
        pruneStalePreHitEntries(stack, gameTime);
        float safeHp = (Float.isFinite(hpPlusAbsorption) && hpPlusAbsorption > 0.0f) ? hpPlusAbsorption : 0.0f;
        stack.addLast(new PreHitHpEntry(safeHp, gameTime, source));
    }

    double popMatchingPreHitHp(UUID targetUuid, long nowTick, DamageSource source) {
        if (targetUuid == null) return -1.0;
        Deque<PreHitHpEntry> stack = preHitHpStacks.get(targetUuid);
        if (stack == null || stack.isEmpty()) return -1.0;
        pruneStalePreHitEntries(stack, nowTick);
        double matched = -1.0;
        for (Iterator<PreHitHpEntry> it = stack.descendingIterator(); it.hasNext(); ) {
            PreHitHpEntry entry = it.next();
            if (entry.source() == source || (source != null && source.equals(entry.source()))) {
                matched = entry.hpPlusAbsorption();
                it.remove();
                break;
            }
        }
        if (stack.isEmpty()) {
            preHitHpStacks.remove(targetUuid);
        }
        return matched;
    }

    void clearPreHitHp(UUID targetUuid) {
        if (targetUuid != null) {
            preHitHpStacks.remove(targetUuid);
        }
    }

    private static void pruneStalePreHitEntries(Deque<PreHitHpEntry> stack, long nowTick) {
        for (Iterator<PreHitHpEntry> it = stack.iterator(); it.hasNext(); ) {
            if (it.next().gameTime() != nowTick) {
                it.remove();
            }
        }
    }

    Identifier resolveAssetId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        Identifier cached = parsedAssets.get(trimmed);
        if (cached != null) return cached;
        if (invalidAssets.contains(trimmed)) return null;
        Identifier parsed = Identifier.tryParse(trimmed);
        if (parsed == null) {
            invalidAssets.add(trimmed);
            return null;
        }
        parsedAssets.put(trimmed, parsed);
        return parsed;
    }

    static Identifier assetIdOrNull(String raw) {
        return raw == null || raw.isBlank() ? null : Identifier.tryParse(raw.trim());
    }
}
