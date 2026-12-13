package dev.runrender.runtime.client;

/** Shared drawing and hit-test geometry, in logical Workbench pixels. */
record VdfWorkbenchLayout(
        int screenWidth, int screenHeight,
        int vdfX, int vdfY, int vdfWidth, int vdfHeight,
        int dockX, int dockY, int dockWidth, int dockHeight,
        int popY, int popHeight
) {
    static final int ROW_HEIGHT = 16;

    // Keep Minecraft's normal GUI scale on small windows. Double the pixel font at
    // Full HD / GUI Scale 1 without changing game settings or scaling the world.
    static int uiScale(int width, int height) {
        return Math.max(1, Math.min(width / 800, height / 450));
    }

    // Keep glyphs on physical pixel boundaries unless a line cannot fit even at 1x.
    static float perfScale(int screenWidth, int guiScale, int lineWidth) {
        float fit = (screenWidth - 16) * guiScale / (float) lineWidth;
        return (fit < 1 ? fit : Math.min(2, (int) fit)) / guiScale;
    }

    static VdfWorkbenchLayout compute(int width, int height) {
        return compute(width, height, Integer.MAX_VALUE);
    }

    static VdfWorkbenchLayout compute(int width, int height, int catalogSize) {
        // Force Unicode can leave only 240 x 180 logical pixels.
        int margin = height < 220 || width < 320 ? 3 : 8;
        // Three tool buttons need at least ten pixels each for the Minecraft font.
        int dockH = height >= 450 ? 35 : 30;
        int dockY = height - margin - dockH;
        int panelBottom = dockY - (height < 220 ? 4 : 6);
        int available = panelBottom - margin;
        int panelW = Math.clamp(width / 8, 88, 122);
        int panelX = width - margin - panelW;
        int rows = Math.clamp(Math.min(catalogSize, (height / 2 - 62) / ROW_HEIGHT), 3, 12);
        int panelH = Math.min(available, 62 + rows * ROW_HEIGHT);
        int popH = Math.min(available, height >= 450 ? 146 : 136);
        return new VdfWorkbenchLayout(width, height,
                panelX, panelBottom - panelH, panelW, panelH,
                margin, dockY, width - 2 * margin, dockH, panelBottom - popH, popH);
    }

    boolean scrollsListAt(double mx, double my, boolean listVisible) {
        return listVisible && mx >= vdfX && mx < vdfX + vdfWidth
                && my >= listTop() && my < vdfY + vdfHeight;
    }

    int rowIndexAt(double mx, double my, boolean listVisible, int offset, int count) {
        if (!scrollsListAt(mx, my, listVisible) || mx < vdfInnerX() || mx >= vdfInnerX() + vdfInnerWidth()) return -1;
        int row = (int) ((my - listTop()) / ROW_HEIGHT);
        int index = offset + row;
        return row < rows() && index >= 0 && index < count ? index : -1;
    }

    int vdfInnerX() { return vdfX + 4; }
    int vdfInnerWidth() { return vdfWidth - 8; }
    int pinX() { return vdfInnerX() + vdfInnerWidth() - 12; }
    int collapseX() { return vdfInnerX() + vdfInnerWidth() - 13; }
    int instantBtnX() { return collapseX() - 2 - instantBtnWidth(); }
    int instantBtnY() { return vdfY + 3; }
    int instantBtnWidth() { return vdfWidth < 110 ? 18 : 32; }
    int presetBtnX() { return instantBtnX() - 24; }
    int searchX() { return vdfInnerX(); }
    int searchY() { return vdfY + 21; }
    int searchWidth() { return vdfInnerWidth() - 25; }
    int searchHeight() { return 15; }
    int reloadBtnX() { return searchX() + searchWidth() + 2; }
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

    // The two sides share the same grid. The central track never shifts when a panel opens.
    int inset() { return dockWidth < 320 ? 4 : 6; }
    int wingWidth() { return dockWidth < 300 ? 46 : Math.clamp(dockWidth / 10, 60, 78); }
    int leftX() { return dockX + inset(); }
    int rightX() { return dockX + dockWidth - inset() - wingWidth(); }
    int buttonHeight() { return 10; }
    int buttonY(int row) {
        int gap = dockHeight > 30 ? 1 : 0;
        return dockY + gap + row * (buttonHeight() + gap);
    }
    int stepWidth() { return (wingWidth() - 4) / 3; }
    int middleX() { return leftX() + stepWidth() + 2; }
    int middleWidth() { return wingWidth() - 2 * stepWidth() - 4; }
    int lastX() { return leftX() + wingWidth() - stepWidth(); }
    int row1Y() { return dockY + 2; }
    int phaseHeight() { return dockHeight >= 35 ? 15 : 13; }
    int phaseTextY() { return row1Y() + (phaseHeight() - 8) / 2; }
    int row2Y() { return row1Y() + phaseHeight() + 1; }
    int controlHeight() { return dockY + dockHeight - row2Y(); }
    int scrubberX() { return leftX() + wingWidth() + (dockWidth < 320 ? 5 : 10); }
    int scrubberTrackWidth() { return screenWidth - 2 * scrubberX(); }
    boolean scrubberAt(double mx, double my) {
        return mx >= scrubberX() && mx <= scrubberX() + scrubberTrackWidth()
                && my >= row2Y() && my < row2Y() + controlHeight();
    }

    int phasesX() { return scrubberX(); }
    int readoutWidth() { return scrubberTrackWidth() >= 310 ? 130 : scrubberTrackWidth() >= 212 ? 72 : 0; }
    int lockBtnWidth() { return scrubberTrackWidth() < 160 ? 24 : 34; }
    int lockBtnX() { return scrubberX() + scrubberTrackWidth() - readoutWidth() - lockBtnWidth(); }
    int phasesMaxWidth() { return lockBtnX() - phasesX() - 2; }

    // The last slot cycles through pages only when compact buttons no longer fit.
    record PhaseRow(int first, int end, int buttonWidth, int next) {}

    PhaseRow phaseRow(int count, int selected) {
        int slots = Math.min(count, (phasesMaxWidth() + 2) / 20); // 18px square + 2px gap
        int perPage = count > slots ? slots - 1 : slots;
        int first = selected / perPage * perPage;
        int end = Math.min(first + perPage, count);
        int next = count == slots ? -1 : (end == count ? 0 : end);
        return new PhaseRow(first, end, (phasesMaxWidth() + 2) / slots - 2, next);
    }

    // Keep the editors wide enough for numeric fields and sliders. Only one
    // panel is visible at a time, with its right edge aligned to the dock.
    int popWidth() { return 176; }
    int popX() { return vdfX + vdfWidth - popWidth(); }
    int popInnerX() { return popX() + 8; }
    int popInnerWidth() { return popWidth() - 16; }
    int closeXyzBtnX() { return popInnerX() + popInnerWidth() - 15; }
    int resetXyzBtnX() { return closeXyzBtnX() - 46; }
    int markerBtnX() { return resetXyzBtnX() - 30; }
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

    // Six rows plus a line for the range / validation message.
    int paramHeight() { return Math.min(161, popY + popHeight - dockX); }
    int paramY() { return popY + popHeight - paramHeight(); }
    int paramStride() { return (paramHeight() - 16) / 6; }
    int paramButtonHeight() { return Math.min(18, paramStride() - 2); }
    int paramRow(int row) { return paramY() + 3 + row * paramStride() + (row >= 3 ? 12 : 0); }
    int paramStatusY() { return paramRow(3) - 12; }
}
