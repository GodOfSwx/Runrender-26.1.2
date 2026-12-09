package dev.runrender.model;

/** Zero-allocation scalar expression AST supporting constants, clocks, parameters, math ops, and curves. */
public sealed interface ScalarExpr permits
        ScalarExpr.Const, ScalarExpr.Time, ScalarExpr.Param, ScalarExpr.Unary,
        ScalarExpr.Binary, ScalarExpr.Clamp, ScalarExpr.CurveSample {

    enum TimeClock { EFFECT, PHASE, ELEMENT, LIFE_PROGRESS }
    enum UnaryOp { NEG, ABS, SIN, COS, SQRT }
    enum BinaryOp { ADD, SUB, MUL, DIV, MIN, MAX, POW }

    @FunctionalInterface
    interface EvalContext {
        double effectTime();
        default double phaseTime() { return effectTime(); }
        default double elementAge() { return effectTime(); }
        default double lifeProgress() { return 0.0; }
        default double param(String name) { return 0.0; }
    }

    double eval(EvalContext ctx, String errorPath);

    static ScalarExpr constant(double value) { return new Const(value); }

    record Const(double value) implements ScalarExpr {
        public Const {
            if (!Double.isFinite(value)) throw new VdfException("MODEL_EXPR", "const", "Expression constant must be finite");
        }
        @Override public double eval(EvalContext ctx, String errorPath) { return value; }
    }

    record Time(TimeClock clock) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            return switch (clock) {
                case EFFECT -> ctx.effectTime();
                case PHASE -> ctx.phaseTime();
                case ELEMENT -> ctx.elementAge();
                case LIFE_PROGRESS -> ctx.lifeProgress();
            };
        }
    }

    record Param(String name) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            double v = ctx.param(name);
            if (!Double.isFinite(v)) throw new VdfException("EVAL_PARAM", errorPath, "Non-finite parameter: " + name);
            return v;
        }
    }

    record Unary(UnaryOp op, ScalarExpr inner) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            double x = inner.eval(ctx, errorPath);
            double res = switch (op) {
                case NEG -> -x;
                case ABS -> Math.abs(x);
                case SIN -> Math.sin(x);
                case COS -> Math.cos(x);
                case SQRT -> {
                    if (x < 0.0) throw new VdfException("EVAL_DOMAIN", errorPath, "sqrt of negative value: " + x);
                    yield Math.sqrt(x);
                }
            };
            if (!Double.isFinite(res)) throw new VdfException("EVAL_NON_FINITE", errorPath, op + " overflowed");
            return res;
        }
    }

    record Binary(BinaryOp op, ScalarExpr left, ScalarExpr right) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            double a = left.eval(ctx, errorPath);
            double b = right.eval(ctx, errorPath);
            double res = switch (op) {
                case ADD -> a + b;
                case SUB -> a - b;
                case MUL -> a * b;
                case DIV -> {
                    if (Math.abs(b) < 1e-12) throw new VdfException("EVAL_DIV_ZERO", errorPath, "Division by zero");
                    yield a / b;
                }
                case MIN -> Math.min(a, b);
                case MAX -> Math.max(a, b);
                case POW -> Math.pow(a, b);
            };
            if (!Double.isFinite(res)) throw new VdfException("EVAL_NON_FINITE", errorPath, op + " produced non-finite value");
            return res;
        }
    }

    record Clamp(ScalarExpr value, ScalarExpr min, ScalarExpr max) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            double v = value.eval(ctx, errorPath);
            double lo = min.eval(ctx, errorPath);
            double hi = max.eval(ctx, errorPath);
            if (lo > hi) throw new VdfException("EVAL_RANGE", errorPath, "clamp min > max");
            return Math.clamp(v, lo, hi);
        }
    }

    record CurveSample(Curve curve, ScalarExpr clockExpr) implements ScalarExpr {
        @Override public double eval(EvalContext ctx, String errorPath) {
            return curve.sample(clockExpr.eval(ctx, errorPath));
        }
    }
}
