package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure data-driven status effect and mark specifications for skill casts, hit triggers,
 * periodic DoTs, crowd control, and cross-skill mark detonation synergies.
 */
public final class StatusSpec {
    private static final int MAX_ICD_TICKS = 20 * 300;

    private StatusSpec() {}

    public enum EffectKind {
        SLOW,
        ROOT,
        STUN,
        SILENCE,
        DOT,
        SHIELD,
        HASTE,
        MARK
    }

    public enum StackRule {
        REFRESH,
        STACK_INTENSITY,
        EXTEND,
        HIGHEST
    }

    public record Entry(
            String id,
            EffectKind kind,
            int durationTicks,
            int tickIntervalTicks,
            double potency,
            int maxStacks,
            StackRule stackRule,
            String vfxAsset,
            HitOutcome.Condition trigger,
            int icdTicks,
            Set<String> tags,
            ExprValue potencyExpr,
            StatModifiersSpec statModifiers
    ) {
        public Entry(
                String id,
                EffectKind kind,
                int durationTicks,
                int tickIntervalTicks,
                double potency,
                int maxStacks,
                StackRule stackRule,
                String vfxAsset
        ) {
            this(id, kind, durationTicks, tickIntervalTicks, potency, maxStacks, stackRule, vfxAsset,
                    HitOutcome.Condition.ON_TOUCH, 0, Set.of());
        }

        public Entry(
                String id,
                EffectKind kind,
                int durationTicks,
                int tickIntervalTicks,
                double potency,
                int maxStacks,
                StackRule stackRule,
                String vfxAsset,
                HitOutcome.Condition trigger,
                int icdTicks
        ) {
            this(id, kind, durationTicks, tickIntervalTicks, potency, maxStacks, stackRule, vfxAsset,
                    trigger, icdTicks, Set.of());
        }

        public Entry(
                String id,
                EffectKind kind,
                int durationTicks,
                int tickIntervalTicks,
                double potency,
                int maxStacks,
                StackRule stackRule,
                String vfxAsset,
                HitOutcome.Condition trigger,
                int icdTicks,
                Set<String> tags
        ) {
            this(id, kind, durationTicks, tickIntervalTicks, potency, maxStacks, stackRule, vfxAsset,
                    trigger, icdTicks, tags, ExprValue.constant(potency), StatModifiersSpec.NONE);
        }

        public Entry(
                String id,
                EffectKind kind,
                int durationTicks,
                int tickIntervalTicks,
                double potency,
                int maxStacks,
                StackRule stackRule,
                String vfxAsset,
                HitOutcome.Condition trigger,
                int icdTicks,
                Set<String> tags,
                ExprValue potencyExpr
        ) {
            this(id, kind, durationTicks, tickIntervalTicks, potency, maxStacks, stackRule, vfxAsset,
                    trigger, icdTicks, tags, potencyExpr, StatModifiersSpec.NONE);
        }

        public Entry {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("status.id is required");
            id = id.trim();
            Objects.requireNonNull(kind, "status.kind");
            if (durationTicks < 1 || durationTicks > 20 * 300) {
                throw new IllegalArgumentException("Invalid status.duration_ticks: " + durationTicks);
            }
            if (tickIntervalTicks < 1 || tickIntervalTicks > 20 * 60) {
                throw new IllegalArgumentException("Invalid status.tick_interval_ticks: " + tickIntervalTicks);
            }
            potencyExpr = potencyExpr != null ? potencyExpr : ExprValue.constant(potency);
            potency = potencyExpr.isConstant() ? potencyExpr.constantValue() : 0.0;
            if (!Double.isFinite(potency) || potency < 0.0) {
                throw new IllegalArgumentException("Invalid status.potency: " + potency);
            }
            if (kind == EffectKind.SLOW && potency > 0.99) {
                throw new IllegalArgumentException("SLOW potency must be <= 0.99: " + potency);
            }
            if (kind == EffectKind.HASTE && potency > 3.0) {
                throw new IllegalArgumentException("HASTE potency must be <= 3.0: " + potency);
            }
            if (maxStacks < 1 || maxStacks > 32) {
                throw new IllegalArgumentException("Invalid status.max_stacks: " + maxStacks);
            }
            stackRule = stackRule == null ? (kind == EffectKind.MARK ? StackRule.STACK_INTENSITY : StackRule.REFRESH) : stackRule;
            vfxAsset = DamageImmunity.optionalAssetId(vfxAsset, "status.vfx_asset");
            trigger = trigger == null ? HitOutcome.Condition.ON_TOUCH : trigger;
            if (icdTicks < 0 || icdTicks > MAX_ICD_TICKS) {
                throw new IllegalArgumentException("Invalid status.icd_ticks: " + icdTicks);
            }
            if (tags == null || tags.isEmpty()) {
                tags = Set.of();
            } else {
                Set<String> cleaned = new LinkedHashSet<>(tags.size());
                for (String t : tags) {
                    if (t != null && !t.isBlank()) {
                        cleaned.add(t.trim().toLowerCase(Locale.ROOT));
                    }
                }
                tags = Collections.unmodifiableSet(cleaned);
            }
            statModifiers = Objects.requireNonNullElse(statModifiers, StatModifiersSpec.NONE);
        }

        public double evalPotency(ExprContext ctx) {
            return clampPotency(kind, potencyExpr.isConstant() ? potency : potencyExpr.eval(ctx));
        }
    }

    public static double clampPotency(EffectKind kind, double raw) {
        if (!Double.isFinite(raw) || raw < 0.0) return 0.0;
        if (kind == EffectKind.SLOW) return Math.min(raw, 0.99);
        if (kind == EffectKind.HASTE) return Math.min(raw, 3.0);
        return raw;
    }

    public record DetonateRule(
            String markId,
            int minStacks,
            boolean consume,
            double bonusDamage,
            double bonusDamagePerStack,
            double chainRadius,
            double chainDamage,
            String vfxAsset,
            List<Entry> applyOnDetonate,
            HitOutcome.Condition trigger,
            int icdTicks
    ) {
        public DetonateRule(
                String markId,
                int minStacks,
                boolean consume,
                double bonusDamage,
                double bonusDamagePerStack,
                double chainRadius,
                double chainDamage,
                String vfxAsset,
                List<Entry> applyOnDetonate
        ) {
            this(markId, minStacks, consume, bonusDamage, bonusDamagePerStack, chainRadius, chainDamage,
                    vfxAsset, applyOnDetonate, HitOutcome.Condition.ON_TOUCH, 0);
        }

        public DetonateRule {
            if (markId == null || markId.isBlank()) throw new IllegalArgumentException("detonate.mark_id is required");
            markId = markId.trim();
            if (minStacks < 1 || minStacks > 32) {
                throw new IllegalArgumentException("Invalid detonate.min_stacks: " + minStacks);
            }
            if (!Double.isFinite(bonusDamage) || bonusDamage < 0.0
                    || !Double.isFinite(bonusDamagePerStack) || bonusDamagePerStack < 0.0) {
                throw new IllegalArgumentException("Invalid detonate bonus damage");
            }
            if (!Double.isFinite(chainRadius) || chainRadius < 0.0 || chainRadius > 16.0) {
                throw new IllegalArgumentException("Invalid detonate.chain_radius: " + chainRadius);
            }
            if (!Double.isFinite(chainDamage) || chainDamage < 0.0) {
                throw new IllegalArgumentException("Invalid detonate.chain_damage: " + chainDamage);
            }
            vfxAsset = DamageImmunity.optionalAssetId(vfxAsset, "detonate.vfx_asset");
            applyOnDetonate = applyOnDetonate == null ? List.of() : List.copyOf(applyOnDetonate);
            trigger = trigger == null ? HitOutcome.Condition.ON_TOUCH : trigger;
            if (icdTicks < 0 || icdTicks > MAX_ICD_TICKS) {
                throw new IllegalArgumentException("Invalid detonate.icd_ticks: " + icdTicks);
            }
        }
    }

    public record SkillStatuses(
            List<Entry> onCast,
            List<Entry> onHit,
            List<DetonateRule> detonateMarks
    ) {
        public static final SkillStatuses NONE = new SkillStatuses(List.of(), List.of(), List.of());

        public SkillStatuses {
            onCast = onCast == null ? List.of() : List.copyOf(onCast);
            onHit = onHit == null ? List.of() : List.copyOf(onHit);
            detonateMarks = detonateMarks == null ? List.of() : List.copyOf(detonateMarks);
        }
    }
}
