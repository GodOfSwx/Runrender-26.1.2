package dev.runrender.presentation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TrailRangeInterpolationTest {
    @Test
    void retainedRangesKeepAllChannelsAcrossExpiryWrapAndPartialTips() {
        var prev = snapshot(80, 0);
        var curr = snapshot(82, 32);
        var out = new RenderSnapshot(1, 1, 1, 1, 1, 1, 1);
        var trails = out.trails();
        // Reuse a timed destination and force point-buffer growth across both strips.
        trails.beginSnapshot(7);
        int old = trails.beginStrip(91, 1, 1, false, null);
        trails.appendPoint(old, 1, 2, 3, 4, 0, 0, 0, 1);

        // Row 1 expired, row 2 was displaced only by capacity, rows 81 and 82 are new.
        var interpolator = new FrameInterpolator();
        for (double t : new double[]{0, 0.25, 0.75, 1}) {
            interpolator.interpolate(prev, curr, t, out);
            int length = t == 0 ? 79 : 80;
            int first = t < 0.5 ? 2 : 3;
            assertEquals(2, trails.stripCount());
            assertEquals(length * 2, trails.pointCount());
            assertTrue(Double.isNaN(trails.snapshotTime()));
            assertEquals(-1, trails.findMatchingStrip(91, 1, 1));
            for (int s = 0; s < 2; s++) {
                assertEquals(s, trails.findMatchingStrip(s, 3, 4));
                assertEquals(s * length, trails.stripStart(s));
                assertEquals(length, trails.stripLength(s));
                for (int k = 0; k < length; k++) {
                    int p = s * length + k;
                    double birth = k == length - 1 ? 80 + 2 * t : first + k;
                    // The first moving tip blends previous and current style, unlike interior rows.
                    double style = birth + (t == 0 || birth == 2 ? 0 : birth == 80.5 ? 16 : 32);
                    assertEquals(birth + 100 * s, trails.x(p));
                    assertEquals(-birth, trails.y(p));
                    assertEquals(3 * birth, trails.z(p));
                    assertEquals((float) style / 256, trails.width(p));
                    assertEquals((float) style / 128, trails.r(p));
                    assertEquals((float) style / 512, trails.g(p));
                    assertEquals((float) style / 1024, trails.b(p));
                    assertEquals(1 - (float) style / 256, trails.a(p));
                    assertTrue(Double.isNaN(trails.born(p)));
                }
            }
        }
    }

    private static RenderSnapshot snapshot(int time, int tint) {
        var snap = RenderSnapshot.createDefault();
        var trails = snap.trails();
        trails.beginSnapshot(time);
        for (int s = 0; s < 2; s++) {
            int strip = trails.beginStrip(s, 3, 4, true, null, 1);
            for (int birth = time - 79; birth <= time; birth++) {
                float style = birth + tint;
                trails.appendPoint(strip, birth + 100 * s, -birth, 3 * birth,
                        style / 256, style / 128, style / 512, style / 1024, 1 - style / 256, birth);
            }
        }
        return snap;
    }
}
