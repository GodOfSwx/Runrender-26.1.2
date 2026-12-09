package dev.runrender.runtime;

import dev.runrender.simulation.SurfaceContact;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BlockSurfaceSweepTest {
    @Test
    void thinWallKeepsNearestFaceAndReflectedRayCanLeave() {
        SurfaceContact hit = new SurfaceContact();
        hit.fraction = Double.POSITIVE_INFINITY;
        BlockSurfaceSweep.clipBox(0, 0.2, 0, 4, 0.2, 0, 2, 0, 0, 2.01, 1, 1, hit);
        assertEquals(0.5, hit.fraction);
        assertEquals(-1, hit.nx);
        assertFalse(hit.inside);
        BlockSurfaceSweep.clipBox(0, 0.2, 0, 4, 0.2, 0, 3, 0, 0, 4, 1, 1, hit);
        assertEquals(0.5, hit.fraction);
        hit.fraction = Double.POSITIVE_INFINITY;
        BlockSurfaceSweep.clipBox(2, 0.3, 0, -2, 0.1, 0, 2, 0, 0, 2.01, 1, 1, hit);
        assertEquals(Double.POSITIVE_INFINITY, hit.fraction);
    }

    @Test
    void distinguishesCeilingContactAtEndpointFromStartingInside() {
        SurfaceContact hit = new SurfaceContact();
        hit.fraction = Double.POSITIVE_INFINITY;
        BlockSurfaceSweep.clipBox(0.5, 0, 0.5, 0, 1, 0, 0, 1, 0, 1, 2, 1, hit);
        assertEquals(1, hit.fraction);
        assertEquals(-1, hit.ny);
        assertFalse(hit.inside);
        BlockSurfaceSweep.clipBox(0.5, 1.2, 0.5, 0, -1, 0, 0, 1, 0, 1, 2, 1, hit);
        assertEquals(0, hit.fraction);
        assertTrue(hit.inside);
    }
}
