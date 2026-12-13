package dev.runrender.runtime.client;

/**
 * Exact compact Workbench geometry matching the user-approved half-height top-right VDF drawer,
 * slim 58px bottom control dock, top-left status pill, and floating XYZ Transform popover.
 */
record VdfWorkbenchLayout(
        int screenWidth, int screenHeight,
        int vdfX, int vdfY, int vdfWidth, int vdfHeight,
        int dockX, int dockY, int dockWidth, int dockHeight,
        int popX, int popY, int popWidth, int popHeight
) {
    static final int ROW_HEIGHT = 16;
    static final int MARGIN = 8;
    // Minecraft normally keeps at least 320x240 logical pixels. Unicode scaling can round up
    // to another scale step, e.g. 960x720 / 4 = 240x180. Keep controls usable down to that size.
    private static final int SIDE_BY_SIDE_WIDTH = 320;

    static VdfWorkbenchLayout compute(int screenWidth, int screenHeight) {
        int m = MARGIN;
        int dockH = screenHeight < 200 ? 50 : 58;
        int dockY = Math.max(m, screenHeight - dockH - (dockH == 50 ? 2 : m));
        int dockW = Math.min(screenWidth, Math.min(1160, Math.max(320, screenWidth - m * 2)));
        int dockX = Math.max(0, (screenWidth - dockW) / 2);

        int vdfY = m;
        int maxAboveDock = Math.max(112, dockY - vdfY - 6);
        int vdfH = Math.min(maxAboveDock, Math.clamp((int) Math.round(screenHeight * 0.46), 124, 286));
        int popH = Math.clamp(dockY - 4 - (m + 20 + 4), 106, 136);
        int popY = Math.max(m, dockY - popH - 4);
        boolean sideBySide = popY < vdfY + vdfH + 6 && screenWidth >= SIDE_BY_SIDE_WIDTH;

        int vdfW = Math.min(238, Math.max(176, screenWidth / 3));
        // Budget the two widths together: at 320px this leaves 150px for the drawer and
        // 148px for XYZ, including a 76px slider. Never impose a second, overlapping minimum.
        if (sideBySide) vdfW = Math.min(vdfW, screenWidth - 2 * m - 6 - 148);
        int vdfX = Math.max(m, screenWidth - vdfW - m);
        int popRight = sideBySide ? vdfX - 6 : screenWidth - m;
        int popW = Math.min(Math.max(vdfW, 232), popRight - m);
        int popX = popRight - popW;

        return new VdfWorkbenchLayout(
                screenWidth, screenHeight,
                vdfX, vdfY, vdfW, vdfH,
                dockX, dockY, dockW, dockH,
                popX, popY, popW, popH
        );
    }

    boolean drawerVisible(boolean xyzOpen) {
        return !xyzOpen || screenWidth >= SIDE_BY_SIDE_WIDTH || popY >= vdfY + vdfHeight + 6;
    }

    boolean scrollsListAt(double mx, double my, boolean xyzOpen) {
        return drawerVisible(xyzOpen) && mx >= vdfX && mx < vdfX + vdfWidth
                && my >= listTop() && my < vdfY + vdfHeight;
    }

    int rowIndexAt(double mx, double my, boolean xyzOpen, int offset, int count) {
        if (!scrollsListAt(mx, my, xyzOpen) || mx < vdfInnerX() || mx >= vdfInnerX() + vdfInnerWidth() - 6) return -1;
        int row = (int) ((my - listTop()) / ROW_HEIGHT);
        int index = offset + row;
        return row < rows() && index >= 0 && index < count ? index : -1;
    }

    int vdfInnerX() { return vdfX + 8; }
    int vdfInnerWidth() { return Math.max(0, vdfWidth - 16); }
    int instantBtnX() { return vdfX + vdfWidth - 8 - 64; }
    int instantBtnY() { return vdfY + 3; }
    int instantBtnWidth() { return 64; }
    int searchX() { return vdfInnerX(); }
    int searchY() { return vdfY + 21; }
    int searchWidth() { return vdfInnerWidth(); }
    int searchHeight() { return 15; }
    int paramsButtonWidth() { return 49; }
    int paramsButtonX() { return searchX() + searchWidth() - paramsButtonWidth(); }
    int chipY() { return vdfY + 39; }
    int chipHeight() { return 14; }
    int chipWidth(int index, int count, int textWidth, int allTextWidth) {
        int budget = vdfInnerWidth() - (count - 1) * 2;
        // Wide fonts must not squeeze the last filter to a negative width.
        if (allTextWidth > budget) return budget * (index + 1) / count - budget * index / count;
        int spare = budget - allTextWidth;
        return textWidth + spare * (index + 1) / count - spare * index / count;
    }
    int listTop() { return vdfY + 56; }
    int rows() { return Math.max(1, (vdfY + vdfHeight - 6 - listTop()) / ROW_HEIGHT); }

    int row1Y() { return dockY + (dockHeight == 50 ? 4 : 6); }
    int row2Y() { return dockY + (dockHeight == 50 ? 26 : 31); }
    int controlHeight() { return 20; }
    int phasesX() { return dockX + 8; }

    int stackBtnWidth() { return 42; }
    int lockBtnWidth() { return 38; }
    int loopBtnWidth() { return 32; }
    int rightRow1Reserved() { return stackBtnWidth() + lockBtnWidth() + loopBtnWidth() + 14; }
    int phasesMaxWidth() { return Math.max(60, dockWidth - 16 - rightRow1Reserved()); }

    // The last slot cycles through pages only when compact buttons no longer fit.
    record PhaseRow(int first, int end, int buttonWidth, int next) {}

    PhaseRow phaseRow(int count, int selected) {
        int slots = Math.min(count, (phasesMaxWidth() + 2) / 24); // 22px button + 2px gap
        int perPage = count > slots ? slots - 1 : slots;
        int first = selected / perPage * perPage;
        int end = Math.min(first + perPage, count);
        int next = count == slots ? -1 : (end == count ? 0 : end);
        return new PhaseRow(first, end, (phasesMaxWidth() + 2) / slots - 2, next);
    }
    int loopBtnX() { return dockX + dockWidth - 8 - loopBtnWidth(); }
    int lockBtnX() { return loopBtnX() - lockBtnWidth() - 2; }
    int stackBtnX() { return lockBtnX() - stackBtnWidth() - 2; }

    boolean compactTransport() { return dockWidth < 306; }
    int playBtnX() { return dockX + 8; }
    int playBtnWidth() { return compactTransport() ? 24 : 52; }
    int stepBackBtnX() { return playBtnX() + playBtnWidth() + 2; }
    int stepBtnWidth() { return compactTransport() ? 20 : 24; }
    int stepFwdBtnX() { return stepBackBtnX() + stepBtnWidth() + 2; }
    int restartBtnX() { return stepFwdBtnX() + stepBtnWidth() + 2; }
    int iconBtnWidth() { return compactTransport() ? 16 : 20; }
    int stopBtnX() { return restartBtnX() + iconBtnWidth() + 2; }

    int transformBtnX() { return dockX + dockWidth - 8 - transformBtnWidth(); }
    int transformBtnWidth() { return compactTransport() ? 30 : 44; }
    int reloadBtnWidth() { return 24; }
    int reloadBtnX() { return transformBtnX() - reloadBtnWidth() - 2; }
    int markerBtnX() { return reloadBtnX() - markerBtnWidth() - 2; }
    int markerBtnWidth() { return compactTransport() ? 28 : 34; }

    int scrubberX() { return stopBtnX() + iconBtnWidth() + (compactTransport() ? 6 : 8); }
    int scrubberTrackWidth() {
        int space = markerBtnX() - (compactTransport() ? 6 : 8) - scrubberX();
        return space >= 88 ? space - 68 : Math.max(20, space);
    }
    boolean timeFits(int textWidth) {
        return scrubberX() + scrubberTrackWidth() + 6 + textWidth < markerBtnX();
    }
    boolean scrubberAt(double mx, double my) {
        return mx >= scrubberX() && mx <= scrubberX() + scrubberTrackWidth()
                && my >= row2Y() && my <= row2Y() + controlHeight();
    }

    int popInnerX() { return popX + 8; }
    int popInnerWidth() { return Math.max(0, popWidth - 16); }
    int resetXyzBtnX() { return popX + popWidth - 8 - 44; }
    int resetXyzBtnY() { return popY + 3; }
    int popButtonHeight() { return popHeight < 130 ? 14 : 16; }
    int followRowY() { return popY + (popHeight < 130 ? 18 : 20); }
    int pointRowY() { return popY + (popHeight < 130 ? 33 : 38); }
    int popHalfWidth() { return Math.max(10, (popInnerWidth() - 4) / 2); }
    int popRightColX() { return popInnerX() + popHalfWidth() + 4; }
    int popRightColWidth() { return Math.max(10, popInnerWidth() - popHalfWidth() - 4); }
    int sliderX() { return popInnerX() + 24; }
    int sliderWidth() { return popInnerWidth() - 56; }
    int popAxisTop() { return popY + (popHeight < 130 ? 49 : 58); }
    int popAxisStride() { return Math.min(19, (popY + popHeight - popAxisTop() - 1) / 4); }
    int popAxisHeight() { return Math.min(16, popAxisStride() - 1); }

    int statusPillX() { return MARGIN; }
    int statusPillY() { return Math.min(MARGIN, Math.max(2, popY - 16)); }
    int statusPillHeight() { return Math.clamp(popY - statusPillY() - 2, 14, 20); }
    int statusPillMaxWidth() { return Math.max(0, vdfX - MARGIN * 2); }
}
