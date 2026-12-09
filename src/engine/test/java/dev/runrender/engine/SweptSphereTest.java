package dev.runrender.engine;

import dev.runrender.engine.rules.SweptSphere;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class SweptSphereTest {
    @Test
    void catchesTheRoundedEdgeOutsideTheCenterRay() {
        double hit = SweptSphere.firstHit(0.8, 0.5, 2, 0, 0, 1, 0.5, 1, 0, 3, 2, 1, 4);
        assertEquals(1.0 - Math.sqrt(0.25 - 0.04), hit, 1e-6);
    }

    @Test
    void clearsAGapAtABoxCornerWhichWouldCatchAnInflatedCube() {
        double hit = SweptSphere.firstHit(-0.4, -0.4, -1, 0, 0, 3, 0.5, 0, 0, 0, 1, 1, 1);
        assertEquals(Double.POSITIVE_INFINITY, hit);
    }

    @Test
    void distinguishesSlidingContactFromAnInitialOverlap() {
        assertEquals(Double.POSITIVE_INFINITY,
                SweptSphere.firstHit(0.5, 1.5, -1, 0, 0, 3, 0.5, 0, 0, 0, 1, 1, 1));
        assertEquals(0.0, SweptSphere.firstHit(0.8, 0.5, 3.2, 0, 0, 1, 0.5, 1, 0, 3, 2, 1, 4));
    }
}
