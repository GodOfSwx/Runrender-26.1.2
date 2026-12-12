package dev.runrender;

import dev.runrender.model.Curve;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CurveKeyframeTest {
    @Test
    void samplesEachPeakAndItsFlanksInsideASingleLookupInterval() {
        double[] times = {0, 0.5, 0.505, 0.51, 1};
        var curve = new Curve(times, new double[]{0, 0, 1, 0, 0});
        var colors = new Curve.ColorCurve(times, new double[]{
                0,0,0,0, 0,0,0,0, 1,0.5,0.25,1, 0,0,0,0, 0,0,0,0});
        float[] rgba = new float[6];
        for (double t : new double[]{0.5, 0.5025, Math.nextDown(0.505), 0.505, Math.nextUp(0.505), 0.5075, 0.51}) {
            double expected = 1 - Math.abs(t - 0.505) / 0.005;
            assertEquals(expected, curve.sample(t), 1e-12);
            colors.sample(t, rgba, 1);
            float f = (float) expected;
            assertArrayEquals(new float[]{0, f, f / 2, f / 4, f, 0}, rgba, 1e-6f);
        }
    }

    @Test
    void keepsStepEdgesAdjacentDoublesAndClampedEndpoints() {
        var step = new Curve(new double[]{0, 0.5, 0.5, 1}, new double[]{1, 1, 3, 3});
        assertEquals(1, step.sample(0.5));
        assertEquals(3, step.sample(Math.nextUp(0.5)));
        double t = 0.993;
        var needle = new Curve(new double[]{t, Math.nextUp(t), Math.nextUp(Math.nextUp(t))}, new double[]{0, 9, 0});
        assertEquals(9, needle.sample(Math.nextUp(t)));
        assertEquals(0, needle.sample(-1));
        assertEquals(0, needle.sample(2));
    }

    @Test
    void finiteOppositeEndpointsStillHaveAFiniteMidpoint() {
        var curve = new Curve(new double[]{0, 1}, new double[]{-1e308, 1e308});
        assertEquals(0, curve.sample(0.5));
        assertEquals(5e307, curve.sample(0.75), 1e293);
    }
}
