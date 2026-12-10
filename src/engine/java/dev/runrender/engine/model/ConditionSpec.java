package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprEngine;
import dev.runrender.engine.expr.ExprValue;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Composable zero-allocation boolean condition tree supporting logical combinators,
 * expression comparisons, status/tag checks, and actor environment flags (including backstab).
 */
public sealed interface ConditionSpec permits
        ConditionSpec.Always,
        ConditionSpec.AllOf,
        ConditionSpec.AnyOf,
        ConditionSpec.Not,
        ConditionSpec.ExprCompare,
        ConditionSpec.HasStatus,
        ConditionSpec.HasStatusTag,
        ConditionSpec.Environment {

    enum Role { SELF, TARGET }

    enum CompareOp {
        LT, LE, GT, GE, EQ, NE;

        public static CompareOp parse(String raw) {
            if (raw == null) throw new IllegalArgumentException("Condition comparison 'op' is required");
            return switch (raw.trim()) {
                case "<", "LT", "lt" -> LT;
                case "<=", "LE", "le" -> LE;
                case ">", "GT", "gt" -> GT;
                case ">=", "GE", "ge" -> GE;
                case "==", "=", "EQ", "eq" -> EQ;
                case "!=", "<>", "NE", "ne" -> NE;
                default -> throw new IllegalArgumentException("Unknown comparison operator: " + raw);
            };
        }

        public boolean eval(double a, double b) {
            return switch (this) {
                case LT -> a < b;
                case LE -> a <= b;
                case GT -> a > b;
                case GE -> a >= b;
                case EQ -> Math.abs(a - b) < 1.0e-6;
                case NE -> Math.abs(a - b) >= 1.0e-6;
            };
        }
    }

    enum EnvFlag { AIRBORNE, IN_WATER_OR_RAIN, SNEAKING, SPRINTING, BACKSTAB }

    /**
     * Reusable zero-allocation snapshot of spatial/environment booleans for condition evaluation.
     */
    final class EnvironmentFacts {
        public boolean selfAirborne;
        public boolean selfInWaterOrRain;
        public boolean selfSneaking;
        public boolean selfSprinting;
        public boolean targetAirborne;
        public boolean targetInWaterOrRain;
        public boolean targetSneaking;
        public boolean targetSprinting;
        public boolean backstab;

        public void reset() {
            selfAirborne = false;
            selfInWaterOrRain = false;
            selfSneaking = false;
            selfSprinting = false;
            targetAirborne = false;
            targetInWaterOrRain = false;
            targetSneaking = false;
            targetSprinting = false;
            backstab = false;
        }

        public static boolean isBackstab(
                double attackerX, double attackerZ,
                double targetX, double targetZ,
                double targetLookX, double targetLookZ
        ) {
            double dx = targetX - attackerX;
            double dz = targetZ - attackerZ;
            double distSq = dx * dx + dz * dz;
            if (distSq < 1.0e-12) return false;
            double lookLen = Math.hypot(targetLookX, targetLookZ);
            if (lookLen < 1.0e-6) return false;
            double dist = Math.sqrt(distSq);
            double dot = (targetLookX / lookLen) * (dx / dist) + (targetLookZ / lookLen) * (dz / dist);
            return dot > 0.5;
        }

        boolean flag(EnvFlag flag, Role role) {
            return switch (flag) {
                case AIRBORNE -> role == Role.TARGET ? targetAirborne : selfAirborne;
                case IN_WATER_OR_RAIN -> role == Role.TARGET ? targetInWaterOrRain : selfInWaterOrRain;
                case SNEAKING -> role == Role.TARGET ? targetSneaking : selfSneaking;
                case SPRINTING -> role == Role.TARGET ? targetSprinting : selfSprinting;
                case BACKSTAB -> backstab;
            };
        }
    }

    /** Read-only status lookup abstraction implemented by {@code StatusTracker} to keep {@code model} acyclic. */
    interface StatusLookup {
        int statusStacks(UUID targetUuid, String primaryId, String altId, long nowTick);
        boolean hasTagStacks(UUID targetUuid, String tag, int minStacks, long nowTick);
    }

    Always TRUE = new Always(true);
    Always FALSE = new Always(false);

    boolean evaluate(
            ExprContext ctx,
            StatusLookup status,
            UUID selfUuid,
            UUID targetUuid,
            EnvironmentFacts env,
            long nowTick
    );

    default boolean referencesTarget() {
        return false;
    }

    default boolean referencesOverkillAmount() {
        return false;
    }

    record Always(boolean value) implements ConditionSpec {
        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            return value;
        }
    }

    record AllOf(List<ConditionSpec> children) implements ConditionSpec {
        public AllOf {
            children = children == null ? List.of() : List.copyOf(children);
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            for (int i = 0; i < children.size(); i++) {
                if (!children.get(i).evaluate(ctx, status, selfUuid, targetUuid, env, nowTick)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean referencesTarget() {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).referencesTarget()) return true;
            }
            return false;
        }

        @Override
        public boolean referencesOverkillAmount() {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).referencesOverkillAmount()) return true;
            }
            return false;
        }
    }

    record AnyOf(List<ConditionSpec> children) implements ConditionSpec {
        public AnyOf {
            children = children == null ? List.of() : List.copyOf(children);
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).evaluate(ctx, status, selfUuid, targetUuid, env, nowTick)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean referencesTarget() {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).referencesTarget()) return true;
            }
            return false;
        }

        @Override
        public boolean referencesOverkillAmount() {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).referencesOverkillAmount()) return true;
            }
            return false;
        }
    }

    record Not(ConditionSpec inner) implements ConditionSpec {
        public Not {
            Objects.requireNonNull(inner, "not condition inner");
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            return !inner.evaluate(ctx, status, selfUuid, targetUuid, env, nowTick);
        }

        @Override
        public boolean referencesTarget() {
            return inner.referencesTarget();
        }

        @Override
        public boolean referencesOverkillAmount() {
            return inner.referencesOverkillAmount();
        }
    }

    record ExprCompare(ExprValue left, CompareOp op, ExprValue right) implements ConditionSpec {
        public ExprCompare {
            left = Objects.requireNonNullElse(left, ExprValue.ZERO);
            op = Objects.requireNonNull(op, "op");
            right = Objects.requireNonNullElse(right, ExprValue.ZERO);
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            double lv = evalSide(left, ctx, status, selfUuid, targetUuid, nowTick);
            double rv = evalSide(right, ctx, status, selfUuid, targetUuid, nowTick);
            return op.eval(lv, rv);
        }

        private static double evalSide(
                ExprValue val, ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid, long nowTick
        ) {
            ExprEngine.Compiled compiled = val.compiled();
            if (compiled == null || ctx == null) {
                return val.isConstant() ? val.constantValue() : (ctx != null ? val.eval(ctx) : 0.0);
            }
            int count = compiled.stackQueryCount();
            for (int i = 0; i < count; i++) {
                UUID actor = compiled.stackIsCaster(i) ? selfUuid : targetUuid;
                int stacks = (actor != null && status != null)
                        ? status.statusStacks(actor, compiled.stackPrimaryId(i), compiled.stackAltId(i), nowTick)
                        : 0;
                ctx.setStackValue(i, stacks);
            }
            return compiled.eval(ctx);
        }

        @Override
        public boolean referencesTarget() {
            return left.usesTarget() || right.usesTarget();
        }

        @Override
        public boolean referencesOverkillAmount() {
            return left.usesOverkillAmount() || right.usesOverkillAmount();
        }
    }

    record HasStatus(Role role, String statusId, String altStatusId, int minStacks) implements ConditionSpec {
        public HasStatus(Role role, String statusId, int minStacks) {
            this(role, statusId, computeAlt(statusId), minStacks);
        }

        public HasStatus {
            role = Objects.requireNonNullElse(role, Role.TARGET);
            if (statusId == null || statusId.isBlank()) {
                throw new IllegalArgumentException("condition.has_status requires non-blank status_id");
            }
            statusId = statusId.trim();
            altStatusId = altStatusId != null ? altStatusId : computeAlt(statusId);
            if (minStacks < 1 || minStacks > 32) {
                throw new IllegalArgumentException("condition.min_stacks must be in [1, 32]: " + minStacks);
            }
        }

        private static String computeAlt(String raw) {
            if (raw == null) return null;
            String trimmed = raw.trim();
            if (trimmed.indexOf(':') < 0) return "runrender:" + trimmed;
            if (trimmed.startsWith("runrender:")) return trimmed.substring("runrender:".length());
            return null;
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            if (status == null) return false;
            UUID actor = role == Role.TARGET ? targetUuid : selfUuid;
            return actor != null && status.statusStacks(actor, statusId, altStatusId, nowTick) >= minStacks;
        }

        @Override
        public boolean referencesTarget() {
            return role == Role.TARGET;
        }
    }

    record HasStatusTag(Role role, String tag, int minStacks) implements ConditionSpec {
        public HasStatusTag {
            role = Objects.requireNonNullElse(role, Role.TARGET);
            if (tag == null || tag.isBlank()) {
                throw new IllegalArgumentException("condition.has_status_tag requires non-blank tag");
            }
            tag = tag.trim().toLowerCase(Locale.ROOT);
            if (minStacks < 1 || minStacks > 32) {
                throw new IllegalArgumentException("condition.min_stacks must be in [1, 32]: " + minStacks);
            }
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            if (status == null) return false;
            UUID actor = role == Role.TARGET ? targetUuid : selfUuid;
            return actor != null && status.hasTagStacks(actor, tag, minStacks, nowTick);
        }

        @Override
        public boolean referencesTarget() {
            return role == Role.TARGET;
        }
    }

    record Environment(EnvFlag flag, Role role, boolean expected) implements ConditionSpec {
        public Environment {
            Objects.requireNonNull(flag, "condition environment flag");
            role = Objects.requireNonNullElse(role, Role.SELF);
        }

        @Override
        public boolean evaluate(ExprContext ctx, StatusLookup status, UUID selfUuid, UUID targetUuid,
                                EnvironmentFacts env, long nowTick) {
            if (env == null) return !expected;
            return env.flag(flag, role) == expected;
        }

        @Override
        public boolean referencesTarget() {
            return flag == EnvFlag.BACKSTAB || role == Role.TARGET;
        }
    }
}
