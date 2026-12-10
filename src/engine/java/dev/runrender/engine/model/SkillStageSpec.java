package dev.runrender.engine.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * One self-contained execution stage composed from independent motion, detector,
 * cadence, effects, spawn pattern, tags, stage interactions, and stage-transition specs.
 */
public record SkillStageSpec(
        String id,
        int maxActivePerServer,
        int maxActivePerCaster,
        String onEnterVfxSignal,
        SkillMotionSpec motion,
        DetectorSpec detector,
        CadenceSpec cadence,
        StageEffectSpec effects,
        StageTransitions transitions,
        SpawnPatternSpec spawnPattern,
        Set<String> stageTags,
        boolean includeDefaultTags,
        List<StageInteractionSpec> interactions,
        List<EffectSpec> extraEffects,
        CloneSelfSpec cloneSelf
) {
    public static final String TAG_PROJECTILE = "projectile";

    public SkillStageSpec(String id, int maxActivePerServer, int maxActivePerCaster, String onEnterVfxSignal,
                         SkillMotionSpec motion, DetectorSpec detector, CadenceSpec cadence, StageEffectSpec effects,
                         StageTransitions transitions, SpawnPatternSpec spawnPattern, Set<String> stageTags,
                         boolean includeDefaultTags, List<StageInteractionSpec> interactions, List<EffectSpec> extraEffects) {
        this(id, maxActivePerServer, maxActivePerCaster, onEnterVfxSignal, motion, detector, cadence, effects,
                transitions, spawnPattern, stageTags, includeDefaultTags, interactions, extraEffects, CloneSelfSpec.NONE);
    }

    public SkillStageSpec(
            String id,
            int maxActivePerServer,
            int maxActivePerCaster,
            String onEnterVfxSignal,
            SkillMotionSpec motion,
            DetectorSpec detector,
            CadenceSpec cadence,
            StageEffectSpec effects,
            StageTransitions transitions,
            SpawnPatternSpec spawnPattern,
            Set<String> stageTags,
            boolean includeDefaultTags,
            List<StageInteractionSpec> interactions
    ) {
        this(id, maxActivePerServer, maxActivePerCaster, onEnterVfxSignal,
                motion, detector, cadence, effects, transitions,
                spawnPattern, stageTags, includeDefaultTags, interactions, List.of());
    }

    public SkillStageSpec(
            String id,
            int maxActivePerServer,
            int maxActivePerCaster,
            String onEnterVfxSignal,
            SkillMotionSpec motion,
            DetectorSpec detector,
            CadenceSpec cadence,
            StageEffectSpec effects,
            StageTransitions transitions
    ) {
        this(id, maxActivePerServer, maxActivePerCaster, onEnterVfxSignal,
                motion, detector, cadence, effects, transitions,
                SpawnPatternSpec.SINGLE, Set.of(), true, List.of(), List.of());
    }

    public SkillStageSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("stage.id is required");
        }
        id = id.trim();
        if (maxActivePerServer < 1 || maxActivePerServer > 512) {
            throw new IllegalArgumentException("Invalid stage.max_active_per_server: " + maxActivePerServer);
        }
        if (maxActivePerCaster < 0 || maxActivePerCaster > 64) {
            throw new IllegalArgumentException("Invalid stage.max_active_per_caster: " + maxActivePerCaster);
        }
        onEnterVfxSignal = onEnterVfxSignal == null ? "" : onEnterVfxSignal.trim();
        Objects.requireNonNull(motion, "stage.motion");
        detector = Objects.requireNonNullElse(detector, DetectorSpec.NONE);
        cadence = Objects.requireNonNullElse(cadence, CadenceSpec.CONTACT);
        effects = Objects.requireNonNullElse(effects, StageEffectSpec.NONE);
        transitions = Objects.requireNonNullElse(transitions, StageTransitions.NONE);
        spawnPattern = Objects.requireNonNullElse(spawnPattern, SpawnPatternSpec.SINGLE);
        if (stageTags == null || stageTags.isEmpty()) {
            stageTags = Set.of();
        } else {
            Set<String> cleaned = new LinkedHashSet<>(stageTags.size());
            for (String tag : stageTags) {
                if (tag == null || tag.isBlank()) {
                    throw new IllegalArgumentException("stage.stage_tags must not contain blank tags");
                }
                cleaned.add(tag.trim().toLowerCase(Locale.ROOT));
            }
            stageTags = Collections.unmodifiableSet(cleaned);
        }
        interactions = interactions == null ? List.of() : List.copyOf(interactions);
        extraEffects = extraEffects == null ? List.of() : List.copyOf(extraEffects);
        cloneSelf = Objects.requireNonNullElse(cloneSelf, CloneSelfSpec.NONE);
        if (cloneSelf.maxClones() > 0 && !CloneSelfSpec.supports(motion)) {
            throw new IllegalArgumentException("clone_self requires STRAIGHT, GRAVITY, ARC or TERRAIN_FOLLOW motion");
        }
        validateCompatibility(motion, detector, cadence);
    }

    public Set<String> effectiveTags() {
        boolean implicitProjectile = includeDefaultTags && isDefaultProjectileMotion(motion);
        if (!implicitProjectile) {
            return stageTags;
        }
        if (stageTags.isEmpty()) {
            return Set.of(TAG_PROJECTILE);
        }
        if (stageTags.contains(TAG_PROJECTILE)) {
            return stageTags;
        }
        Set<String> merged = new LinkedHashSet<>(stageTags.size() + 1);
        merged.addAll(stageTags);
        merged.add(TAG_PROJECTILE);
        return Collections.unmodifiableSet(merged);
    }

    /** Allocation-free predicate, including the implicit projectile-blocking rule. */
    public boolean hasEffectiveInteractions() {
        return effects.blockProjectiles() || !interactions.isEmpty();
    }

    public List<StageInteractionSpec> effectiveInteractions() {
        if (!effects.blockProjectiles()) {
            return interactions;
        }
        if (interactions.isEmpty()) {
            return List.of(StageInteractionSpec.DEFAULT_BLOCK_PROJECTILES);
        }
        List<StageInteractionSpec> combined = new ArrayList<>(interactions.size() + 1);
        combined.add(StageInteractionSpec.DEFAULT_BLOCK_PROJECTILES);
        combined.addAll(interactions);
        return Collections.unmodifiableList(combined);
    }

    public static boolean isDefaultProjectileMotion(SkillMotionSpec motion) {
        return motion instanceof SkillMotionSpec.Straight
                || motion instanceof SkillMotionSpec.GravityBallistic
                || motion instanceof SkillMotionSpec.ArcBezier;
    }

    private static void validateCompatibility(SkillMotionSpec motion, DetectorSpec detector, CadenceSpec cadence) {
        if (motion instanceof SkillMotionSpec.Stationary s && s.ground().stopAtHover()) {
            throw new IllegalArgumentException("STATIONARY motion cannot enable ground.stop_at_hover");
        }
        if (motion instanceof SkillMotionSpec.CasterAttached && cadence.mode() == CadenceSpec.Mode.THREE_BEAT) {
            throw new IllegalArgumentException("CASTER_ATTACHED motion does not support THREE_BEAT cadence");
        }
        if (motion instanceof SkillMotionSpec.ArcBezier a && a.arcHeight() > 0.0 && a.ground().stopAtHover()
                && a.ground().hoverHeight() < 0.0) {
            throw new IllegalArgumentException("ARC hover_height must be non-negative");
        }
        if (motion instanceof SkillMotionSpec.WallFrame && detector.shape() != DetectorSpec.Shape.ORIENTED_WALL
                && detector.shape() != DetectorSpec.Shape.NONE) {
            throw new IllegalArgumentException("WALL_FRAME motion requires ORIENTED_WALL or NONE detector");
        }
        if (motion instanceof SkillMotionSpec.LinkedTether && detector.shape() != DetectorSpec.Shape.LINKED_TARGET) {
            throw new IllegalArgumentException("LINKED_TETHER motion requires LINKED_TARGET detector");
        }
    }
}
