package dev.runrender.engine.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Declarative stage-to-stage interaction rule triggered when an active stage's geometry
 * intersects another active stage whose tags and relation match.
 */
public record StageInteractionSpec(
        String id,
        Relation relation,
        Set<String> targetTags,
        Action action,
        int priority,
        TargetSide targetSide,
        int retriggerTicks,
        int maxReflections,
        boolean transferOwnership,
        double redirectConeOffsetDeg,
        double damageMultiplier,
        double speedMultiplier,
        double radiusMultiplier,
        String nextStage,
        String vfxAsset
) {
    public enum Relation {
        HOSTILE,
        ALLY,
        SELF,
        ANY;

        public boolean matches(boolean sameCaster, boolean isAlly) {
            return switch (this) {
                case HOSTILE -> !sameCaster && !isAlly;
                case ALLY -> sameCaster || isAlly;
                case SELF -> sameCaster;
                case ANY -> true;
            };
        }
    }

    public enum Action {
        CANCEL(400),
        REFLECT(300),
        REDIRECT(300),
        AMPLIFY(200),
        TRIGGER_TRANSITION(100);

        private final int defaultPriority;

        Action(int defaultPriority) {
            this.defaultPriority = defaultPriority;
        }

        public int defaultPriority() {
            return defaultPriority;
        }
    }

    public enum TargetSide {
        SELF_STAGE,
        OTHER_STAGE
    }

    public static final int DEFAULT_MAX_REFLECTIONS = 6;

    public static final StageInteractionSpec DEFAULT_BLOCK_PROJECTILES = new StageInteractionSpec(
            "implicit:block_projectiles",
            Relation.HOSTILE,
            Set.of("projectile"),
            Action.CANCEL,
            Action.CANCEL.defaultPriority(),
            TargetSide.OTHER_STAGE,
            0,
            DEFAULT_MAX_REFLECTIONS,
            false,
            0.0,
            1.0,
            1.0,
            1.0,
            "",
            ""
    );

    public StageInteractionSpec {
        id = id == null ? "" : id.trim();
        relation = Objects.requireNonNullElse(relation, Relation.HOSTILE);
        Objects.requireNonNull(action, "interaction.action");
        if (targetTags == null || targetTags.isEmpty()) {
            throw new IllegalArgumentException("interaction.target_tags must not be empty");
        }
        Set<String> cleanedTags = new LinkedHashSet<>(targetTags.size());
        for (String t : targetTags) {
            if (t == null || t.isBlank()) {
                throw new IllegalArgumentException("interaction.target_tags must not contain blank tags");
            }
            cleanedTags.add(t.trim().toLowerCase(Locale.ROOT));
        }
        targetTags = Collections.unmodifiableSet(cleanedTags);
        targetSide = targetSide != null
                ? targetSide
                : (action == Action.TRIGGER_TRANSITION ? TargetSide.SELF_STAGE : TargetSide.OTHER_STAGE);
        if (retriggerTicks < 0 || retriggerTicks > 1200) {
            throw new IllegalArgumentException("Invalid interaction.retrigger_ticks: " + retriggerTicks);
        }
        if (maxReflections < 1 || maxReflections > 32) {
            throw new IllegalArgumentException("Invalid interaction.max_reflections: " + maxReflections);
        }
        if (!Double.isFinite(redirectConeOffsetDeg) || redirectConeOffsetDeg < -180.0 || redirectConeOffsetDeg > 180.0) {
            throw new IllegalArgumentException("Invalid interaction.redirect_cone_offset_deg: " + redirectConeOffsetDeg);
        }
        damageMultiplier = requireMultiplier(damageMultiplier, "interaction.damage_multiplier");
        speedMultiplier = requireMultiplier(speedMultiplier, "interaction.speed_multiplier");
        radiusMultiplier = requireMultiplier(radiusMultiplier, "interaction.radius_multiplier");
        nextStage = nextStage == null ? "" : nextStage.trim();
        vfxAsset = DamageImmunity.optionalAssetId(vfxAsset, "interaction.vfx_asset");
    }

    private static double requireMultiplier(double v, String name) {
        if (!Double.isFinite(v) || v < 0.1 || v > 10.0) {
            throw new IllegalArgumentException("Invalid " + name + ": " + v);
        }
        return v;
    }

    public boolean matchesTags(Set<String> otherEffectiveTags) {
        if (otherEffectiveTags == null || otherEffectiveTags.isEmpty()) return false;
        return otherEffectiveTags.containsAll(targetTags);
    }
}
