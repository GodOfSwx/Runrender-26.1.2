package dev.runrender.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TerrainColumnSearchTest {
    private static TerrainColumnSearch.ColumnProbe floor(int blockY, double height) {
        return new TerrainColumnSearch.ColumnProbe() {
            @Override public int minY() { return -64; }
            @Override public int maxY() { return 320; }
            @Override public boolean isLoaded(int blockX, int blockZ) { return true; }

            @Override
            public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
                assertTrue(by >= minY() && by < maxY(), "terrain probe scanned beyond world bounds");
                return by == blockY ? height : Double.NaN;
            }
        };
    }

    @Test
    void fullBlockAtExactDropLimitWorksAtPositiveAndNegativeY() {
        for (int blockY : new int[]{9, -2, -64}) {
            var probe = floor(blockY, 1);
            int[] hit = {Integer.MIN_VALUE};
            double surface = blockY + 1;
            assertEquals(surface, TerrainColumnSearch.probeSurfaceY(probe, 0.5, surface + 1, 0.5, 0, 1, hit));
            assertEquals(blockY, hit[0]);
            assertEquals(surface, TerrainColumnSearch.probeSurfaceY(probe, 0.5, surface + 1, 0.5, 0, .99995, null));
            hit[0] = Integer.MIN_VALUE;
            assertTrue(Double.isNaN(TerrainColumnSearch.probeSurfaceY(probe, 0.5, surface + 1, 0.5, 0, .9998, hit)));
            assertEquals(Integer.MIN_VALUE, hit[0]);
        }
    }

    @Test
    void slabUnderReferenceCellStillRespectsDropLimit() {
        var probe = floor(10, 0.5);
        assertTrue(Double.isNaN(TerrainColumnSearch.probeSurfaceY(probe, 0.5, 10.54, 0.5, 0, .01, null)));
        assertEquals(10.5, TerrainColumnSearch.probeSurfaceY(probe, 0.5, 10.54, 0.5, 0, .04, null));
    }

    @Test
    void fullBlockCanBeReachedAtExactStepUpLimitWithoutReadingAboveWorld() {
        var probe = floor(319, 1);
        int[] hit = {Integer.MIN_VALUE};
        assertEquals(320.0, TerrainColumnSearch.probeSurfaceY(probe, 0.5, 319.25, 0.5, .75, 0, hit));
        assertEquals(319, hit[0]);
        assertTrue(Double.isNaN(TerrainColumnSearch.probeSurfaceY(probe, 0.5, 319.25, 0.5, .7498, 0, null)));
    }
}
