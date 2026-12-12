package dev.runrender.runtime.client;

import dev.runrender.presentation.TrailBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleTrailLodTest {
    @Test
    void originHasHysteresisAndZoomOrMissingProjectionRestoresFullDetail() {
        assertFalse(ParticleTrailLod.distant(false, 27 * 27, 1.43));
        assertTrue(ParticleTrailLod.distant(false, 28 * 28, 1.43));
        assertTrue(ParticleTrailLod.distant(true, 24 * 24, -1.43));
        assertFalse(ParticleTrailLod.distant(true, 23 * 23, 1.43));
        assertFalse(ParticleTrailLod.distant(true, 34 * 34, 3.73));
        assertFalse(ParticleTrailLod.distant(true, 34 * 34, Double.NaN));
        assertFalse(ParticleTrailLod.distant(true, Double.POSITIVE_INFINITY, 1.43));
    }

    @Test
    void eligibilityChecksMaterialAndEveryPointNotJustEmitter() {
        assertTrue(eligible(strip(0, 18, true, null, -1, "")));
        assertFalse(eligible(strip(0, 8, true, null, -1, "")));
        assertFalse(eligible(strip(0, 18, false, null, -1, "")));
        assertFalse(eligible(strip(0, 18, true, "test:stripe", -1, "")));
        for (String fault : new String[]{"near", "behind", "invalid", "wide"}) {
            assertFalse(eligible(strip(0, 18, true, null, 11, fault)), fault);
        }
        var strip = strip(0, 18, true, null, -1, "");
        assertFalse(ParticleTrailLod.eligible(strip, 0, 0, 0, -25.8, 0, 0, -1));
        assertFalse(ParticleTrailLod.eligible(strip, 0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void slidingTailAndInterpolatedHeadDoNotFlipInteriorMembership() {
        var original = strip(0, 18, true, null, -1, "");
        var shifted = strip(1, 18, true, null, -1, "");
        var head = strip(0, 18, true, null, 17, "turn");
        int omitted = 0;
        for (int k = 0; k < 18; k++) {
            boolean skip = skip(original, k);
            if (k < 2 || k >= 12) assertFalse(skip);
            if (k >= 3 && k < 12) assertEquals(skip, skip(shifted, k - 1));
            assertEquals(skip, ParticleTrailLod.skip(head, 0, k, .05, .01, 0));
            if (skip) {
                assertFalse(skip(original, k + 1));
                omitted++;
            }
        }
        assertTrue(omitted > 0);
    }

    @Test
    void cornersGapsNonlinearChangesAndEndOnViewsAreProtected() {
        var straight = strip(0, 18, true, null, -1, "");
        int k = 2;
        while (k < 12 && !skip(straight, k)) k++;
        assertTrue(k < 12);
        assertFalse(ParticleTrailLod.skip(straight, 0, k, -34, 0, -34));
        for (String feature : new String[]{"turn", "gap", "fade", "color", "taper"}) {
            assertFalse(skip(strip(0, 18, true, null, k, feature), k), feature);
        }
        assertFalse(skip(strip(0, 18, true, null, k + 2, "turn"), k));
    }

    private static boolean eligible(TrailBuffer b) {
        return ParticleTrailLod.eligible(b, 0, 0, 0, 0, 0, 0, -1);
    }

    private static boolean skip(TrailBuffer b, int k) {
        return ParticleTrailLod.skip(b, 0, k, 0, 0, 0);
    }

    private static TrailBuffer strip(int offset, int n, boolean additive, String texture, int changed, String feature) {
        var b = new TrailBuffer(1, n);
        int s = b.beginStrip(7, 2, 1, additive, texture);
        for (int i = 0; i < n; i++) {
            int p = i + offset;
            double y = 0, z = -34;
            float width = .04f, red = .1f, alpha = .4f + .02f * p;
            if (i == changed) {
                switch (feature) {
                    case "near" -> z = -20;
                    case "behind" -> z = 2;
                    case "invalid" -> z = Double.NaN;
                    case "wide" -> width = .09f;
                    case "turn" -> y = .1;
                    case "gap" -> alpha = 0;
                    case "fade" -> alpha = .2f;
                    case "color" -> red = .7f;
                    case "taper" -> width = .02f;
                }
            }
            b.appendPoint(s, p * .075, y, z, width, red, .8f, .9f, alpha);
        }
        return b;
    }
}
