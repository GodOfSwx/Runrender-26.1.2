package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprValue;

import java.util.Locale;
import java.util.Objects;

/**
 * Shared declarative combat/resource/stage action executed by {@code PassiveSpec},
 * {@code SkillStageSpec.extra_effects}, or {@code StatusReactionSpec.extra_effects}.
 */
public record EffectSpec(
        Kind kind,
        TargetRole target,
        ConditionSpec when,
        ExprValue amount,
        boolean bypassVanillaIframes,
        StatusSpec.Entry status,
        CleanseRule cleanse,
        String cooldownSkillId,
        DisplacementSpec displacement,
        String spawnSkillId,
        String spawnStageId
) {
    public enum Kind {
        DAMAGE,
        HEAL,
        APPLY_STATUS,
        CLEANSE_STATUS,
        MODIFY_ENERGY,
        MODIFY_COOLDOWN,
        DISPLACE,
        SPAWN_STAGE
    }

    public enum TargetRole {
        SELF,
        TARGET
    }

    public record CleanseRule(
            String statusId,
            String tag,
            StatusSpec.EffectKind statusKind,
            int maxRemove
    ) {
        public static final CleanseRule NONE = new CleanseRule("", "", null, 1);

        public CleanseRule {
            statusId = statusId == null ? "" : statusId.trim();
            tag = tag == null ? "" : tag.trim().toLowerCase(Locale.ROOT);
            if (maxRemove < 0 || maxRemove > 64) {
                throw new IllegalArgumentException("Invalid cleanse max_remove: " + maxRemove);
            }
        }

        public boolean isConfigured() {
            return !statusId.isEmpty() || !tag.isEmpty() || statusKind != null;
        }
    }

    public EffectSpec {
        Objects.requireNonNull(kind, "effect.kind");
        target = Objects.requireNonNullElse(target, defaultTargetFor(kind));
        when = Objects.requireNonNullElse(when, ConditionSpec.TRUE);
        amount = Objects.requireNonNullElse(amount, ExprValue.ZERO);
        cleanse = Objects.requireNonNullElse(cleanse, CleanseRule.NONE);
        cooldownSkillId = cooldownSkillId == null ? "" : cooldownSkillId.trim();
        spawnSkillId = spawnSkillId == null ? "" : spawnSkillId.trim();
        spawnStageId = spawnStageId == null ? "" : spawnStageId.trim();

        switch (kind) {
            case DAMAGE, HEAL -> {
                if (amount.isConstant() && amount.constantValue() < 0.0) {
                    throw new IllegalArgumentException("effect." + kind + " amount must be >= 0");
                }
            }
            case APPLY_STATUS -> Objects.requireNonNull(status, "APPLY_STATUS requires 'status'");
            case CLEANSE_STATUS -> {
                if (!cleanse.isConfigured()) {
                    throw new IllegalArgumentException("CLEANSE_STATUS requires status_id, tag, or status_kind");
                }
            }
            case DISPLACE -> Objects.requireNonNull(displacement, "DISPLACE requires 'displacement'");
            case SPAWN_STAGE -> {
                if (spawnSkillId.isEmpty()) {
                    throw new IllegalArgumentException("SPAWN_STAGE requires 'skill_id'");
                }
            }
            case MODIFY_ENERGY, MODIFY_COOLDOWN -> {}
        }
    }

    public static TargetRole defaultTargetFor(Kind kind) {
        return switch (kind) {
            case DAMAGE, APPLY_STATUS, DISPLACE -> TargetRole.TARGET;
            case HEAL, CLEANSE_STATUS, MODIFY_ENERGY, MODIFY_COOLDOWN, SPAWN_STAGE -> TargetRole.SELF;
        };
    }

    public boolean referencesTarget() {
        return target == TargetRole.TARGET
                || when.referencesTarget()
                || amount.usesTarget()
                || (status != null && status.potencyExpr().usesTarget());
    }

    public boolean referencesOverkillAmount() {
        return when.referencesOverkillAmount()
                || amount.usesOverkillAmount()
                || (status != null && status.potencyExpr().usesOverkillAmount());
    }
}
