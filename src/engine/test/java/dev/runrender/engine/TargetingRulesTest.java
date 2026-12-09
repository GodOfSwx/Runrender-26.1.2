package dev.runrender.engine;

import dev.runrender.engine.rules.TargetingRules;
import dev.runrender.engine.rules.TelegraphMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TargetingRulesTest {
    @Test
    void acquisitionPrefersTheReticleAndRejectsOutsideTheConeOrRange() {
        assertEquals(16.0, TargetingRules.selectRange(4));
        assertEquals(40.0, TargetingRules.selectRange(80));
        assertEquals(30.0, TargetingRules.keepRange(24));
        double centered = TargetingRules.scoreCandidate(0, 0, 12, 0, 0, 1, 16);
        double offCenter = TargetingRules.scoreCandidate(2, 0, 5, 0, 0, 1, 16);
        assertEquals(0, centered);
        assertTrue(offCenter > centered);
        assertEquals(-1, TargetingRules.scoreCandidate(7, 0, 5, 0, 0, 1, 16));
        assertEquals(-1, TargetingRules.scoreCandidate(0, 0, 17, 0, 0, 1, 16));
        assertFalse(TargetingRules.shouldDropLock(20 * 20, 20, 15));
        assertTrue(TargetingRules.shouldDropLock(20 * 20, 20, 16));
        assertTrue(TargetingRules.shouldDropLock(20 * 20 + 1, 20, 0));
        double[] aim = new double[3];
        assertTrue(TargetingRules.computeAimDirection(3, 4, 0, aim));
        assertArrayEquals(new double[]{0.6, 0.8, 0}, aim, 1e-12);
        assertFalse(TargetingRules.computeAimDirection(0, 0, 0, aim));
    }

    @Test
    void beamStopsBeforeTheMuzzleAndHandlesSubBlockRanges() {
        assertEquals(0.0, TelegraphMath.clampBeamLength(0.4, 1.4, 12));
        assertEquals(0.0, TelegraphMath.clampBeamLength(1.4, 1.4, 12));
        assertEquals(2.5, TelegraphMath.clampBeamLength(4, 1.5, 12));
        assertEquals(0.2, TelegraphMath.clampBeamLength(Double.POSITIVE_INFINITY, 1.5, 0.2));
    }

    @Test
    void nominalFootprintSamplesItsEdgesAndCenterline() {
        double[] points = new double[10];
        TelegraphMath.sampleHorizontalArc(2, 3, 0, 1, 4, 45, 4, points);
        assertEquals(2 - Math.sqrt(8), points[0], 1e-12);
        assertEquals(3 + Math.sqrt(8), points[1], 1e-12);
        assertEquals(2, points[4], 1e-12);
        assertEquals(7, points[5], 1e-12);
        assertEquals(2 + Math.sqrt(8), points[8], 1e-12);
        TelegraphMath.sampleHorizontalCircle(2, 3, 4, 4, points);
        for (int i = 0; i < points.length; i += 2) {
            assertEquals(4, Math.hypot(points[i] - 2, points[i + 1] - 3), 1e-12);
        }
        assertEquals(points[0], points[8], 1e-12);
        assertEquals(points[1], points[9], 1e-12);
    }
}
