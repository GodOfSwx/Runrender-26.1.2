package dev.runrender.model;

import java.util.Arrays;

/** Immutable piecewise-linear keyframes over normalized [0, 1] lifetime/progress with O(1) baked LUT sampling. */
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
    private static final int LUT_SEGMENTS = 64;

    private final double[] times;
    private final double[] values;
    private final double[] lut;

    public Curve(double[] times, double[] values) {
        if (times == null || values == null || times.length == 0 || times.length != values.length) {
            throw new VdfException("MODEL_CURVE", "curve", "Curve requires matching non-empty times and values");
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
            prev = t;
        }
        this.times = Arrays.copyOf(times, times.length);
        this.values = Arrays.copyOf(values, values.length);
        if (this.times.length == 1) {
            this.lut = null;
        } else {
            this.lut = new double[LUT_SEGMENTS + 1];
            for (int i = 0; i <= LUT_SEGMENTS; i++) {
                this.lut[i] = sampleExact(i / (double) LUT_SEGMENTS);
            }
        }
    }

    public static Curve constant(double v) {
        return new Curve(new double[]{0.0}, new double[]{v});
    }

    public boolean isConstant() { return times.length == 1; }
    public int pointCount() { return times.length; }

    /** Checks every authored keyframe, even one narrower than a baked LUT interval. */
    boolean valuesInRange(double min, double max) {
        for (double value : values) {
            if (value < min || value > max) return false;
        }
        return true;
    }

    public double sample(double t) {
        if (lut == null || Double.isNaN(t)) return values[0];
        if (t <= 0.0) return lut[0];
        if (t >= 1.0) return lut[LUT_SEGMENTS];
        double scaled = t * LUT_SEGMENTS;
        int idx = (int) scaled;
        if (idx >= LUT_SEGMENTS) return lut[LUT_SEGMENTS];
        double frac = scaled - idx;
        return lut[idx] + (lut[idx + 1] - lut[idx]) * frac;
    }

    private double sampleExact(double t) {
        if (times.length == 1 || Double.isNaN(t) || t <= times[0]) return values[0];
        int last = times.length - 1;
        if (t >= times[last]) return values[last];
        for (int i = 0; i < last; i++) {
            double t0 = times[i], t1 = times[i + 1];
            if (t <= t1) {
                double span = t1 - t0;
                double frac = span < 1e-12 ? 0.0 : (t - t0) / span;
                return values[i] + (values[i + 1] - values[i]) * frac;
            }
        }
        return values[last];
    }

    /** Four-channel piecewise-linear RGBA color curve over [0, 1] with O(1) baked LUT sampling. */
    public static final class ColorCurve {
        public static final ColorCurve WHITE = new ColorCurve(
                new double[]{0.0}, new double[]{1, 1, 1, 1});

        private final double[] times;
        private final double[] rgba;
        private final float[] lut;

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
            for (int i = 0; i < last; i++) {
                double t0 = times[i], t1 = times[i + 1];
                if (t <= t1) {
                    double span = t1 - t0;
                    double f = span < 1e-12 ? 0.0 : (t - t0) / span;
                    int a = i * 4, b = (i + 1) * 4;
                    out[offset]     = (float) (rgba[a] + (rgba[b] - rgba[a]) * f);
                    out[offset + 1] = (float) (rgba[a + 1] + (rgba[b + 1] - rgba[a + 1]) * f);
                    out[offset + 2] = (float) (rgba[a + 2] + (rgba[b + 2] - rgba[a + 2]) * f);
                    out[offset + 3] = (float) (rgba[a + 3] + (rgba[b + 3] - rgba[a + 3]) * f);
                    return;
                }
            }
        }
    }
}
