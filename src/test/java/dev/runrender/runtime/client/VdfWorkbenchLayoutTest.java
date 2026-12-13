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
    void fullHdHasReadableIntegerScalingAndBalancedWings() {
        assertEquals(2, VdfWorkbenchLayout.uiScale(1920, 1080));
        assertEquals(1, VdfWorkbenchLayout.uiScale(960, 540));
        assertEquals(1, VdfWorkbenchLayout.uiScale(640, 360));
        for (int scale : new int[]{1, 2, 3, 4}) {
            int w = 1920 / scale, h = 1080 / scale;
            int factor = VdfWorkbenchLayout.uiScale(w, h);
            var l = VdfWorkbenchLayout.compute(w / factor, h / factor);
            assertEquals(w, (2 * l.scrubberX() + l.scrubberTrackWidth()) * factor);
            assertEquals(h, (l.dockY() + l.dockHeight() + l.dockX()) * factor);
            assertTrue(l.readoutWidth() >= 120);
            assertTrue(l.scrubberTrackWidth() > l.dockWidth() * .65);
            assertEquals(l.dockX() + l.dockWidth(), l.vdfX() + l.vdfWidth());
        }
    }

    @Test
    void libraryShrinksToTheCatalogWithoutMovingOtherTools() {
        var full = VdfWorkbenchLayout.compute(960, 540, 100);
        var five = VdfWorkbenchLayout.compute(960, 540, 5);
        var empty = VdfWorkbenchLayout.compute(960, 540, 0);
        assertEquals(5, five.rows());
        assertEquals(3, empty.rows());
        assertTrue(full.vdfY() < five.vdfY() && five.vdfY() < empty.vdfY());
        for (var panel : new VdfWorkbenchLayout[]{five, empty}) {
            assertEquals(full.vdfY() + full.vdfHeight(), panel.vdfY() + panel.vdfHeight());
            assertEquals(full.popY(), panel.popY());
            assertEquals(full.paramY(), panel.paramY());
            assertEquals(full.scrubberX(), panel.scrubberX());
        }
    }

    @Test
    void hiddenOrCollapsedLibraryDoesNotConsumePointerOrWheel() {
        for (int w : new int[]{240, 320, 427, 640, 960, 1920}) {
            var l = VdfWorkbenchLayout.compute(w, 240);
            int x = l.vdfInnerX() + l.vdfInnerWidth() - 4;
            int y = l.listTop() + l.rows() * VdfWorkbenchLayout.ROW_HEIGHT - 1;
            int offset = 17 - l.rows();
            assertTrue(l.scrollsListAt(x, y, true));
            assertEquals(16, l.rowIndexAt(x, y, true, offset, 17));
            assertEquals(-1, l.rowIndexAt(x, y + 1, true, offset, 20));
            assertEquals(-1, l.rowIndexAt(x, y, false, offset, 17));
            assertFalse(l.scrollsListAt(x, y, false));
            assertFalse(l.scrollsListAt(x, l.searchY(), true));
            assertFalse(l.scrollsListAt(x, l.dockY(), true));
        }
    }

    @Test
    void narrowDrawerFitsSearchReloadAndFiveFiltersEvenWithWideFonts() {
        var l = VdfWorkbenchLayout.compute(240, 180);
        assertTrue(l.searchWidth() >= 100);
        assertTrue(l.searchX() + l.searchWidth() < l.reloadBtnX());
        assertTrue(l.reloadBtnX() + 25 <= l.vdfInnerX() + l.vdfInnerWidth());
        int width = 0;
        for (int i = 0; i < 5; i++) {
            int chip = l.chipWidth(i, 5, 44, 220);
            assertTrue(chip >= 20);
            width += chip;
        }
        assertEquals(l.vdfInnerWidth(), width + 8);
    }

    @Test
    void narrowAndWideWindowsKeepAllThreePanelsAboveTheSameCorner() {
        for (int w = 240; w <= 1000; w++) {
            for (int h = 180; h <= 540; h++) {
                var l = VdfWorkbenchLayout.compute(w, h);
                int bottom = l.vdfY() + l.vdfHeight();
                assertTrue(l.popX() == l.vdfX() && l.popWidth() == l.vdfWidth()
                        && l.vdfX() >= 0 && l.vdfX() + l.vdfWidth() == l.dockX() + l.dockWidth()
                        && l.dockX() + l.dockWidth() <= w, l::toString);
                assertTrue(l.popY() >= 0 && l.vdfY() >= 0 && l.paramY() >= 0
                        && l.popY() + l.popHeight() == bottom && l.paramY() + l.paramHeight() == bottom
                        && bottom + 4 <= l.dockY() && l.dockY() + l.dockHeight() <= h, l::toString);
                assertTrue(l.rows() >= 3 && l.listTop() + l.rows() * VdfWorkbenchLayout.ROW_HEIGHT <= bottom, l::toString);
                assertTrue(l.popHalfWidth() >= 64 && l.followRowY() + l.popButtonHeight() < l.pointRowY()
                        && l.pointRowY() + l.popButtonHeight() < l.popAxisTop(), l::toString);
                assertTrue(l.sliderWidth() >= 76 && l.popAxisHeight() >= 13 && l.popAxisHeight() < l.popAxisStride()
                        && l.popAxisTop() + 3 * l.popAxisStride() + l.popAxisHeight() < bottom, l::toString);
                assertTrue(l.paramButtonHeight() >= 14 && l.paramRow(2) + l.paramButtonHeight() < l.paramStatusY()
                        && l.paramStatusY() + 9 < l.paramRow(3) && l.paramRow(5) + l.paramButtonHeight() < bottom, l::toString);
            }
        }
    }

    @Test
    void endOfTrackNeverCapturesClicksOnTransportLockOrToolButtons() {
        for (int width = 240; width <= 1920; width++) {
            for (int height : new int[]{180, 202, 220, 240, 360, 540, 1080}) {
                var l = VdfWorkbenchLayout.compute(width, height);
                int start = l.scrubberX(), end = start + l.scrubberTrackWidth();
                assertEquals(width, start + end);
                assertTrue(l.leftX() + l.wingWidth() + 4 <= start && end + 4 <= l.rightX());
                assertEquals(l.rightX() + l.wingWidth(), width - l.leftX());
                assertEquals(l.leftX() + l.wingWidth(), l.lastX() + l.stepWidth());
                assertTrue(l.stepWidth() >= 14 && l.middleWidth() >= 14);
                assertTrue(l.buttonY(0) > l.dockY() && l.buttonY(2) + l.buttonHeight() < l.dockY() + l.dockHeight());
                assertTrue(l.phasesMaxWidth() >= 98 && l.phasesX() + l.phasesMaxWidth() < l.lockBtnX());
                assertTrue(l.lockBtnX() + l.lockBtnWidth() <= end - l.readoutWidth());
                assertTrue(l.scrubberAt(start, l.row2Y()) && l.scrubberAt(end, l.row2Y()));
                assertFalse(l.scrubberAt(l.lockBtnX(), l.row1Y() + 17));
                assertFalse(l.scrubberAt(l.lastX() + l.stepWidth(), l.row2Y()));
                assertFalse(l.scrubberAt(l.rightX(), l.row2Y()));
            }
        }
    }
}
