package dev.runrender.model;

import java.util.Arrays;

/** Immutable scalar keyframes. Linear by default (baked LUT), optionally shape-preserving cubic. */
public final class Curve {
    public static final Curve ONE = constant(1.0);
    public static final Curve ZERO = constant(0.0);
    /** Default fade-out curve when particle {@code alphaOverLife} is omitted. */
    public static final Curve LINEAR_FALLOFF = new Curve(
            new double[]{0.0, 1.0},
            new double[]{1.0, 0.0});
    /** Default fade-in/hold/fade-out curve when volume {@code densityOverLife} is omitted. */
    public static final Curve ALPHA_RAMP = new Curve(
            new double[]{0.0, 0.15, 0.75, 1.0},
            new double[]{0.0, 1.0, 1.0, 0.0});
    private static final int LUT_SEGMENTS = Long.SIZE;

    // A straight segment is exactly representable by its two LUT endpoints.
    // Mark only intervals containing a knot, or touching a duplicate-time step.
    private static long exactIntervals(double[] times) {
        long bits = 0;
        for (int i = 0; i < times.length; i++) {
            double scaled = times[i] * LUT_SEGMENTS;
            int bin = (int) scaled;
            if (scaled != bin) {
                bits |= 1L << bin;
            } else if (i > 0 && times[i] == times[i - 1]) {
                if (bin > 0) bits |= 1L << (bin - 1);
                if (bin < LUT_SEGMENTS) bits |= 1L << bin;
            }
        }
        return bits;
    }

    // First key at or after t; for duplicate keys the left value holds at the knot.
    private static int upperKey(double[] times, double t) {
        int lo = 1, hi = times.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] < t) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static double mix(double a, double b, double f) {
        if (f == 1) return b;
        double delta = b - a;
        return Double.isFinite(delta) ? a + delta * f : a * (1 - f) + b * f;
    }

    private final double[] times;
    private final double[] values;
    private final double[] lut;
    private final long exactMask;
    private final double[] cubicSlopes;

    public Curve(double[] times, double[] values) {
        this(times, values, false);
    }

    /** Strictly increasing times; each segment stays between its two authored values. */
    public static Curve monotoneCubic(double[] times, double[] values) {
        return new Curve(times, values, true);
    }

    private Curve(double[] times, double[] values, boolean cubic) {
        if (times == null || values == null || times.length == 0 || times.length != values.length) {
            throw new VdfException("MODEL_CURVE", "curve", "Curve requires matching non-empty times and values");
        }
        if (cubic && times.length < 2) {
            throw new VdfException("MODEL_CURVE", "curve", "MONOTONE_CUBIC requires at least two keys");
        }
        double prev = -1.0;
        for (int i = 0; i < times.length; i++) {
            double t = times[i], v = values[i];
            if (!Double.isFinite(t) || !Double.isFinite(v) || t < 0.0 || t > 1.0) {
                throw new VdfException("MODEL_CURVE", "curve", "Curve points must lie in [0, 1] with finite values");
            }
            if (t < prev) {
                throw new VdfException("MODEL_CURVE", "curve", "Curve keyframe times must be non-decreasing");
            }
            if (cubic && t == prev) {
                throw new VdfException("MODEL_CURVE", "curve", "MONOTONE_CUBIC times must be strictly increasing");
            }
            prev = t;
        }
        this.times = Arrays.copyOf(times, times.length);
        this.values = Arrays.copyOf(values, values.length);
        this.cubicSlopes = cubic ? bakeCubicSlopes(this.times, this.values) : null;
        this.exactMask = cubic ? 0 : exactIntervals(this.times);
        if (cubic || this.times.length == 1) {
            this.lut = null;
        } else {
            this.lut = new double[LUT_SEGMENTS + 1];
            for (int i = 0; i <= LUT_SEGMENTS; i++) {
                this.lut[i] = sampleExact(i / (double) LUT_SEGMENTS);
            }
        }
    }

    // Left/right derivatives per segment, normalized by its secant. Endpoint derivatives
    // match the end secants; a flat segment or a change of direction leaves a zero tangent.
    private static double[] bakeCubicSlopes(double[] times, double[] values) {
        double[] slopes = new double[2 * (times.length - 1)];
        slopes[0] = slopes[slopes.length - 1] = 1;
        double left = 0;
        for (int i = 0; i < times.length - 1; i++) {
            double h = times[i + 1] - times[i];
            double right = (values[i + 1] - values[i]) / h;
            if (!Double.isFinite(right)) {
                // Extreme finite keys can overflow a secant. Only this segment becomes linear.
                slopes[2 * i] = slopes[2 * i + 1] = 1;
            } else if (i > 0 && Double.isFinite(left) && ((left > 0 && right > 0) || (left < 0 && right < 0))) {
                // Weighted harmonic mean, divided by each secant before evaluation to
                // avoid products of huge or tiny slopes. Ratios in [0,3] preserve shape.
                double w = (1 + h / (times[i + 1] - times[i - 1])) / 3;
                slopes[2 * i - 1] = Math.min(3, 1 / (w + (1 - w) * (left / right)));
                slopes[2 * i] = Math.min(3, 1 / (1 - w + w * (right / left)));
            }
            left = right;
        }
        return slopes;
    }

    public static Curve constant(double v) {
        return new Curve(new double[]{0.0}, new double[]{v});
    }

    public boolean isConstant() { return times.length == 1; }
    public int pointCount() { return times.length; }

    /** Upper bound including peaks between adjacent simulation samples. */
    public double maximum() {
        double max = values[0];
        for (int i = 1; i < values.length; i++) max = Math.max(max, values[i]);
        return max;
    }

    /** Checks every authored keyframe, even one narrower than a baked LUT interval. */
    boolean valuesInRange(double min, double max) {
        for (double value : values) {
            if (value < min || value > max) return false;
        }
        return true;
    }

    public double sample(double t) {
        if (cubicSlopes != null) return sampleExact(t);
        if (lut == null || Double.isNaN(t)) return values[0];
        if (t <= 0.0) return lut[0];
        if (t >= 1.0) return lut[LUT_SEGMENTS];
        double scaled = t * LUT_SEGMENTS;
        int idx = (int) scaled;
        if (idx >= LUT_SEGMENTS) return lut[LUT_SEGMENTS];
        if ((exactMask & (1L << idx)) != 0) return sampleExact(t);
        return mix(lut[idx], lut[idx + 1], scaled - idx);
    }

    private double sampleExact(double t) {
        if (times.length == 1 || Double.isNaN(t) || t <= times[0]) return values[0];
        int last = times.length - 1;
        if (t >= times[last]) return values[last];
        int hi = upperKey(times, t);
        double span = times[hi] - times[hi - 1];
        double left = t - times[hi - 1];
        double a = values[hi - 1], b = values[hi];
        if (cubicSlopes == null) return mix(a, b, left / span);
        if (t == times[hi]) return b;
        // Evaluate from the nearer endpoint to avoid cancellation at narrow peaks.
        double right = times[hi] - t;
        double m0 = cubicSlopes[2 * hi - 2], m1 = cubicSlopes[2 * hi - 1];
        double value = left <= right
                ? mix(a, b, hermite(left / span, m0, m1))
                : mix(b, a, hermite(right / span, m1, m0));
        return Math.clamp(value, Math.min(a, b), Math.max(a, b));
    }

    private static double hermite(double f, double m0, double m1) {
        return f * (m0 + f * (3 - 2 * m0 - m1 + f * (m0 + m1 - 2)));
    }

    /** Four-channel piecewise-linear RGBA color curve over [0, 1] with a baked LUT fast path. */
    public static final class ColorCurve {
        public static final ColorCurve WHITE = new ColorCurve(
                new double[]{0.0}, new double[]{1, 1, 1, 1});

        private final double[] times;
        private final double[] rgba;
        private final float[] lut;
        private final long exactMask;

        public ColorCurve(double[] times, double[] rgbaFlat4) {
            if (times == null || rgbaFlat4 == null || times.length == 0 || rgbaFlat4.length != times.length * 4) {
                throw new VdfException("MODEL_COLOR_CURVE", "color_curve", "ColorCurve requires 4 RGBA values per keyframe");
            }
            double prev = -1.0;
            for (double t : times) {
                if (!Double.isFinite(t) || t < 0.0 || t > 1.0 || t < prev) {
                    throw new VdfException("MODEL_COLOR_CURVE", "color_curve", "ColorCurve times must be non-decreasing in [0, 1]");
                }
                prev = t;
            }
            for (double c : rgbaFlat4) {
                if (!Double.isFinite(c)) {
                    throw new VdfException("MODEL_COLOR_CURVE", "color_curve", "ColorCurve channels must be finite");
                }
            }
            this.times = Arrays.copyOf(times, times.length);
            this.rgba = Arrays.copyOf(rgbaFlat4, rgbaFlat4.length);
            this.exactMask = exactIntervals(this.times);
            if (this.times.length == 1) {
                this.lut = null;
            } else {
                this.lut = new float[(LUT_SEGMENTS + 1) * 4];
                for (int i = 0; i <= LUT_SEGMENTS; i++) {
                    sampleExact(i / (double) LUT_SEGMENTS, this.lut, i * 4);
                }
            }
        }

        public void sample(double t, float[] out, int offset) {
            if (lut == null || Double.isNaN(t)) {
                out[offset] = (float) rgba[0];
                out[offset + 1] = (float) rgba[1];
                out[offset + 2] = (float) rgba[2];
                out[offset + 3] = (float) rgba[3];
                return;
            }
            if (t <= 0.0) {
                out[offset] = lut[0];
                out[offset + 1] = lut[1];
                out[offset + 2] = lut[2];
                out[offset + 3] = lut[3];
                return;
            }
            if (t >= 1.0) {
                int end = LUT_SEGMENTS * 4;
                out[offset] = lut[end];
                out[offset + 1] = lut[end + 1];
                out[offset + 2] = lut[end + 2];
                out[offset + 3] = lut[end + 3];
                return;
            }
            double scaled = t * LUT_SEGMENTS;
            int idx = (int) scaled;
            if (idx >= LUT_SEGMENTS) {
                int end = LUT_SEGMENTS * 4;
                out[offset] = lut[end];
                out[offset + 1] = lut[end + 1];
                out[offset + 2] = lut[end + 2];
                out[offset + 3] = lut[end + 3];
                return;
            }
            if ((exactMask & (1L << idx)) != 0) {
                sampleExact(t, out, offset);
                return;
            }
            float f = (float) (scaled - idx);
            int a = idx * 4;
            int b = a + 4;
            out[offset]     = lut[a] + (lut[b] - lut[a]) * f;
            out[offset + 1] = lut[a + 1] + (lut[b + 1] - lut[a + 1]) * f;
            out[offset + 2] = lut[a + 2] + (lut[b + 2] - lut[a + 2]) * f;
            out[offset + 3] = lut[a + 3] + (lut[b + 3] - lut[a + 3]) * f;
        }

        private void sampleExact(double t, float[] out, int offset) {
            if (times.length == 1 || Double.isNaN(t) || t <= times[0]) {
                out[offset] = (float) rgba[0];
                out[offset + 1] = (float) rgba[1];
                out[offset + 2] = (float) rgba[2];
                out[offset + 3] = (float) rgba[3];
                return;
            }
            int last = times.length - 1;
            if (t >= times[last]) {
                int base = last * 4;
                out[offset] = (float) rgba[base];
                out[offset + 1] = (float) rgba[base + 1];
                out[offset + 2] = (float) rgba[base + 2];
                out[offset + 3] = (float) rgba[base + 3];
                return;
            }
            int hi = upperKey(times, t);
            double f = (t - times[hi - 1]) / (times[hi] - times[hi - 1]);
            int a = (hi - 1) * 4;
            for (int c = 0; c < 4; c++) {
                out[offset + c] = (float) mix(rgba[a + c], rgba[a + 4 + c], f);
            }
        }
    }
}
