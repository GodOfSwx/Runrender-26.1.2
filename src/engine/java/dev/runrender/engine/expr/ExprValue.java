package dev.runrender.engine.expr;

import java.util.Objects;

/**
 * Dual static-number / compiled-expression field value with constant fast-path and backward-compatible bounds.
 */
public final class ExprValue {
    public static final ExprValue ZERO = new ExprValue(0.0, null);
    public static final ExprValue ONE = new ExprValue(1.0, null);

    private final double constantValue;
    private final ExprEngine.Compiled compiled;

    private ExprValue(double constantValue, ExprEngine.Compiled compiled) {
        this.constantValue = constantValue;
        this.compiled = compiled;
    }

    public static ExprValue constant(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Numeric value must be finite: " + value);
        }
        if (value == 0.0) return ZERO;
        if (value == 1.0) return ONE;
        return new ExprValue(value, null);
    }

    public static ExprValue parse(String expression) {
        return new ExprValue(0.0, ExprEngine.compile(expression));
    }

    public static ExprValue parseSpawnCount(String expression) {
        return new ExprValue(0.0, ExprEngine.compileSpawnCount(expression));
    }

    public boolean isConstant() {
        return compiled == null;
    }

    public double constantValue() {
        return constantValue;
    }

    public double fallbackDouble() {
        return compiled == null ? constantValue : 0.0;
    }

    public ExprEngine.Compiled compiled() {
        return compiled;
    }

    public String rawExpression() {
        return compiled != null ? compiled.source() : Double.toString(constantValue);
    }

    public boolean usesTarget() {
        return compiled != null && compiled.usesTarget();
    }

    public boolean usesDamageMult() {
        return compiled != null && compiled.usesDamageMult();
    }

    public boolean usesRadiusMult() {
        return compiled != null && compiled.usesRadiusMult();
    }

    public boolean usesOverkillAmount() {
        return compiled != null && compiled.usesOverkillAmount();
    }

    public double eval(ExprContext ctx) {
        if (compiled == null) {
            return constantValue;
        }
        return compiled.eval(ctx);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ExprValue other)) return false;
        if (compiled == null && other.compiled == null) {
            return Double.compare(constantValue, other.constantValue) == 0;
        }
        return Objects.equals(compiled, other.compiled);
    }

    @Override
    public int hashCode() {
        return compiled == null ? Double.hashCode(constantValue) : compiled.hashCode();
    }

    @Override
    public String toString() {
        return compiled == null ? Double.toString(constantValue) : compiled.source();
    }
}
