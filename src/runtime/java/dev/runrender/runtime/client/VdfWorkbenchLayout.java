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

    static VdfWorkbenchLayout compute(int screenWidth, int screenHeight) {
        int m = MARGIN;
        int dockH = 58;
        int dockY = Math.max(m, screenHeight - dockH - m);
        int dockW = Math.min(1160, Math.max(320, screenWidth - m * 2));
        int dockX = Math.max(0, (screenWidth - dockW) / 2);

        int vdfW = Math.min(238, Math.max(176, screenWidth / 3));
        int vdfX = Math.max(m, screenWidth - vdfW - m);
        int vdfY = m;
        int maxAboveDock = Math.max(112, dockY - vdfY - 6);
        int vdfH = Math.min(maxAboveDock, Math.clamp((int) Math.round(screenHeight * 0.46), 124, 286));

        int popH = 136;
        int popRightY = dockY - popH - 4;
        boolean fitsBelowVdf = popRightY >= vdfY + vdfH + 6;
        int maxPopW = Math.max(196, fitsBelowVdf ? screenWidth - m * 2 : vdfX - m - 6);
        int popW = Math.min(Math.max(vdfW, 232), maxPopW);
        int popX = fitsBelowVdf ? Math.max(m, screenWidth - popW - m) : Math.max(m, vdfX - popW - 6);
        int minPopY = fitsBelowVdf ? m : (m + 20 + 4);
        int popY = Math.max(minPopY, dockY - popH - 4);

        return new VdfWorkbenchLayout(
                screenWidth, screenHeight,
                vdfX, vdfY, vdfW, vdfH,
                dockX, dockY, dockW, dockH,
                popX, popY, popW, popH
        );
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
    int listTop() { return vdfY + 56; }
    int rows() { return Math.max(1, (vdfY + vdfHeight - 6 - listTop()) / ROW_HEIGHT); }

    int row1Y() { return dockY + 6; }
    int row2Y() { return dockY + 31; }
    int controlHeight() { return 20; }
    int phasesX() { return dockX + 8; }

    int stackBtnWidth() { return 42; }
    int lockBtnWidth() { return 38; }
    int loopBtnWidth() { return 32; }
    int rightRow1Reserved() { return stackBtnWidth() + lockBtnWidth() + loopBtnWidth() + 14; }
    int phasesMaxWidth() { return Math.max(60, dockWidth - 16 - rightRow1Reserved()); }
    int loopBtnX() { return dockX + dockWidth - 8 - loopBtnWidth(); }
    int lockBtnX() { return loopBtnX() - lockBtnWidth() - 2; }
    int stackBtnX() { return lockBtnX() - stackBtnWidth() - 2; }

    int playBtnX() { return dockX + 8; }
    int playBtnWidth() { return 52; }
    int stepBackBtnX() { return playBtnX() + playBtnWidth() + 2; }
    int stepBtnWidth() { return 24; }
    int stepFwdBtnX() { return stepBackBtnX() + stepBtnWidth() + 2; }
    int restartBtnX() { return stepFwdBtnX() + stepBtnWidth() + 2; }
    int iconBtnWidth() { return 20; }
    int stopBtnX() { return restartBtnX() + iconBtnWidth() + 2; }

    int transformBtnX() { return dockX + dockWidth - 8 - 44; }
    int transformBtnWidth() { return 44; }
    int reloadBtnWidth() { return 24; }
    int reloadBtnX() { return transformBtnX() - reloadBtnWidth() - 2; }
    int markerBtnX() { return reloadBtnX() - 34 - 2; }
    int markerBtnWidth() { return 34; }

    int scrubberX() { return stopBtnX() + iconBtnWidth() + 8; }
    int scrubberWidth() { return Math.max(40, markerBtnX() - 8 - scrubberX()); }
    int scrubberTrackWidth() { return Math.max(20, scrubberWidth() - 68); }

    int popInnerX() { return popX + 8; }
    int popInnerWidth() { return Math.max(0, popWidth - 16); }
    int resetXyzBtnX() { return popX + popWidth - 8 - 44; }
    int resetXyzBtnY() { return popY + 3; }
    int followRowY() { return popY + 20; }
    int pointRowY() { return popY + 38; }
    int popHalfWidth() { return Math.max(10, (popInnerWidth() - 4) / 2); }
    int popRightColX() { return popInnerX() + popHalfWidth() + 4; }
    int popRightColWidth() { return Math.max(10, popInnerWidth() - popHalfWidth() - 4); }
    int popAxisTop() { return popY + 58; }
    int popAxisStride() { return 19; }
    int popAxisHeight() { return 16; }

    int statusPillX() { return MARGIN; }
    int statusPillY() { return MARGIN; }
    int statusPillMaxWidth() { return Math.max(90, vdfX - MARGIN * 2); }
}
