package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.List;

/**
 * Pure declarative multi-step combo chain specification where each press advances through
 * ordered stages within {@code windowTicks} before full cooldown/charge consumption triggers.
 */
public record ComboChainSpec(List<Step> steps) {
    public static final ComboChainSpec NONE = new ComboChainSpec(List.of());

    public record Step(
            String stageId,
            int windowTicks,
            int stepCooldownTicks,
            double energyCost,
            ExprValue energyCostExpr
    ) {
        public Step(
                String stageId,
                int windowTicks,
                int stepCooldownTicks,
                double energyCost
        ) {
            this(stageId, windowTicks, stepCooldownTicks, energyCost, ExprValue.constant(energyCost));
        }

        public Step {
            if (stageId == null || stageId.isBlank()) {
                throw new IllegalArgumentException("combo_chain.step.stage is required");
            }
            stageId = stageId.trim();
            if (windowTicks < 0 || windowTicks > 600) {
                throw new IllegalArgumentException("Invalid combo_chain.step.window_ticks: " + windowTicks);
            }
            if (stepCooldownTicks < 0 || stepCooldownTicks > 200) {
                throw new IllegalArgumentException("Invalid combo_chain.step.step_cooldown_ticks: " + stepCooldownTicks);
            }
            energyCostExpr = energyCostExpr != null ? energyCostExpr : ExprValue.constant(energyCost);
            energyCost = energyCostExpr.isConstant() ? energyCostExpr.constantValue() : 0.0;
            if (!Double.isFinite(energyCost) || energyCost < 0.0) {
                throw new IllegalArgumentException("Invalid combo_chain.step.energy_cost: " + energyCost);
            }
        }

        public double evalEnergyCost(ExprContext ctx) {
            return energyCostExpr.isConstant() ? energyCost : Math.max(0.0, energyCostExpr.eval(ctx));
        }
    }

    public ComboChainSpec {
        steps = steps == null ? List.of() : List.copyOf(steps);
        if (steps.size() > 16) {
            throw new IllegalArgumentException("combo_chain supports at most 16 steps");
        }
    }

    public boolean enabled() {
        return !steps.isEmpty();
    }

    public Step step(int index) {
        return steps.get(index);
    }

    public int stepCount() {
        return steps.size();
    }
}
