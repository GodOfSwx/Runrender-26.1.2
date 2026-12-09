package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.Objects;

/**
 * Combat damage, healing, physics forces, defensive blocking, auxiliary VFX, and audio cues applied by a stage.
 */
public record StageEffectSpec(
        double minDamage,
        double maxDamage,
        double directHitBonus,
        double knockbackStrength,
        double knockbackLift,
        double pullStrength,
        double liftStrength,
        double endPopDamage,
        double endPopKnockback,
        double recastDamage,
        double recastForceStrength,
        double breakDamage,
        boolean explodeOnExpire,
        boolean blockProjectiles,
        boolean repelEnemies,
        boolean breakBlocks,
        boolean meleeDamageSource,
        String pulseVfxAsset,
        String recastVfxAsset,
        String secondaryVfxAsset,
        String lengthParam,
        SoundCueSpec sounds,
        boolean bypassVanillaIframes,
        int hitIcdTicks,
        ExprValue minDamageExpr,
        ExprValue maxDamageExpr,
        ExprValue directHitBonusExpr,
        ExprValue endPopDamageExpr,
        ExprValue recastDamageExpr,
        ExprValue healExpr
) {
    public static final StageEffectSpec NONE = new StageEffectSpec(
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0,
            false, false, false, false, false,
            "", "", "", "", SoundCueSpec.DEFAULT,
            false, 0
    );

    public StageEffectSpec(
            double minDamage,
            double maxDamage,
            double directHitBonus,
            double knockbackStrength,
            double knockbackLift,
            double pullStrength,
            double liftStrength,
            double endPopDamage,
            double endPopKnockback,
            double recastDamage,
            double recastForceStrength,
            double breakDamage,
            boolean explodeOnExpire,
            boolean blockProjectiles,
            boolean repelEnemies,
            boolean breakBlocks,
            boolean meleeDamageSource,
            String pulseVfxAsset,
            String recastVfxAsset,
            String secondaryVfxAsset,
            String lengthParam,
            SoundCueSpec sounds
    ) {
        this(minDamage, maxDamage, directHitBonus, knockbackStrength, knockbackLift, pullStrength, liftStrength,
                endPopDamage, endPopKnockback, recastDamage, recastForceStrength, breakDamage,
                explodeOnExpire, blockProjectiles, repelEnemies, breakBlocks, meleeDamageSource,
                pulseVfxAsset, recastVfxAsset, secondaryVfxAsset, lengthParam, sounds, false, 0);
    }

    public StageEffectSpec(
            double minDamage,
            double maxDamage,
            double directHitBonus,
            double knockbackStrength,
            double knockbackLift,
            double pullStrength,
            double liftStrength,
            double endPopDamage,
            double endPopKnockback,
            double recastDamage,
            double recastForceStrength,
            double breakDamage,
            boolean explodeOnExpire,
            boolean blockProjectiles,
            boolean repelEnemies,
            boolean breakBlocks,
            boolean meleeDamageSource,
            String pulseVfxAsset,
            String recastVfxAsset,
            String secondaryVfxAsset,
            String lengthParam,
            SoundCueSpec sounds,
            boolean bypassVanillaIframes,
            int hitIcdTicks
    ) {
        this(minDamage, maxDamage, directHitBonus, knockbackStrength, knockbackLift, pullStrength, liftStrength,
                endPopDamage, endPopKnockback, recastDamage, recastForceStrength, breakDamage,
                explodeOnExpire, blockProjectiles, repelEnemies, breakBlocks, meleeDamageSource,
                pulseVfxAsset, recastVfxAsset, secondaryVfxAsset, lengthParam, sounds,
                bypassVanillaIframes, hitIcdTicks,
                ExprValue.constant(minDamage), ExprValue.constant(maxDamage),
                ExprValue.constant(directHitBonus), ExprValue.constant(endPopDamage),
                ExprValue.constant(recastDamage), ExprValue.ZERO);
    }

    public StageEffectSpec {
        minDamageExpr = minDamageExpr != null ? minDamageExpr : ExprValue.constant(minDamage);
        maxDamageExpr = maxDamageExpr != null ? maxDamageExpr : ExprValue.constant(maxDamage);
        directHitBonusExpr = directHitBonusExpr != null ? directHitBonusExpr : ExprValue.constant(directHitBonus);
        endPopDamageExpr = endPopDamageExpr != null ? endPopDamageExpr : ExprValue.constant(endPopDamage);
        recastDamageExpr = recastDamageExpr != null ? recastDamageExpr : ExprValue.constant(recastDamage);
        healExpr = healExpr != null ? healExpr : ExprValue.ZERO;

        minDamage = minDamageExpr.isConstant() ? minDamageExpr.constantValue() : 0.0;
        maxDamage = maxDamageExpr.isConstant() ? maxDamageExpr.constantValue() : minDamage;
        directHitBonus = directHitBonusExpr.isConstant() ? directHitBonusExpr.constantValue() : 0.0;
        endPopDamage = endPopDamageExpr.isConstant() ? endPopDamageExpr.constantValue() : 0.0;
        recastDamage = recastDamageExpr.isConstant() ? recastDamageExpr.constantValue() : 0.0;

        requireNonNegative(minDamage, "effects.min_damage");
        if (minDamageExpr.isConstant() && maxDamageExpr.isConstant()) {
            if (!Double.isFinite(maxDamage) || maxDamage < minDamage) {
                throw new IllegalArgumentException("effects.max_damage must be >= min_damage");
            }
        } else {
            requireNonNegative(maxDamage, "effects.max_damage");
        }
        requireNonNegative(directHitBonus, "effects.direct_hit_bonus");
        requireBounded(knockbackStrength, 0.0, 8.0, "effects.knockback_strength");
        requireBounded(knockbackLift, -2.0, 4.0, "effects.knockback_lift");
        requireBounded(pullStrength, -4.0, 4.0, "effects.pull_strength");
        requireBounded(liftStrength, -2.0, 4.0, "effects.lift_strength");
        requireNonNegative(endPopDamage, "effects.end_pop_damage");
        requireBounded(endPopKnockback, 0.0, 8.0, "effects.end_pop_knockback");
        requireNonNegative(recastDamage, "effects.recast_damage");
        requireBounded(recastForceStrength, 0.0, 8.0, "effects.recast_force_strength");
        requireNonNegative(breakDamage, "effects.break_damage");
        if (healExpr.isConstant()) {
            requireNonNegative(healExpr.constantValue(), "effects.heal");
        }
        pulseVfxAsset = DamageImmunity.optionalAssetId(pulseVfxAsset, "effects.pulse_vfx_asset");
        recastVfxAsset = DamageImmunity.optionalAssetId(recastVfxAsset, "effects.recast_vfx_asset");
        secondaryVfxAsset = DamageImmunity.optionalAssetId(secondaryVfxAsset, "effects.secondary_vfx_asset");
        lengthParam = lengthParam == null ? "" : lengthParam.trim();
        sounds = Objects.requireNonNullElse(sounds, SoundCueSpec.DEFAULT);
        if (hitIcdTicks < 0 || hitIcdTicks > 6000) {
            throw new IllegalArgumentException("Invalid effects.hit_icd_ticks: " + hitIcdTicks);
        }
    }

    public double scaledDamage(double chargeRatio) {
        double t = Math.clamp(chargeRatio, 0.0, 1.0);
        return minDamage + (maxDamage - minDamage) * t;
    }

    public double evalDamage(ExprContext ctx, double chargeRatio) {
        double lo = Math.max(0.0, minDamageExpr.eval(ctx));
        if (minDamageExpr.equals(maxDamageExpr)) {
            return lo;
        }
        double hi = Math.max(0.0, maxDamageExpr.eval(ctx));
        double t = Math.clamp(chargeRatio, 0.0, 1.0);
        return Math.max(0.0, lo + (hi - lo) * t);
    }

    public double evalDirectHitBonus(ExprContext ctx) {
        return Math.max(0.0, directHitBonusExpr.eval(ctx));
    }

    public double evalEndPopDamage(ExprContext ctx) {
        return Math.max(0.0, endPopDamageExpr.eval(ctx));
    }

    public double evalRecastDamage(ExprContext ctx) {
        return Math.max(0.0, recastDamageExpr.eval(ctx));
    }

    public double evalHeal(ExprContext ctx) {
        return Math.max(0.0, healExpr.eval(ctx));
    }

    public boolean hasAnyHeal() {
        return !healExpr.isConstant() || healExpr.constantValue() > 0.0;
    }

    private static void requireNonNegative(double v, String field) {
        if (!Double.isFinite(v) || v < 0.0) {
            throw new IllegalArgumentException("Invalid " + field + ": " + v);
        }
    }

    private static void requireBounded(double v, double min, double max, String field) {
        if (!Double.isFinite(v) || v < min || v > max) {
            throw new IllegalArgumentException("Invalid " + field + ": " + v);
        }
    }
}
