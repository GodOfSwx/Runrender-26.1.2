package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class VdfWorkbenchLayoutTest {
    @Test
    void unicodeDockKeepsAllThreeAuroraPhasesAndAllPhasesButtonTogether() {
        var layout = VdfWorkbenchLayout.compute(240, 180);
        var row = layout.phaseRow(4, 0);
        assertEquals(0, row.first());
        assertEquals(4, row.end());
        assertEquals(-1, row.next());
        assertTrue(row.buttonWidth() >= 22);
        assertTrue(4 * row.buttonWidth() + 6 <= layout.phasesMaxWidth());

        // Entering loom adds the unspool signal. Bloom must still be one click away.
        var loom = layout.phaseRow(5, 2);
        assertEquals(0, loom.first());
        assertEquals(5, loom.end());
        assertEquals(-1, loom.next());
        assertTrue(loom.buttonWidth() >= 18);
        assertTrue(5 * loom.buttonWidth() + 8 <= layout.phasesMaxWidth());
    }

    @Test
    void phaseAndSignalPagesFitAndCycleThroughEveryEntryIncludingShortcutTargets() {
        for (int width : new int[]{240, 256, 320, 427, 640, 1920}) {
            var layout = VdfWorkbenchLayout.compute(width, 180);
            for (int count = 1; count <= 64; count++) {
                int first = 0;
                while (first < count) {
                    var row = layout.phaseRow(count, first);
                    assertEquals(first, row.first());
                    assertTrue(first < row.end() && row.end() <= count);
                    int buttons = row.end() - first + (row.next() < 0 ? 0 : 1);
                    assertTrue(buttons * (row.buttonWidth() + 2) - 2 <= layout.phasesMaxWidth());
                    for (int i = first; i < row.end(); i++) assertEquals(row, layout.phaseRow(count, i));
                    assertEquals(row.end() < count ? row.end() : (first == 0 ? -1 : 0), row.next());
                    first = row.end();
                }
            }
        }
    }

    @Test
    void minimumLogicalGuiKeepsEverySliderBesideTheList() {
        var l = VdfWorkbenchLayout.compute(320, 240);
        assertTrue(l.popX() + l.popWidth() + 6 <= l.vdfX(), () -> "XYZ covers the drawer: " + l);
        assertTrue(l.sliderWidth() >= 72);
        assertTrue(l.searchWidth() - l.paramsButtonWidth() - 3 >= 78);
    }

    @Test
    void shortWindowLeavesRoomAboveTheDockEvenForYaw() {
        var l = VdfWorkbenchLayout.compute(360, 202);
        assertTrue(l.popY() + l.popHeight() + 4 <= l.dockY(), () -> "XYZ covers the dock: " + l);
        assertTrue(l.popAxisTop() + 3 * l.popAxisStride() + l.popAxisHeight() < l.popY() + l.popHeight());
    }

    @Test
    void unicodeScaleCanProduceAWindowNarrowerThanTheUsualMinimum() {
        var l = VdfWorkbenchLayout.compute(240, 180);
        assertTrue(l.dockX() + l.dockWidth() <= l.screenWidth(), () -> "XYZ toggle offscreen: " + l);
        assertTrue(l.scrubberX() + l.scrubberTrackWidth() + 3 < l.markerBtnX());
        assertTrue(l.statusPillX() + l.statusPillMaxWidth() < l.vdfX());
    }

    @Test
    void standardAndWideLayoutsRetainOriginalPanelPositions() {
        assertEquals(new VdfWorkbenchLayout(427, 240, 243, 8, 176, 124, 8, 174, 411, 58, 8, 34, 229, 136),
                VdfWorkbenchLayout.compute(427, 240));
        assertEquals(new VdfWorkbenchLayout(640, 360, 419, 8, 213, 166, 8, 294, 624, 58, 181, 154, 232, 136),
                VdfWorkbenchLayout.compute(640, 360));
        assertEquals(new VdfWorkbenchLayout(1920, 1080, 1674, 8, 238, 286, 380, 1014, 1160, 58, 1674, 874, 238, 136),
                VdfWorkbenchLayout.compute(1920, 1080));
    }

    @Test
    void onePanelModeDoesNotRoutePointerOrWheelToTheHiddenDrawer() {
        var l = VdfWorkbenchLayout.compute(240, 180);
        int x = l.vdfInnerX() + 15;
        int y = l.listTop() + 2;
        for (boolean xyz : new boolean[]{false, true, false}) {
            assertEquals(!xyz, l.drawerVisible(xyz));
            assertEquals(!xyz, l.scrollsListAt(x, y, xyz));
            assertEquals(xyz ? -1 : 4, l.rowIndexAt(x, y, xyz, 4, 16));
        }
        assertTrue(VdfWorkbenchLayout.compute(320, 180).drawerVisible(true));
        assertTrue(VdfWorkbenchLayout.compute(240, 540).drawerVisible(true));
    }

    @Test
    void compactDrawerKeepsThePinListScrollAndScrubberReachable() {
        var l = VdfWorkbenchLayout.compute(320, 240);
        int x = l.vdfInnerX() + l.vdfInnerWidth() - 10;
        int last = l.listTop() + l.rows() * VdfWorkbenchLayout.ROW_HEIGHT - 1;
        assertEquals(16, l.rowIndexAt(x, last, true, 17 - l.rows(), 17));
        assertEquals(-1, l.rowIndexAt(x, last + 1, true, 0, 20));
        assertTrue(l.scrollsListAt(x, last, true));
        assertFalse(l.scrollsListAt(l.sliderX(), l.popAxisTop(), true));
        assertTrue(l.scrubberAt(l.scrubberX(), l.row2Y()));
        assertTrue(l.scrubberAt(l.scrubberX() + l.scrubberTrackWidth(), l.row2Y()));
        assertFalse(l.scrubberAt(l.markerBtnX(), l.row2Y()));
        assertFalse(l.timeFits(60));
        assertTrue(VdfWorkbenchLayout.compute(640, 360).timeFits(60));
        int width = 0;
        for (int i = 0; i < 5; i++) {
            int chip = l.chipWidth(i, 5, 44, 220);
            assertTrue(chip >= 20);
            width += chip;
        }
        assertEquals(l.vdfInnerWidth(), width + 8);
    }

    @Test
    void compactRangeAndScaleTransitionsKeepWidgetsInsideVisiblePanels() {
        for (int w = 240; w <= 640; w++) {
            for (int h = 180; h <= 540; h++) {
                var l = VdfWorkbenchLayout.compute(w, h);
                assertTrue(l.popX() >= 0 && l.popX() + l.popWidth() <= w
                        && l.vdfX() >= 0 && l.vdfX() + l.vdfWidth() <= w
                        && l.dockX() >= 0 && l.dockX() + l.dockWidth() <= w, l::toString);
                assertTrue(!l.drawerVisible(true) || l.popX() + l.popWidth() + 6 <= l.vdfX()
                        || l.vdfY() + l.vdfHeight() + 6 <= l.popY(), l::toString);
                assertTrue(l.statusPillX() + l.statusPillMaxWidth() < l.vdfX()
                        && l.statusPillY() + l.statusPillHeight() < l.popY(), l::toString);
                assertTrue(l.vdfY() + l.vdfHeight() < l.dockY() && l.popY() + l.popHeight() < l.dockY()
                        && l.dockY() + l.dockHeight() <= h, l::toString);
                assertTrue(l.rows() >= 3 && l.listTop() + l.rows() * VdfWorkbenchLayout.ROW_HEIGHT
                        <= l.vdfY() + l.vdfHeight(), l::toString);
                assertTrue(l.popHalfWidth() >= 64 && l.followRowY() + l.popButtonHeight() < l.pointRowY()
                        && l.pointRowY() + l.popButtonHeight() < l.popAxisTop(), l::toString);
                assertTrue(l.sliderWidth() >= 76 && l.popAxisHeight() >= 13 && l.popAxisHeight() < l.popAxisStride()
                        && l.popAxisTop() + 3 * l.popAxisStride() + l.popAxisHeight() < l.popY() + l.popHeight(), l::toString);
                assertTrue(l.scrubberTrackWidth() >= 20 && l.scrubberX() + l.scrubberTrackWidth() + 3 < l.markerBtnX()
                        && l.transformBtnX() + l.transformBtnWidth() <= w
                        && l.row2Y() + l.controlHeight() <= l.dockY() + l.dockHeight(), l::toString);
            }
        }
    }
}
