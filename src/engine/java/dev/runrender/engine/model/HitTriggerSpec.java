package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.Objects;

/**
 * Data-driven combat reaction triggered by factual {@link HitOutcome} conditions and gated per actor + trigger ID
 * via {@link dev.runrender.engine.rules.CombatTriggerGate}.
 */
public record HitTriggerSpec(
        String id,
        Action action,
        HitOutcome.Condition condition,
        int icdTicks,
        double value,
        double scaleByDamage,
        String targetSkillId,
        StatusSpec.Entry selfStatus,
        ExprValue valueExpr
) {
    public enum Action {
        HEAL_SELF,
        RESTORE_ENERGY,
        REDUCE_COOLDOWN,
        APPLY_SELF_STATUS
    }

    public HitTriggerSpec(
            String id,
            Action action,
            HitOutcome.Condition condition,
            int icdTicks,
            double value,
            double scaleByDamage,
            String targetSkillId,
            StatusSpec.Entry selfStatus
    ) {
        this(id, action, condition, icdTicks, value, scaleByDamage, targetSkillId, selfStatus,
                ExprValue.constant(value));
    }

    public HitTriggerSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("hit_triggers.id is required");
        }
        id = id.trim();
        Objects.requireNonNull(action, "hit_triggers.action");
        condition = condition == null ? HitOutcome.Condition.ON_DAMAGE : condition;
        if (icdTicks < 0 || icdTicks > 20 * 300) {
            throw new IllegalArgumentException("Invalid hit_triggers.icd_ticks: " + icdTicks);
        }
        valueExpr = valueExpr != null ? valueExpr : ExprValue.constant(value);
        value = valueExpr.isConstant() ? valueExpr.constantValue() : 0.0;
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException("Invalid hit_triggers.value: " + value);
        }
        if (!Double.isFinite(scaleByDamage) || scaleByDamage < 0.0 || scaleByDamage > 10.0) {
            throw new IllegalArgumentException("Invalid hit_triggers.scale_by_damage: " + scaleByDamage);
        }
        targetSkillId = targetSkillId == null ? "" : targetSkillId.trim();
        if (action == Action.APPLY_SELF_STATUS && selfStatus == null) {
            throw new IllegalArgumentException("hit_triggers APPLY_SELF_STATUS requires 'status'");
        }
    }

    public double resolvedAmount(HitOutcome outcome) {
        double dmg = outcome != null ? Math.max(0.0, outcome.actualDamageDealt()) : 0.0;
        return value + dmg * scaleByDamage;
    }

    public double resolvedAmount(ExprContext ctx, HitOutcome outcome) {
        double base = valueExpr.isConstant() ? value : Math.max(0.0, valueExpr.eval(ctx));
        double dmg = outcome != null ? Math.max(0.0, outcome.actualDamageDealt()) : 0.0;
        return Math.max(0.0, base + dmg * scaleByDamage);
    }
}
