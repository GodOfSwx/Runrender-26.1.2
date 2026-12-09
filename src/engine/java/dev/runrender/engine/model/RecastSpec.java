package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

/**
 * Optional second-press recast rule allowing an active skill instance (such as Zone, Barrier, Tether,
 * or Electric Orb) to be manually triggered or detonated while armed.
 */
public record RecastSpec(
        boolean enabled,
        int windowTicks,
        int minDelayTicks,
        double energyCost,
        boolean endOnRecast,
        String recastVfxAsset,
        ExprValue energyCostExpr
) {
    public static final RecastSpec NONE = new RecastSpec(false, 0, 0, 0.0, true, "");

    public RecastSpec(
            boolean enabled,
            int windowTicks,
            int minDelayTicks,
            double energyCost,
            boolean endOnRecast,
            String recastVfxAsset
    ) {
        this(enabled, windowTicks, minDelayTicks, energyCost, endOnRecast, recastVfxAsset,
                ExprValue.constant(energyCost));
    }

    public RecastSpec {
        if (windowTicks < 0 || windowTicks > 6000) {
            throw new IllegalArgumentException("Invalid recast.window_ticks: " + windowTicks);
        }
        if (minDelayTicks < 0 || minDelayTicks > 200) {
            throw new IllegalArgumentException("Invalid recast.min_delay_ticks: " + minDelayTicks);
        }
        energyCostExpr = energyCostExpr != null ? energyCostExpr : ExprValue.constant(energyCost);
        energyCost = energyCostExpr.isConstant() ? energyCostExpr.constantValue() : 0.0;
        if (!Double.isFinite(energyCost) || energyCost < 0.0) {
            throw new IllegalArgumentException("Invalid recast.energy_cost: " + energyCost);
        }
        recastVfxAsset = DamageImmunity.optionalAssetId(recastVfxAsset, "recast.recast_vfx_asset");
    }

    public double evalEnergyCost(ExprContext ctx) {
        return energyCostExpr.isConstant() ? energyCost : Math.max(0.0, energyCostExpr.eval(ctx));
    }

    public int resolveWindowTicks(int defaultActiveTicks) {
        return windowTicks > 0 ? windowTicks : Math.max(minDelayTicks + 1, defaultActiveTicks);
    }
}
