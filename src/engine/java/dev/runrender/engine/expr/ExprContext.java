package dev.runrender.engine.expr;

/**
 * Reusable zero-allocation evaluation context for {@link ExprEngine} expressions.
 * All scalar variables live in a fixed {@code double[]} slot array and status stack queries
 * are populated into a preallocated {@code int[]} array prior to evaluation.
 */
public final class ExprContext {
    public static final int SLOT_CHARGE_RATIO = 0;
    public static final int SLOT_DAMAGE_MULT = 1;
    public static final int SLOT_SPEED_MULT = 2;
    public static final int SLOT_RADIUS_MULT = 3;
    public static final int SLOT_COMBO_STEP = 4;
    public static final int SLOT_CASTER_HP = 5;
    public static final int SLOT_CASTER_MAX_HP = 6;
    public static final int SLOT_CASTER_MISSING_HP = 7;
    public static final int SLOT_CASTER_ENERGY = 8;
    public static final int SLOT_TARGET_HP = 9;
    public static final int SLOT_TARGET_MAX_HP = 10;
    public static final int SLOT_TARGET_MISSING_HP = 11;
    public static final int SLOT_TARGET_DISTANCE = 12;
    public static final int SLOT_OVERKILL_AMOUNT = 13;
    public static final int SLOT_NEARBY_TARGETS = 14;
    public static final int VAR_COUNT = 15;

    public static final int MAX_STACK_QUERIES = 32;
    static final int MAX_EVAL_STACK = 64;

    public static final int FAULT_NONE = 0;
    public static final int FAULT_DIV_ZERO = 1;
    public static final int FAULT_SQRT_NEG = 2;
    public static final int FAULT_NON_FINITE = 4;
    public static final int FAULT_CLAMP_RANGE = 8;

    final double[] vars = new double[VAR_COUNT];
    final int[] stackValues = new int[MAX_STACK_QUERIES];
    final double[] evalStack = new double[MAX_EVAL_STACK];
    int lastFaultMask = FAULT_NONE;

    public void reset() {
        for (int i = 0; i < VAR_COUNT; i++) {
            vars[i] = 0.0;
        }
        vars[SLOT_DAMAGE_MULT] = 1.0;
        vars[SLOT_SPEED_MULT] = 1.0;
        vars[SLOT_RADIUS_MULT] = 1.0;
        for (int i = 0; i < MAX_STACK_QUERIES; i++) {
            stackValues[i] = 0;
        }
        lastFaultMask = FAULT_NONE;
    }

    public void setStageParams(
            double chargeRatio, double damageMult, double speedMult, double radiusMult, int comboStep
    ) {
        vars[SLOT_CHARGE_RATIO] = finiteOrZero(chargeRatio);
        vars[SLOT_DAMAGE_MULT] = finiteOrZero(damageMult);
        vars[SLOT_SPEED_MULT] = finiteOrZero(speedMult);
        vars[SLOT_RADIUS_MULT] = finiteOrZero(radiusMult);
        vars[SLOT_COMBO_STEP] = Math.max(0, comboStep);
        vars[SLOT_NEARBY_TARGETS] = 0;
    }

    /** Spawn-only variable: never leaks into the next context. */
    public void setNearbyTargets(int count) {
        vars[SLOT_NEARBY_TARGETS] = Math.max(0, count);
    }

    public void setCaster(double hp, double maxHp, double energy) {
        double safeHp = Math.max(0.0, finiteOrZero(hp));
        double safeMax = Math.max(0.0, finiteOrZero(maxHp));
        vars[SLOT_CASTER_HP] = safeHp;
        vars[SLOT_CASTER_MAX_HP] = safeMax;
        vars[SLOT_CASTER_MISSING_HP] = Math.max(0.0, safeMax - safeHp);
        vars[SLOT_CASTER_ENERGY] = Math.max(0.0, finiteOrZero(energy));
    }

    public void setTarget(double hp, double maxHp, double distance) {
        double safeHp = Math.max(0.0, finiteOrZero(hp));
        double safeMax = Math.max(0.0, finiteOrZero(maxHp));
        vars[SLOT_TARGET_HP] = safeHp;
        vars[SLOT_TARGET_MAX_HP] = safeMax;
        vars[SLOT_TARGET_MISSING_HP] = Math.max(0.0, safeMax - safeHp);
        vars[SLOT_TARGET_DISTANCE] = Math.max(0.0, finiteOrZero(distance));
    }

    public void clearTarget() {
        vars[SLOT_TARGET_HP] = 0.0;
        vars[SLOT_TARGET_MAX_HP] = 0.0;
        vars[SLOT_TARGET_MISSING_HP] = 0.0;
        vars[SLOT_TARGET_DISTANCE] = 0.0;
    }

    public void setOverkillAmount(double overkillAmount) {
        vars[SLOT_OVERKILL_AMOUNT] = Math.max(0.0, finiteOrZero(overkillAmount));
    }

    public void setStackValue(int index, int stacks) {
        if (index >= 0 && index < MAX_STACK_QUERIES) {
            stackValues[index] = Math.max(0, stacks);
        }
    }

    public void clearFaults() {
        lastFaultMask = FAULT_NONE;
    }

    public int lastFaultMask() {
        return lastFaultMask;
    }

    public static String describeFault(int mask) {
        if (mask == FAULT_NONE) return "";
        if ((mask & FAULT_DIV_ZERO) != 0) return "division by near-zero clamped to 0.0";
        if ((mask & FAULT_SQRT_NEG) != 0) return "sqrt of negative value clamped to 0.0";
        if ((mask & FAULT_CLAMP_RANGE) != 0) return "clamp(v, min, max) with min > max clamped to 0.0";
        return "non-finite result (NaN/Infinity) clamped to 0.0";
    }

    private static double finiteOrZero(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }
}
