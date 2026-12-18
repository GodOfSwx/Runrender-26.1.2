package dev.runrender.simulation;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class VortexRadiusTest {
    @Test
    void matchesOriginalHypotGroupingForAllPlanesAndTiltedAxes() {
        double[] edges = {0.0, -0.0, Double.MIN_VALUE, -Double.MIN_NORMAL, -1.0, 3.0,
                -Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN};
        for (double x : edges) for (double y : edges) for (double z : edges) assertRadius(x, y, z);
        var random = new SplittableRandom(90210);
        for (int i = 0; i < 8192; i++) {
            double x = Double.longBitsToDouble(random.nextLong());
            double y = Double.longBitsToDouble(random.nextLong());
            double z = Double.longBitsToDouble(random.nextLong());
            assertRadius(x, y, z);
            assertRadius(0.0, y, z);
            assertRadius(x, -0.0, z);
            assertRadius(x, y, 0.0);
        }
    }

    private static void assertRadius(double x, double y, double z) {
        long expected = Double.doubleToLongBits(Math.hypot(Math.hypot(x, y), z));
        assertEquals(expected, Double.doubleToLongBits(ParticleSimulator.vortexRadius(x, y, z)));
    }
}
