package dev.runrender;

import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class StripLookupGrowthTest {
    private static RenderSnapshot snapshot(int ribbonCapacity) {
        return new RenderSnapshot(1, 1, 1, 1, ribbonCapacity, 64, 1, 16, 64);
    }

    private static void append(RenderSnapshot snap, int key, int points) {
        var a = snap.arcs();
        var r = snap.ribbons();
        int s = a.beginStrip(0, 0, key, 0, false, false, null, 0.5f);
        assertEquals(s, r.beginStrip(0, 0, key, false, null, false));
        for (int i = 0; i < points; i++) {
            a.appendNode(s, key, i, 0, 1, 1, 1, 1, 1);
            r.appendPoint(s, key, i, 0, 1, 1, 1, 1, 1);
        }
        a.discardStripIfShort(s);
        r.discardStripIfSinglePoint(s);
    }

    // A public lookup can still find the first copy, masking duplicate and stale buckets.
    private static void assertIndex(Object buffer, int strips, int load) throws ReflectiveOperationException {
        var lookup = buffer.getClass().getDeclaredField("stripLookup");
        var used = buffer.getClass().getDeclaredField("lookupLoad");
        lookup.setAccessible(true);
        used.setAccessible(true);
        int[] hits = new int[strips];
        int occupied = 0;
        for (int s : (int[]) lookup.get(buffer)) {
            if (s != -1) occupied++; // includes tombstones
            if (s < 0) continue;
            assertTrue(s < strips, "stale index " + s);
            hits[s]++;
        }
        for (int s = 0; s < strips; s++) assertEquals(1, hits[s], "buckets for strip " + s);
        assertEquals(load, occupied);
        assertEquals(occupied, used.getInt(buffer));
    }

    private static void check(RenderSnapshot snap, int strips, int load) {
        var a = snap.arcs();
        var r = snap.ribbons();
        assertEquals(strips, a.stripCount());
        assertEquals(strips, r.stripCount());
        for (int s = 0; s < strips; s++) {
            assertEquals(s, a.findMatchingStrip(0, 0, a.arcId(s), 0));
            assertEquals(s, r.findMatchingStrip(0, 0, r.stripSeq(s)));
        }
        assertAll(() -> assertIndex(a, strips, load), () -> assertIndex(r, strips, load));
    }

    @Test
    void interpolationAndCopyIndexEachStripOnceAcrossGrowth() {
        var source = snapshot(8);
        for (int i = 0; i < 32; i++) append(source, i, 2);
        var copy = snapshot(8);
        copy.copyFrom(source); // bulk rehash
        check(copy, 32, 32);
        copy.copyFrom(source); // ordinary rebuild
        check(copy, 32, 32);
        var out = snapshot(8);
        new FrameInterpolator().interpolate(copy, source, 0.5, out);
        check(out, 32, 32); // ribbons grow at 16 and 32, arcs at 32
        check(source, 32, 32);
    }

    @Test
    void discardAtGrowthLeavesOneTombstoneAndReusesSlotAcrossWrappedCollision() {
        var snap = snapshot(16);
        // With the other key fields zero, 579, 779, 979 and 1179 hash to the last bucket.
        append(snap, 579, 2);
        append(snap, 779, 2);
        for (int i = 0; i < 29; i++) append(snap, i, 2);
        append(snap, 979, 1);
        check(snap, 31, 32);
        append(snap, 1179, 2);
        check(snap, 32, 32);
        assertEquals(-1, snap.arcs().findMatchingStrip(0, 0, 979, 0));
        assertEquals(-1, snap.ribbons().findMatchingStrip(0, 0, 979));
        snap.clearAll();
        check(snap, 0, 0);
    }

    @Test
    void growthFromOnlyTombstonesIndexesJustTheIncomingStrip() {
        var snap = snapshot(16);
        // Distinct starting buckets in the 64-entry tables; discard every strip.
        for (int key : new int[]{0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 16, 17,
                19, 21, 22, 24, 29, 30, 31, 32, 33, 35, 38, 39, 41, 42, 43, 44}) {
            append(snap, key, 0);
        }
        check(snap, 0, 31);
        append(snap, 579, 2);
        check(snap, 1, 1);
    }
}
