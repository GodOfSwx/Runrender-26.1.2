package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Geometric target detection and optional chain-jump specification reusable across any stage.
 */
public record DetectorSpec(
        Shape shape,
        double radius,
        double halfAngleDeg,
        double verticalTolerance,
        int maxTargets,
        boolean radialFalloff,
        TargetConditionSpec selector,
        ChainSpec chain,
        ExprValue radiusExpr
) {
    public enum Shape {
        NONE,
        POINT_SPHERE,
        CYLINDER,
        CONE_SWEEP,
        RAY_CAPSULE,
        ORIENTED_WALL,
        LINKED_TARGET
    }

    public record ChainSpec(
            double range,
            double damageMultiplier,
            int maxHops,
            String arcVfxAsset,
            String chainArcVfxAsset,
            Set<String> chainStageTags,
            StageInteractionSpec.Relation chainStageRelation
    ) {
        public static final ChainSpec NONE = new ChainSpec(
                0.0, 0.0, 0, "", "", Set.of(), StageInteractionSpec.Relation.ALLY);

        public ChainSpec(
                double range,
                double damageMultiplier,
                int maxHops,
                String arcVfxAsset,
                String chainArcVfxAsset
        ) {
            this(range, damageMultiplier, maxHops, arcVfxAsset, chainArcVfxAsset,
                    Set.of(), StageInteractionSpec.Relation.ALLY);
        }

        public ChainSpec {
            if (!Double.isFinite(range) || range < 0.0 || range > 24.0) {
                throw new IllegalArgumentException("Invalid chain.range: " + range);
            }
            if (!Double.isFinite(damageMultiplier) || damageMultiplier < 0.0 || damageMultiplier > 2.0) {
                throw new IllegalArgumentException("Invalid chain.damage_multiplier: " + damageMultiplier);
            }
            if (maxHops < 0 || maxHops > 8) {
                throw new IllegalArgumentException("Invalid chain.max_hops: " + maxHops);
            }
            arcVfxAsset = DamageImmunity.optionalAssetId(arcVfxAsset, "chain.arc_vfx_asset");
            chainArcVfxAsset = DamageImmunity.optionalAssetId(chainArcVfxAsset, "chain.chain_arc_vfx_asset");
            if (chainStageTags == null || chainStageTags.isEmpty()) {
                chainStageTags = Set.of();
            } else {
                Set<String> cleaned = new LinkedHashSet<>(chainStageTags.size());
                for (String t : chainStageTags) {
                    if (t != null && !t.isBlank()) {
                        cleaned.add(t.trim().toLowerCase(Locale.ROOT));
                    }
                }
                chainStageTags = Collections.unmodifiableSet(cleaned);
            }
            chainStageRelation = Objects.requireNonNullElse(chainStageRelation, StageInteractionSpec.Relation.ALLY);
        }

        public boolean active() {
            return maxHops > 0 && range > 0.0 && damageMultiplier > 0.0;
        }

        public boolean allowsStageRelays() {
            return active() && !chainStageTags.isEmpty();
        }
    }

    public static final DetectorSpec NONE = new DetectorSpec(
            Shape.NONE, 0.0, 0.0, 0.0, 0, false, TargetConditionSpec.DEFAULT, ChainSpec.NONE);

    public DetectorSpec(
            Shape shape,
            double radius,
            double halfAngleDeg,
            double verticalTolerance,
            int maxTargets,
            boolean radialFalloff,
            TargetConditionSpec selector,
            ChainSpec chain
    ) {
        this(shape, radius, halfAngleDeg, verticalTolerance, maxTargets, radialFalloff,
                selector, chain, ExprValue.constant(radius));
    }

    public DetectorSpec {
        Objects.requireNonNull(shape, "detector.shape");
        radiusExpr = radiusExpr != null ? radiusExpr : ExprValue.constant(radius);
        radius = radiusExpr.isConstant() ? radiusExpr.constantValue() : 0.0;
        if (!Double.isFinite(radius) || radius < 0.0 || radius > 48.0) {
            throw new IllegalArgumentException("Invalid detector.radius: " + radius);
        }
        if (!Double.isFinite(halfAngleDeg) || halfAngleDeg < 0.0 || halfAngleDeg > 180.0) {
            throw new IllegalArgumentException("Invalid detector.half_angle_deg: " + halfAngleDeg);
        }
        if (!Double.isFinite(verticalTolerance) || verticalTolerance < 0.0 || verticalTolerance > 16.0) {
            throw new IllegalArgumentException("Invalid detector.vertical_tolerance: " + verticalTolerance);
        }
        if (maxTargets < 0 || maxTargets > 256) {
            throw new IllegalArgumentException("Invalid detector.max_targets: " + maxTargets);
        }
        selector = Objects.requireNonNullElse(selector, TargetConditionSpec.DEFAULT);
        chain = Objects.requireNonNullElse(chain, ChainSpec.NONE);
    }

    public double evalRadius(ExprContext ctx) {
        if (radiusExpr.isConstant()) {
            return radius;
        }
        return Math.clamp(radiusExpr.eval(ctx), 0.1, 48.0);
    }
}
