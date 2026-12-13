package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure server-authoritative gameplay specification for one data-driven skill loaded from
 * {@code data/<namespace>/skills/<path>.json} ({@code schema_version: 2}).
 * Execution is composed from ordered {@link SkillStageSpec} entries.
 */
public record SkillSpec(
        String id,
        String displayName,
        int cooldownTicks,
        double energyCost,
        double interruptDamage,
        int maxCharges,
        ChargeSpec charge,
        List<SkillStageSpec> stages,
        MobilitySpec mobility,
        VfxBinding vfx,
        boolean allowLockOn,
        DamageImmunity damageImmunity,
        TargetFilter targetFilter,
        StatusSpec.SkillStatuses statuses,
        RecastSpec recast,
        List<HitTriggerSpec> hitTriggers,
        CastOriginSpec castOrigin,
        List<DisplacementSpec> displacements,
        ComboChainSpec comboChain,
        SustainSpec sustain,
        CastPhaseSpec castPhase,
        ExprValue cooldownExpr,
        ExprValue energyCostExpr,
        List<String> passiveIds,
        CasterEchoSpec casterEcho,
        SkillAnimationSpec animation
) {
    /** Source-compatible constructor for skills without client player animation bindings. */
    public SkillSpec(String id, String displayName, int cooldownTicks, double energyCost, double interruptDamage,
                    int maxCharges, ChargeSpec charge, List<SkillStageSpec> stages, MobilitySpec mobility,
                    VfxBinding vfx, boolean allowLockOn, DamageImmunity damageImmunity, TargetFilter targetFilter,
                    StatusSpec.SkillStatuses statuses, RecastSpec recast, List<HitTriggerSpec> hitTriggers,
                    CastOriginSpec castOrigin, List<DisplacementSpec> displacements, ComboChainSpec comboChain,
                    SustainSpec sustain, CastPhaseSpec castPhase, ExprValue cooldownExpr, ExprValue energyCostExpr,
                    List<String> passiveIds, CasterEchoSpec casterEcho) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages, mobility,
                vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast, hitTriggers, castOrigin,
                displacements, comboChain, sustain, castPhase, cooldownExpr, energyCostExpr, passiveIds, casterEcho,
                SkillAnimationSpec.NONE);
    }

    /** Source-compatible constructor for skills without a caster echo. */
    public SkillSpec(String id, String displayName, int cooldownTicks, double energyCost, double interruptDamage,
                    int maxCharges, ChargeSpec charge, List<SkillStageSpec> stages, MobilitySpec mobility,
                    VfxBinding vfx, boolean allowLockOn, DamageImmunity damageImmunity, TargetFilter targetFilter,
                    StatusSpec.SkillStatuses statuses, RecastSpec recast, List<HitTriggerSpec> hitTriggers,
                    CastOriginSpec castOrigin, List<DisplacementSpec> displacements, ComboChainSpec comboChain,
                    SustainSpec sustain, CastPhaseSpec castPhase, ExprValue cooldownExpr, ExprValue energyCostExpr,
                    List<String> passiveIds) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages, mobility,
                vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast, hitTriggers, castOrigin,
                displacements, comboChain, sustain, castPhase, cooldownExpr, energyCostExpr, passiveIds, null);
    }

    public SkillSpec(
            String id,
            String displayName,
            int cooldownTicks,
            double energyCost,
            double interruptDamage,
            int maxCharges,
            ChargeSpec charge,
            List<SkillStageSpec> stages,
            MobilitySpec mobility,
            VfxBinding vfx,
            boolean allowLockOn,
            DamageImmunity damageImmunity,
            TargetFilter targetFilter,
            StatusSpec.SkillStatuses statuses,
            RecastSpec recast,
            List<HitTriggerSpec> hitTriggers,
            CastOriginSpec castOrigin,
            List<DisplacementSpec> displacements,
            ComboChainSpec comboChain,
            SustainSpec sustain,
            CastPhaseSpec castPhase,
            ExprValue cooldownExpr,
            ExprValue energyCostExpr
    ) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages,
                mobility, vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast,
                hitTriggers, castOrigin, displacements, comboChain, sustain, castPhase,
                cooldownExpr, energyCostExpr, List.of());
    }

    public SkillSpec(
            String id,
            String displayName,
            int cooldownTicks,
            double energyCost,
            double interruptDamage,
            int maxCharges,
            ChargeSpec charge,
            List<SkillStageSpec> stages,
            MobilitySpec mobility,
            VfxBinding vfx,
            boolean allowLockOn,
            DamageImmunity damageImmunity,
            TargetFilter targetFilter,
            StatusSpec.SkillStatuses statuses,
            RecastSpec recast,
            List<HitTriggerSpec> hitTriggers,
            CastOriginSpec castOrigin,
            List<DisplacementSpec> displacements,
            ComboChainSpec comboChain,
            SustainSpec sustain,
            CastPhaseSpec castPhase
    ) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages,
                mobility, vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast,
                hitTriggers, castOrigin, displacements, comboChain, sustain, castPhase,
                ExprValue.constant(cooldownTicks), ExprValue.constant(energyCost), List.of());
    }
    public SkillSpec(
            String id,
            String displayName,
            int cooldownTicks,
            double energyCost,
            double interruptDamage,
            int maxCharges,
            ChargeSpec charge,
            List<SkillStageSpec> stages,
            MobilitySpec mobility,
            VfxBinding vfx,
            boolean allowLockOn,
            DamageImmunity damageImmunity,
            TargetFilter targetFilter,
            StatusSpec.SkillStatuses statuses,
            RecastSpec recast,
            List<HitTriggerSpec> hitTriggers,
            CastOriginSpec castOrigin,
            List<DisplacementSpec> displacements
    ) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages,
                mobility, vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast,
                hitTriggers, castOrigin, displacements,
                ComboChainSpec.NONE, SustainSpec.NONE, CastPhaseSpec.NONE);
    }

    public SkillSpec(
            String id,
            String displayName,
            int cooldownTicks,
            double energyCost,
            double interruptDamage,
            int maxCharges,
            ChargeSpec charge,
            List<SkillStageSpec> stages,
            MobilitySpec mobility,
            VfxBinding vfx,
            boolean allowLockOn,
            DamageImmunity damageImmunity,
            TargetFilter targetFilter,
            StatusSpec.SkillStatuses statuses,
            RecastSpec recast,
            List<HitTriggerSpec> hitTriggers,
            CastOriginSpec castOrigin
    ) {
        this(id, displayName, cooldownTicks, energyCost, interruptDamage, maxCharges, charge, stages,
                mobility, vfx, allowLockOn, damageImmunity, targetFilter, statuses, recast,
                hitTriggers, castOrigin, List.of());
    }
    public enum MobilityKind {
        NONE,
        DASH,
        LEAP
    }

    public record ChargeSpec(int minTicks, int maxTicks, boolean autoReleaseAtMax) {
        public static final ChargeSpec INSTANT = new ChargeSpec(0, 0, false);

        public ChargeSpec {
            if (minTicks < 0 || maxTicks < minTicks || maxTicks > 20 * 30) {
                throw new IllegalArgumentException("Invalid charge ticks: " + minTicks + ".." + maxTicks);
            }
        }

        public boolean requiresHold() {
            return minTicks > 0 || maxTicks > 0;
        }

        public double ratioForHeldTicks(int heldTicks) {
            if (maxTicks <= minTicks) return heldTicks >= minTicks ? 1.0 : 0.0;
            return Math.clamp((double) (heldTicks - minTicks) / (maxTicks - minTicks), 0.0, 1.0);
        }
    }

    public record MobilitySpec(MobilityKind kind, double strength, double lift) {
        public static final MobilitySpec NONE = new MobilitySpec(MobilityKind.NONE, 0.0, 0.0);

        public MobilitySpec {
            Objects.requireNonNull(kind, "mobility.kind");
            if (!Double.isFinite(strength) || strength < 0.0 || strength > 4.0
                    || !Double.isFinite(lift) || lift < -1.0 || lift > 2.5) {
                throw new IllegalArgumentException("Invalid mobility strength or lift");
            }
        }

        public boolean active() {
            return kind != MobilityKind.NONE && (strength > 1.0e-5 || Math.abs(lift) > 1.0e-5);
        }
    }

    public record VfxBinding(
            String asset,
            String releaseSignal,
            String hitSignal,
            String chargeParam,
            double minParamScale,
            double maxParamScale,
            double tailSeconds
    ) {
        public VfxBinding {
            asset = DamageImmunity.optionalAssetId(asset, "vfx.asset");
            if (asset.isEmpty()) {
                throw new IllegalArgumentException("vfx.asset is required");
            }
            releaseSignal = releaseSignal == null ? "release" : releaseSignal;
            hitSignal = hitSignal == null ? "hit" : hitSignal;
            chargeParam = chargeParam == null ? "" : chargeParam;
            if (!Double.isFinite(minParamScale) || minParamScale <= 0.0
                    || !Double.isFinite(maxParamScale) || maxParamScale < minParamScale) {
                throw new IllegalArgumentException("Invalid vfx param scale bounds");
            }
            if (!Double.isFinite(tailSeconds) || tailSeconds < 0.25 || tailSeconds > 30.0) {
                throw new IllegalArgumentException("Invalid vfx.tail_seconds: " + tailSeconds);
            }
        }

        public double scaleForCharge(double chargeRatio) {
            double t = Math.clamp(chargeRatio, 0.0, 1.0);
            return minParamScale + (maxParamScale - minParamScale) * t;
        }
    }

    public record EngineResourceConfig(
            double maxEnergy, double regenPerTick, String defaultSkill, int inputBufferTicks, List<String> defaultPassives
    ) {
        public static final int DEFAULT_INPUT_BUFFER_TICKS = 4;
        public static final EngineResourceConfig DEFAULT =
                new EngineResourceConfig(100.0, 0.65, "", DEFAULT_INPUT_BUFFER_TICKS, List.of());

        public EngineResourceConfig(double maxEnergy, double regenPerTick, String defaultSkill) {
            this(maxEnergy, regenPerTick, defaultSkill, DEFAULT_INPUT_BUFFER_TICKS, List.of());
        }

        public EngineResourceConfig(double maxEnergy, double regenPerTick, String defaultSkill, int inputBufferTicks) {
            this(maxEnergy, regenPerTick, defaultSkill, inputBufferTicks, List.of());
        }

        public EngineResourceConfig {
            if (!Double.isFinite(maxEnergy) || maxEnergy <= 0.0) {
                throw new IllegalArgumentException("max_energy must be positive");
            }
            if (!Double.isFinite(regenPerTick) || regenPerTick < 0.0) {
                throw new IllegalArgumentException("regen_per_tick must be non-negative");
            }
            defaultSkill = CatalogIds.qualify(defaultSkill);
            if (inputBufferTicks < 0 || inputBufferTicks > 12) {
                throw new IllegalArgumentException("Invalid input_buffer_ticks: " + inputBufferTicks);
            }
            defaultPassives = canonicalPassiveIds(defaultPassives);
        }
    }

    public SkillSpec {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        if (displayName == null || displayName.isBlank()) displayName = id;
        cooldownExpr = cooldownExpr != null ? cooldownExpr : ExprValue.constant(cooldownTicks);
        energyCostExpr = energyCostExpr != null ? energyCostExpr : ExprValue.constant(energyCost);
        cooldownTicks = cooldownExpr.isConstant() ? (int) Math.round(cooldownExpr.constantValue()) : 0;
        energyCost = energyCostExpr.isConstant() ? energyCostExpr.constantValue() : 0.0;
        if (cooldownTicks < 0 || cooldownTicks > 20 * 300) {
            throw new IllegalArgumentException("Invalid cooldown_ticks: " + cooldownTicks);
        }
        if (!Double.isFinite(energyCost) || energyCost < 0.0) {
            throw new IllegalArgumentException("Invalid energy_cost: " + energyCost);
        }
        if (!Double.isFinite(interruptDamage) || interruptDamage < 0.0) {
            throw new IllegalArgumentException("Invalid interrupt_damage: " + interruptDamage);
        }
        if (maxCharges < 1 || maxCharges > 16) {
            throw new IllegalArgumentException("Invalid max_charges: " + maxCharges);
        }
        charge = Objects.requireNonNullElse(charge, ChargeSpec.INSTANT);
        if (stages == null || stages.isEmpty()) {
            throw new IllegalArgumentException("At least one skill stage is required");
        }
        stages = List.copyOf(stages);
        validateStageGraph(stages);
        mobility = Objects.requireNonNullElse(mobility, MobilitySpec.NONE);
        targetFilter = Objects.requireNonNullElse(targetFilter, TargetFilter.DEFAULT);
        statuses = Objects.requireNonNullElse(statuses, StatusSpec.SkillStatuses.NONE);
        recast = Objects.requireNonNullElse(recast, RecastSpec.NONE);
        hitTriggers = hitTriggers == null ? List.of() : List.copyOf(hitTriggers);
        displacements = displacements == null ? List.of() : List.copyOf(displacements);
        comboChain = Objects.requireNonNullElse(comboChain, ComboChainSpec.NONE);
        sustain = Objects.requireNonNullElse(sustain, SustainSpec.NONE);
        castPhase = Objects.requireNonNullElse(castPhase, CastPhaseSpec.NONE);
        animation = Objects.requireNonNullElse(animation, SkillAnimationSpec.NONE);
        Objects.requireNonNull(damageImmunity, "damageImmunity");
        Objects.requireNonNull(vfx, "vfx");
        passiveIds = canonicalPassiveIds(passiveIds);
        validateCastModes(id, charge, recast, comboChain, sustain, stages);
    }

    private static List<String> canonicalPassiveIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        java.util.LinkedHashSet<String> cleaned = new java.util.LinkedHashSet<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            String s = raw.get(i);
            if (s != null && !s.isBlank()) {
                cleaned.add(CatalogIds.qualify(s));
            }
        }
        return cleaned.isEmpty() ? List.of() : List.copyOf(cleaned);
    }

    private static void validateCastModes(
            String id,
            ChargeSpec charge,
            RecastSpec recast,
            ComboChainSpec comboChain,
            SustainSpec sustain,
            List<SkillStageSpec> stages
    ) {
        if (comboChain.enabled()) {
            if (recast.enabled()) {
                throw new IllegalArgumentException("Skill '" + id + "' cannot combine combo_chain with recast");
            }
            if (sustain.enabled()) {
                throw new IllegalArgumentException("Skill '" + id + "' cannot combine combo_chain with sustain");
            }
            if (charge.requiresHold()) {
                throw new IllegalArgumentException("Skill '" + id + "' cannot combine combo_chain with charge hold");
            }
            for (ComboChainSpec.Step step : comboChain.steps()) {
                boolean found = false;
                for (int i = 0; i < stages.size(); i++) {
                    if (stages.get(i).id().equals(step.stageId())) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    throw new IllegalArgumentException("Skill '" + id + "' combo_chain references unknown stage '" + step.stageId() + "'");
                }
            }
        }
        if (sustain.enabled()) {
            if (recast.enabled()) {
                throw new IllegalArgumentException("Skill '" + id + "' cannot combine sustain with recast");
            }
            if (charge.requiresHold()) {
                throw new IllegalArgumentException("Skill '" + id + "' cannot combine sustain with charge hold");
            }
        }
    }

    private static void validateStageGraph(List<SkillStageSpec> stages) {
        Map<String, SkillStageSpec> byId = new HashMap<>(stages.size());
        for (SkillStageSpec stage : stages) {
            if (byId.put(stage.id(), stage) != null) {
                throw new IllegalArgumentException("Duplicate stage id: " + stage.id());
            }
        }
        for (int i = 0; i < stages.size(); i++) {
            StageTransitions tr = stages.get(i).transitions();
            checkTargetExists(byId, i, tr.onGroundHover(), "on_ground_hover");
            checkTargetExists(byId, i, tr.blockHitRoutes(), "on_block_hit");
            checkTargetExists(byId, i, tr.entityHitRoutes(), "on_entity_hit");
            checkTargetExists(byId, i, tr.expireRoutes(), "on_expire");
            checkTargetExists(byId, i, tr.onRecast(), "on_recast");
            checkTargetExists(byId, i, tr.onKill(), "on_kill");
        }
        // Detect zero-tick instantaneous cycles across automatic transitions.
        Map<String, Integer> visitState = new HashMap<>(stages.size());
        for (SkillStageSpec stage : stages) {
            detectZeroTickCycle(stage, byId, visitState);
        }
    }

    private static void checkTargetExists(
            Map<String, SkillStageSpec> byId, int stageIndex, StageTransitions.Routes routes, String edgeName
    ) {
        for (int i = 0; i < routes.branches().size(); i++) {
            String edge = routes.path(edgeName, i) + (routes.indexed() || routes.conditional() ? ".to" : "");
            checkTargetExists(byId, stageIndex, routes.branches().get(i).target(), edge);
        }
    }

    private static void checkTargetExists(
            Map<String, SkillStageSpec> byId, int stageIndex, StageTransitions.Target target, String edgeName
    ) {
        if (target.isPresent() && !byId.containsKey(target.nextStageId())) {
            throw new UnknownTransitionStage(stageIndex, edgeName, target.nextStageId());
        }
    }

    /** A graph error carries the source edge so reload and packlint can locate the failing branch. */
    public static final class UnknownTransitionStage extends IllegalArgumentException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private final int stageIndex;
        private final String edge;

        private UnknownTransitionStage(int stageIndex, String edge, String destination) {
            super("Transition " + edge + " references unknown stage '" + destination + "'");
            this.stageIndex = stageIndex;
            this.edge = edge;
        }

        public String jsonPath(boolean singleStageSyntax) {
            return (singleStageSyntax ? "$.stage" : "$.stages[" + stageIndex + "]") + ".transitions." + edge;
        }
    }

    private static void detectZeroTickCycle(
            SkillStageSpec stage, Map<String, SkillStageSpec> byId, Map<String, Integer> visitState
    ) {
        Integer state = visitState.get(stage.id());
        if (Integer.valueOf(2).equals(state)) return;
        if (Integer.valueOf(1).equals(state)) {
            throw new IllegalArgumentException("Zero-tick stage transition cycle detected at stage '" + stage.id() + "'");
        }
        boolean immediateHover = stage.motion() instanceof SkillMotionSpec.GravityBallistic g
                && g.ground().stopAtHover() && g.ground().hoverHeight() == 0.0;
        if (stage.cadence().totalTicks() > 0 && !(stage.motion() instanceof SkillMotionSpec.Stationary) && !immediateHover) {
            visitState.put(stage.id(), 2);
            return;
        }
        visitState.put(stage.id(), 1);
        StageTransitions tr = stage.transitions();
        if (stage.cadence().totalTicks() == 0) {
            for (var branch : tr.expireRoutes().branches()) {
                followZeroTickEdge(branch.target(), byId, visitState);
            }
            followZeroTickEdge(tr.onKill(), byId, visitState);
        }
        if (immediateHover) {
            followZeroTickEdge(tr.onGroundHover(), byId, visitState);
        }
        visitState.put(stage.id(), 2);
    }

    private static void followZeroTickEdge(
            StageTransitions.Target target, Map<String, SkillStageSpec> byId, Map<String, Integer> visitState
    ) {
        if (target.isPresent()) {
            detectZeroTickCycle(byId.get(target.nextStageId()), byId, visitState);
        }
    }

    public SkillStageSpec entryStage() {
        return stages.getFirst();
    }

    public SkillStageSpec findStage(String stageId) {
        if (stageId == null || stageId.isBlank()) return null;
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec s = stages.get(i);
            if (s.id().equals(stageId)) return s;
        }
        return null;
    }

    public int indexOfStage(String stageId) {
        if (stageId == null || stageId.isBlank()) return -1;
        for (int i = 0; i < stages.size(); i++) {
            if (stages.get(i).id().equals(stageId)) return i;
        }
        return -1;
    }

    public CastOriginSpec resolvedCastOrigin() {
        if (castOrigin != null) return castOrigin;
        return CastOriginSpec.eyes(entryStage().motion().launchForwardOffset());
    }

    /**
     * Returns {@code true} only for skills whose mechanics actually track or bind a fixed target
     * (homing projectiles, linked tethers, target-anchored orbits, or explicit {@code LOCKED_TARGET} selectors).
     */
    public boolean usesTargetLock() {
        if (!allowLockOn) return false;
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec st = stages.get(i);
            SkillMotionSpec m = st.motion();
            if (m instanceof SkillMotionSpec.LinkedTether) return true;
            if (m instanceof SkillMotionSpec.Orbit o
                    && o.anchor() == SkillMotionSpec.Orbit.AnchorMode.LOCKED_TARGET) return true;
            if (m instanceof SkillMotionSpec.Straight s && s.homing().active()) return true;
            if (m instanceof SkillMotionSpec.GravityBallistic g && g.homing().active()) return true;
            if (m instanceof SkillMotionSpec.TerrainFollow t && t.homing().active()) return true;
            if (st.detector().selector().priority() == TargetConditionSpec.Priority.LOCKED_TARGET) return true;
        }
        return false;
    }

    public AimPreviewSpec toAimPreviewSpec() {
        return toAimPreviewSpec(entryStage(), entryStage().detector().radius());
    }

    /** The server resolves the next cast stage and its detector expression before sending the preview. */
    public AimPreviewSpec toAimPreviewSpec(SkillStageSpec stage, double detectorRadius) {
        CastOriginSpec origin = resolvedCastOrigin();
        SkillMotionSpec motion = stage.motion();
        DetectorSpec det = stage.detector();
        boolean lockCapable = usesTargetLock();
        return switch (motion) {
            case SkillMotionSpec.Straight s -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.STRAIGHT,
                    s.maxRange(), detectorRadius, s.hitRadius(), 0, s.launchForwardOffset(), 0,
                    lockCapable, s.speedPerTick(), s.pierceEntities(), s.maxBounces(), targetFilter, 0, 0, origin);
            case SkillMotionSpec.GravityBallistic g -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.GRAVITY,
                    g.maxRange(), detectorRadius, g.hitRadius(), 0, g.launchForwardOffset(),
                    g.ground().snapDownRange(), lockCapable, g.speedPerTick(), g.gravityPerTick(), 0.0,
                    g.ground().hoverHeight(), g.ground().stopAtHover(), g.ground().stepUp(), g.ground().maxDrop(),
                    false, g.maxBounces(), targetFilter, 0, 0, origin);
            case SkillMotionSpec.ArcBezier a -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.ARC,
                    a.maxRange(), detectorRadius, a.hitRadius(), 0, a.launchForwardOffset(),
                    a.ground().snapDownRange(), lockCapable, a.speedPerTick(), 0.0, a.arcHeight(),
                    a.ground().hoverHeight(), a.ground().stopAtHover(), a.ground().stepUp(), a.ground().maxDrop(),
                    false, 0, targetFilter, 0, 0, origin);
            case SkillMotionSpec.TerrainFollow t -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.TERRAIN_FOLLOW,
                    t.maxRange(), detectorRadius, t.hitRadius(), 0, t.launchForwardOffset(),
                    t.ground().snapDownRange(), lockCapable, t.speedPerTick(), 0.0, 0.0,
                    t.ground().hoverHeight(), false, t.ground().stepUp(), t.ground().maxDrop(),
                    false, 0, targetFilter, 0, 0, origin);
            case SkillMotionSpec.Stationary st -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.CIRCLE,
                    st.castRange(), detectorRadius, 0, 0, 0, st.ground().snapDownRange(),
                    lockCapable, 0.0, 0.0, 0.0, st.ground().hoverHeight(), false, st.ground().stepUp(), st.ground().maxDrop(),
                    false, 0, targetFilter, 0, 0, origin);
            case SkillMotionSpec.CasterAttached ca -> det.shape() == DetectorSpec.Shape.CONE_SWEEP
                    ? new AimPreviewSpec(id, AimPreviewSpec.PreviewTrajectory.CONE, ca.range(), 0, 0,
                    det.halfAngleDeg(), 0, 0, lockCapable, 0, false, 0, targetFilter, 0, 0, origin)
                    : new AimPreviewSpec(id, AimPreviewSpec.PreviewTrajectory.BEAM_RAY, ca.range(), 0, ca.hitRadius(),
                    0, ca.launchForwardOffset(), 0, lockCapable, 0, false, 0, targetFilter, 0, 0, origin);
            case SkillMotionSpec.WallFrame wf -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.WALL,
                    wf.castDistance(), wf.halfThickness(), 0, 0, 0, wf.ground().snapDownRange(),
                    lockCapable, 0, false, 0, targetFilter, wf.wallWidth(), wf.wallHeight(), origin);
            case SkillMotionSpec.LinkedTether lt -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.TETHER,
                    lt.castRange(), lt.breakRange(), lt.hitRadius(), 0, origin.forwardOffset(), 0,
                    lockCapable, 0, false, 0, targetFilter, 0, 0, origin);
            case SkillMotionSpec.Orbit o -> new AimPreviewSpec(
                    id, AimPreviewSpec.PreviewTrajectory.CIRCLE,
                    0.0, Math.max(detectorRadius, Math.max(o.startRadius(), o.endRadius())), o.hitRadius(),
                    0, 0, 0, lockCapable, 0, false, 0, targetFilter, 0, 0, origin);
        };
    }

    public double maxFlightSeconds() {
        double total = 0.0;
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec st = stages.get(i);
            total += st.motion().flightDurationSeconds(st.cadence().totalTicks());
        }
        return total;
    }

    public double summaryDamageMin() {
        double min = Double.POSITIVE_INFINITY;
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec st = stages.get(i);
            double d = st.effects().minDamage();
            if (d > 0.0 && st.detector().chain().active()) {
                d *= st.detector().chain().damageMultiplier();
            }
            if (d > 0.0) min = Math.min(min, d);
            if (st.effects().endPopDamage() > 0.0) min = Math.min(min, st.effects().endPopDamage());
        }
        return Double.isFinite(min) ? min : 0.0;
    }

    public double summaryDamageMax() {
        double max = 0.0;
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec st = stages.get(i);
            StageEffectSpec fx = st.effects();
            double base = fx.maxDamage() + fx.directHitBonus();
            if (st.motion() instanceof SkillMotionSpec.CasterAttached
                    && st.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE
                    && st.cadence().mode() == CadenceSpec.Mode.PERIODIC) {
                base *= Math.max(1, (st.cadence().durationTicks() + st.cadence().intervalTicks() - 1) / st.cadence().intervalTicks());
            }
            max = Math.max(max, base);
            max = Math.max(max, fx.endPopDamage());
            max = Math.max(max, fx.recastDamage());
            max = Math.max(max, fx.breakDamage());
        }
        return max;
    }

    public double summaryRange() {
        return entryStage().motion().summaryRange();
    }

    public int evalCooldownTicks(ExprContext ctx) {
        if (cooldownExpr.isConstant()) {
            return cooldownTicks;
        }
        return (int) Math.clamp(Math.round(cooldownExpr.eval(ctx)), 0L, 20L * 300L);
    }

    public double evalEnergyCost(ExprContext ctx) {
        if (energyCostExpr.isConstant()) {
            return energyCost;
        }
        return Math.max(0.0, energyCostExpr.eval(ctx));
    }
}
