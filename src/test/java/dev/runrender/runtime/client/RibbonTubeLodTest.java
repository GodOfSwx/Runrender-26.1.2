package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonTubeLodTest {
    private final double[] strip = new double[7 * 7];
    private final int[] colors = new int[7];
    private final double[] distances = new double[7];

    RibbonTubeLodTest() {
        Arrays.fill(colors, 0xDD88CCFF);
        for (int i = 0; i < 7; i++) {
            distances[i] = strip[7 * i] = .04 * i;
            strip[7 * i + 2] = -34;
            strip[7 * i + 3] = .08;
        }
    }

    @Test
    void rejectMissingMidpointsWideOrNearRingsAndBehindCamera() {
        assertTrue(RibbonTubeLod.eligible(strip, 7, 4, 0, 0, -1));
        assertFalse(RibbonTubeLod.eligible(strip, 6, 4, 0, 0, -1));
        assertFalse(RibbonTubeLod.eligible(strip, 7, 4, 0, 0, 1));
        strip[3] = .25;
        assertFalse(RibbonTubeLod.eligible(strip, 7, 4, 0, 0, -1));
        strip[3] = .08;
        strip[6 * 7 + 2] = -8.2;
        assertFalse(RibbonTubeLod.eligible(strip, 7, 4, 0, 0, -1));
    }

    @Test
    void rejectTurnsIncludingNeighboringBendsAndReversals() {
        assertTrue(redundant());
        strip[3 * 7 + 1] = .003;
        assertFalse(redundant());
        strip[3 * 7 + 1] = 0;
        strip[5 * 7 + 1] = .01;
        assertFalse(redundant());
        strip[5 * 7 + 1] = 0;
        strip[5 * 7] = .12;
        assertFalse(redundant());
    }

    @Test
    void preserveTaperAlphaGapsPigmentChangesAndNonlinearOrFastUvs() {
        strip[3 * 7 + 3] = .083;
        assertFalse(redundant());
        strip[3 * 7 + 3] = .08;
        colors[3] = 0x0088CCFF;
        assertFalse(redundant());
        colors[3] = 0xDDF0CCFF;
        assertFalse(redundant());
        colors[3] = colors[2];
        assertTrue(redundant());
        assertFalse(RibbonTubeLod.redundant(3, strip, colors, distances, 10, 1));
        assertFalse(RibbonTubeLod.redundant(3, strip, colors, distances, 1, .1f));
        distances[3] += .02;
        assertFalse(redundant());
    }

    private boolean redundant() {
        return RibbonTubeLod.redundant(3, strip, colors, distances, 1, 1);
    }
}
