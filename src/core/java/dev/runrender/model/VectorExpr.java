package dev.runrender.model;

/** Three-component expression evaluated in-place without allocation on hot paths. */
public record VectorExpr(ScalarExpr x, ScalarExpr y, ScalarExpr z) {
    public static final VectorExpr ZERO = constant(0, 0, 0);
    public static final VectorExpr ONE = constant(1, 1, 1);

    public static VectorExpr constant(double x, double y, double z) {
        return new VectorExpr(ScalarExpr.constant(x), ScalarExpr.constant(y), ScalarExpr.constant(z));
    }

    public void evalInto(ScalarExpr.EvalContext ctx, String pathPrefix, double[] out, int offset) {
        out[offset]     = x.eval(ctx, pathPrefix);
        out[offset + 1] = y.eval(ctx, pathPrefix);
        out[offset + 2] = z.eval(ctx, pathPrefix);
    }
}
