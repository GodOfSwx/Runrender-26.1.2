package dev.runrender.runtime.client;

import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Compact VFX Workbench HUD matching the approved layout:
 * - Top-right half-height VDF drawer with search, filter chips, star pinning, status dots & badges
 * - Top-left status pill showing active effect/phase/time and dynamic keybind label
 * - Slim 58px bottom dock for phase isolation, signals, playback/step/scrubber, markers & XYZ toggle
 * - Floating "Tọa độ & Bám" popover for Fixed/Follow placement and X / Y / Z / Yaw sliders
 */
public final class VdfWorkbenchScreen extends Screen {
    private enum FilterCategory { ALL, PINNED, MULTI_PHASE, VOLUME, INVALID }

    private static final FilterCategory[] FILTERS = FilterCategory.values();
    private static final String[] FILTER_LABELS = {"Tất cả", "★", "N.pha", "Khói", "Lỗi"};
    private static final String[] COMPACT_FILTER_LABELS = {"Tất", "★", "N.pha", "Khói", "Lỗi"};
    private static final String[] AXES = {"X", "Y", "Z", "Yaw"};
    private static final int[] AXIS_COLORS = {0xE89E99, 0xA0D4AA, 0x9BBFEC, 0xE8C87A};

    private VdfWorkbenchLayout layout;
    private int listOffset, hoveredRow = -1;
    private VfxPlayback scrubPlayback;
    private boolean resumeAfterScrub;
    private FilterCategory activeFilter = FilterCategory.ALL;

    private EditBox search;
    private final WorkbenchButton[] filters = new WorkbenchButton[FILTERS.length];
    private boolean paramsAvailable;
    private WorkbenchButton instantBtn, paramsBtn, stackBtn, lockBtn, loopBtn;
    private WorkbenchButton playBtn, stepBackBtn, stepFwdBtn, restartBtn, stopBtn, markerBtn, reloadBtn, xyzBtn;
    private WorkbenchButton resetXyzBtn, fixedBtn, followBtn, pointBtn, zeroYawBtn;
    private final TransformSlider[] sliders = new TransformSlider[4];
    private final List<WorkbenchButton> phaseButtons = new ArrayList<>();
    private final List<String> phaseIds = new ArrayList<>();

    private Identifier builtForAsset;
    private long builtForCatalogGen = -1L;
    private String builtForPhase = "";
    private List<VdfAssetCatalog.Entry> cachedEntries = List.of();
    private Component[] rowTooltips = {};
    private long cachedCatalogGen = -1L;
    private long cachedPinnedGen = -1L;
    private FilterCategory cachedFilter = null;
    private String cachedQuery = null;
    private boolean reloadInFlight = false;
    private VfxPlayback builtForPlayback = null;

    public VdfWorkbenchScreen() {
        super(Component.translatable("screen.runrender.workbench.title"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // Keep world completely visible and unblurred behind the HUD.
    }

    @Override
    protected void init() {
        layout = VdfWorkbenchLayout.compute(this.width, this.height);
        phaseButtons.clear();
        phaseIds.clear();
        builtForAsset = null;
        builtForCatalogGen = -1L;
        builtForPhase = "";
        builtForPlayback = null;

        clearWidgets();

        instantBtn = btn("Chạm phát", layout.instantBtnX(), layout.instantBtnY(), layout.instantBtnWidth(), 15,
                ClientVfxManager::toggleSingleClickPlay, "Chạm 1 lần phát ngay hoặc nhấp đúp.", ClientVfxManager::isSingleClickPlay);

        search = new EditBox(this.font, layout.searchX(), layout.searchY(), layout.searchWidth(),
                layout.searchHeight(), Component.literal("Tìm VDF"));
        search.setHint(Component.literal("Tìm VDF… (/)"));
        search.setValue(ClientVfxManager.getSearchText());
        search.setResponder(v -> {
            ClientVfxManager.setSearchText(v);
            listOffset = 0;
        });
        addRenderableWidget(search);
        paramsBtn = btn("Tham số", layout.paramsButtonX(), layout.searchY(), layout.paramsButtonWidth(), layout.searchHeight(),
                this::openParameters, "Chỉnh tham số cho bản xem trước của VDF đang chọn.", null);

        String[] labels = layout.vdfWidth() < 176 ? COMPACT_FILTER_LABELS : FILTER_LABELS;
        int[] textWidths = new int[FILTERS.length];
        int sumText = 0;
        for (int i = 0; i < FILTERS.length; i++) {
            textWidths[i] = this.font.width(labels[i]);
            sumText += textWidths[i];
        }
        int cx = layout.vdfInnerX();
        for (int i = 0; i < FILTERS.length; i++) {
            int cw = layout.chipWidth(i, FILTERS.length, textWidths[i], sumText);
            FilterCategory cat = FILTERS[i];
            filters[i] = btn(labels[i], cx, layout.chipY(), cw, layout.chipHeight(),
                    () -> { activeFilter = cat; listOffset = 0; },
                    "Lọc: " + FILTER_LABELS[i], () -> activeFilter == cat);
            cx += cw + 2;
        }

        // Row 1 right toggles
        stackBtn = btn("1 VFX", layout.stackBtnX(), layout.row1Y(), layout.stackBtnWidth(), 18,
                () -> ClientVfxManager.setStackMode(!ClientVfxManager.isStackMode()),
                "Phát 1 hiệu ứng hoặc chồng nhiều hiệu ứng cùng lúc.", ClientVfxManager::isStackMode);
        lockBtn = btn("Khóa", layout.lockBtnX(), layout.row1Y(), layout.lockBtnWidth(), 18,
                VdfWorkbenchScreen::toggleLockPhase, "Khóa cô lập pha đang chọn.", ClientVfxManager::isLockPhaseMode);
        loopBtn = btn("Lặp", layout.loopBtnX(), layout.row1Y(), layout.loopBtnWidth(), 18,
                this::toggleLoopPhase, "Tự lặp lại khi hết pha.", ClientVfxManager::isLoopPhaseMode);

        // Row 2 transport + markers + XYZ toggle
        int r2y = layout.row2Y(), ch = layout.controlHeight();
        playBtn = btn("▶ Chạy", layout.playBtnX(), r2y, layout.playBtnWidth(), ch,
                this::playOrPauseSelected, "Phát / Tạm dừng (Space).", this::isSelectedRunningUnpaused);
        stepBackBtn = btn("-1t", layout.stepBackBtnX(), r2y, layout.stepBtnWidth(), ch,
                () -> stepSelected(-1), "Lùi 1 tick (←).", null);
        stepFwdBtn = btn("+1t", layout.stepFwdBtnX(), r2y, layout.stepBtnWidth(), ch,
                () -> stepSelected(1), "Tiến 1 tick (→).", null);
        restartBtn = btn("|◀", layout.restartBtnX(), r2y, layout.iconBtnWidth(), ch,
                this::playSelected, "Phát lại (Enter).", null);
        stopBtn = btn("■", layout.stopBtnX(), r2y, layout.iconBtnWidth(), ch,
                () -> ClientVfxManager.stopAllLocal(), "Dừng hết hiệu ứng thử.", null);
        markerBtn = btn("Mốc", layout.markerBtnX(), r2y, layout.markerBtnWidth(), ch,
                () -> ClientVfxManager.setMarkerEnabled(!ClientVfxManager.isMarkerEnabled()),
                "Hiện/ẩn mốc trục 3D (X:Phải, Y:Lên, Z:Tới theo hướng hiệu ứng).", ClientVfxManager::isMarkerEnabled);
        reloadBtn = btn("Tải", layout.reloadBtnX(), r2y, layout.reloadBtnWidth(), ch,
                this::reloadCatalog, "Tải lại tất cả file .vdf.json.", null);
        xyzBtn = btn("XYZ ▸", layout.transformBtnX(), r2y, layout.transformBtnWidth(), ch,
                ClientVfxManager::toggleTransformOpen, "Mở bảng Tọa độ & Bám.", ClientVfxManager::isTransformOpen);

        // Popover: Tọa độ & Bám
        resetXyzBtn = btn("XYZ=0", layout.resetXyzBtnX(), layout.resetXyzBtnY(), 44, 14,
                this::resetAllTransforms, "Đưa X, Y, Z, Yaw về 0.", null);
        fixedBtn = btn("Cố định", layout.popInnerX(), layout.followRowY(), layout.popHalfWidth(), layout.popButtonHeight(),
                () -> applyAttachMode(false), "Đặt cố định trước điểm ngắm.", () -> !ClientVfxManager.isAttachToMe());
        followBtn = btn("Theo người", layout.popRightColX(), layout.followRowY(), layout.popRightColWidth(), layout.popButtonHeight(),
                () -> applyAttachMode(true), "Bám theo nhân vật.", ClientVfxManager::isAttachToMe);
        pointBtn = btn("Điểm:Thân", layout.popInnerX(), layout.pointRowY(), layout.popHalfWidth(), layout.popButtonHeight(),
                () -> { ClientVfxManager.toggleAttachPoint(); respawnOrSyncSelected(); },
                "Chuyển điểm neo: Thân / Mắt.", null);
        zeroYawBtn = btn("Xoay=0°", layout.popRightColX(), layout.pointRowY(), layout.popRightColWidth(), layout.popButtonHeight(),
                () -> {
                    setAxis(3, 0.0);
                    syncSlidersFromState();
                }, "Đưa góc xoay Yaw về 0°.", null);

        for (int a = 0; a < 4; a++) {
            double initVal = readAxis(a);
            sliders[a] = addRenderableWidget(new TransformSlider(
                    layout.sliderX(),
                    layout.popAxisTop() + a * layout.popAxisStride(),
                    layout.sliderWidth(),
                    layout.popAxisHeight(),
                    a, initVal));
        }

        if (ClientVfxManager.getSelectedAsset() == null) {
            var list = filteredEntries();
            if (!list.isEmpty()) ClientVfxManager.setSelectedAsset(list.getFirst().id());
        }
        syncDynamicState();
        setFocused(null);
    }

    private WorkbenchButton btn(String text, int x, int y, int w, int h, Runnable action, String tip, BooleanSupplier activeFn) {
        var b = new WorkbenchButton(x, y, w, h, Component.literal(text), ignored -> {
            setFocused(null);
            if (search != null) search.setFocused(false);
            action.run();
            syncDynamicState();
        }, activeFn);
        if (tip != null && !tip.isEmpty()) {
            b.setTooltip(Tooltip.create(Component.literal(tip)));
        }
        return addRenderableWidget(b);
    }

    private List<VdfAssetCatalog.Entry> filteredEntries() {
        var rm = minecraft != null ? minecraft.getResourceManager() : null;
        List<VdfAssetCatalog.Entry> all = VdfAssetCatalog.list(rm);
        long catGen = VdfAssetCatalog.generation();
        long pinGen = ClientVfxManager.pinnedGeneration();
        String q = ClientVfxManager.getSearchText().trim().toLowerCase(Locale.ROOT);
        if (catGen == cachedCatalogGen && pinGen == cachedPinnedGen
                && activeFilter == cachedFilter && q.equals(cachedQuery)) {
            listOffset = clampListOffset(listOffset, cachedEntries.size(), layout.rows());
            return cachedEntries;
        }

        List<VdfAssetCatalog.Entry> out = new ArrayList<>(all.size());
        for (VdfAssetCatalog.Entry e : all) {
            if (!q.isEmpty() && !e.id().toString().toLowerCase(Locale.ROOT).contains(q)) continue;
            boolean keep = switch (activeFilter) {
                case ALL -> true;
                case PINNED -> ClientVfxManager.isPinned(e.id());
                case MULTI_PHASE -> e.phases().size() > 1;
                case VOLUME -> e.hasVolume();
                case INVALID -> !e.isValid();
            };
            if (keep) out.add(e);
        }
        out.sort(Comparator.<VdfAssetCatalog.Entry, Boolean>comparing(e -> !ClientVfxManager.isPinned(e.id()))
                .thenComparing(e -> e.id().toString()));
        List<VdfAssetCatalog.Entry> frozen = List.copyOf(out);
        Component[] tips = new Component[frozen.size()];
        for (int i = 0; i < frozen.size(); i++) {
            VdfAssetCatalog.Entry e = frozen.get(i);
            boolean inv = !e.isValid();
            tips[i] = Component.literal(e.id() + (inv ? "\nLỗi: " + e.error() : "\nNhấp để phát · ★ để ghim"));
        }
        cachedEntries = frozen;
        rowTooltips = tips;
        cachedCatalogGen = catGen;
        cachedPinnedGen = pinGen;
        cachedFilter = activeFilter;
        cachedQuery = q;
        listOffset = clampListOffset(listOffset, frozen.size(), layout.rows());
        return frozen;
    }

    static int clampListOffset(int offset, int entryCount, int visibleRows) {
        int maxOffset = Math.max(0, entryCount - Math.max(0, visibleRows));
        return Math.clamp(offset, 0, maxOffset);
    }

    private boolean isSelectedRunningUnpaused() {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        return pb != null && pb.state() == SkillSession.State.RUNNING;
    }

    private void openParameters() {
        var pb = ClientVfxManager.selectedPlayback();
        var asset = pb != null ? pb.asset() : ClientVfxManager.getSelectedAsset();
        var definition = findDefinition(asset);
        if (definition == null || definition.params().isEmpty()) return;
        finishScrub();
        minecraft.setScreen(new VdfParameterScreen(this, asset, definition, pb));
    }

    private void syncDynamicState() {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        Identifier sel = pb != null ? pb.asset() : ClientVfxManager.getSelectedAsset();
        String curPhase = pb != null ? pb.currentPhase() : (ClientVfxManager.getSelectedPhaseFilter() == null ? "" : ClientVfxManager.getSelectedPhaseFilter());

        if (builtForPlayback != pb) syncSlidersFromState();
        if (!Objects.equals(builtForAsset, sel) || !Objects.equals(builtForPhase, curPhase) || builtForPlayback != pb
                || (pb == null && builtForCatalogGen != VdfAssetCatalog.generation())) {
            rebuildPhaseAndSignalButtons(sel, curPhase, pb);
            builtForCatalogGen = VdfAssetCatalog.generation();
        }

        instantBtn.setMessage(Component.literal(ClientVfxManager.isSingleClickPlay() ? "Chạm phát" : "Nhấp đúp"));
        stackBtn.setMessage(Component.literal(ClientVfxManager.isStackMode() ? "Chồng" : "1 VFX"));
        boolean playing = pb != null && pb.state() == SkillSession.State.RUNNING;
        playBtn.setMessage(Component.literal(layout.compactTransport()
                ? (playing ? "⏸" : "▶") : (playing ? "⏸ Dừng" : "▶ Chạy")));
        playBtn.active = sel != null;
        stepBackBtn.active = stepFwdBtn.active = restartBtn.active = (sel != null);
        stopBtn.active = ClientVfxManager.hasActiveLocal();
        reloadBtn.active = !reloadInFlight;
        boolean pop = ClientVfxManager.isTransformOpen();
        xyzBtn.setMessage(Component.literal(layout.compactTransport() ? "XYZ" : (pop ? "XYZ ▾" : "XYZ ▸")));

        boolean drawer = layout.drawerVisible(pop);
        instantBtn.visible = search.visible = drawer;
        paramsBtn.visible = drawer && paramsAvailable;
        for (WorkbenchButton filter : filters) filter.visible = drawer;
        resetXyzBtn.visible = fixedBtn.visible = followBtn.visible = pointBtn.visible = zeroYawBtn.visible = pop;
        for (TransformSlider s : sliders) {
            if (s != null) s.visible = pop;
        }
        if (getFocused() instanceof AbstractWidget focused && !focused.visible) setFocused(null);
        if (pop) {
            pointBtn.active = ClientVfxManager.isAttachToMe();
            pointBtn.setMessage(Component.literal(ClientVfxManager.isAttachFromEyes() ? "Điểm:Mắt" : "Điểm:Thân"));
        }
    }

    private void rebuildPhaseAndSignalButtons(Identifier asset, String curPhase, VfxPlayback pb) {
        clearPhaseButtons();
        phaseIds.clear();
        builtForAsset = asset;
        builtForPhase = curPhase == null ? "" : curPhase;
        builtForPlayback = pb;

        SkillDefinition def = pb != null ? pb.definition() : findDefinition(asset);
        paramsAvailable = def != null && !def.params().isEmpty();
        search.setWidth(layout.searchWidth() - (paramsAvailable ? layout.paramsButtonWidth() + 3 : 0));
        if (def == null) return;

        // Shortcut indices belong to the definition, even for phases on other pages.
        phaseIds.add(null);
        phaseIds.addAll(def.phases().keySet());
        int selected = Math.max(0, phaseIds.indexOf(ClientVfxManager.getSelectedPhaseFilter()));
        showPhasePage(pb == null ? List.of() : pb.availableSignals(), selected);
    }

    private void showPhasePage(List<String> signals, int selected) {
        var row = layout.phaseRow(phaseIds.size() + signals.size(), selected);
        int x = layout.phasesX();
        for (int i = row.first(); i < row.end(); i++) {
            if (i < phaseIds.size()) {
                String pid = phaseIds.get(i);
                String label = pid == null ? "Toàn bộ" : i + ":" + pid;
                int w = Math.min(row.buttonWidth(), Math.clamp(font.width(label) + 12, 38, 86));
                if (font.width(label) > w - 6) label = Integer.toString(i);
                String tip = pid == null ? "Chạy trọn toàn bộ các pha" : "Khóa & chạy pha " + pid;
                if (i <= 9) tip += " (phím " + i + ")";
                phaseButtons.add(btn(label, x, layout.row1Y(), w, 18, () -> selectPhase(pid), tip,
                        () -> isPhaseActive(pid, ClientVfxManager.selectedPlayback())));
                x += w + 2;
            } else {
                int index = i - phaseIds.size();
                String sig = signals.get(index);
                String label = "Sig:" + sig;
                int w = Math.min(row.buttonWidth(), font.width(label) + 12);
                if (font.width(label) > w - 6) label = "S" + (index + 1);
                phaseButtons.add(btn(label, x, layout.row1Y(), w, 18, () -> {
                    VfxPlayback live = ClientVfxManager.selectedPlayback();
                    if (live != null) live.signal(sig);
                }, "Gửi tín hiệu '" + sig + "' sang pha tiếp theo.", () -> true));
                x += w + 2;
            }
        }
        if (row.next() >= 0) {
            int right = layout.phasesX() + layout.phasesMaxWidth();
            phaseButtons.add(btn(row.next() == 0 ? "«" : "»", right - row.buttonWidth(), layout.row1Y(),
                    row.buttonWidth(), 18, () -> {
                        clearPhaseButtons();
                        showPhasePage(signals, row.next());
                    }, row.next() == 0 ? "Về trang đầu" : "Xem thêm pha và tín hiệu", null));
        }
    }

    private void clearPhaseButtons() {
        for (WorkbenchButton old : phaseButtons) removeWidget(old);
        phaseButtons.clear();
    }

    private void selectPhase(String pid) {
        ClientVfxManager.setSelectedPhaseFilter(pid);
        playSelected();
    }

    private boolean isPhaseActive(String pid, VfxPlayback pb) {
        if (pid == null) return !ClientVfxManager.isLockPhaseMode();
        if (pb != null) return pb.isPhaseLocked() && pid.equals(pb.currentPhase());
        return pid.equals(ClientVfxManager.getSelectedPhaseFilter());
    }

    private SkillDefinition findDefinition(Identifier asset) {
        VdfAssetCatalog.Entry e = findEntry(asset);
        return e != null ? e.definition() : null;
    }

    static void toggleLockPhase() {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        if (pb == null) {
            ClientVfxManager.setSelectedPhaseFilter(null);
            return;
        }
        // Unlock from the authored start, even if the preview was created on a later phase.
        String phase = pb.isPhaseLocked() ? null : pb.currentPhase();
        boolean paused = pb.isPaused();
        pb.isolatePhase(phase == null ? pb.definition().initialPhase() : phase,
                phase != null, ClientVfxManager.isLoopPhaseMode());
        if (paused) pb.setPaused(true);
        ClientVfxManager.setSelectedPhaseFilter(phase);
    }

    private void toggleLoopPhase() {
        boolean next = !ClientVfxManager.isLoopPhaseMode();
        ClientVfxManager.setLoopPhaseMode(next);
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        if (pb != null) pb.setLooping(next);
    }

    private void playOrPauseSelected() {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        if (pb != null && pb.state() != SkillSession.State.COMPLETED) {
            pb.setPaused(!pb.isPaused());
        } else {
            playSelected();
        }
    }

    private void playSelected() {
        Identifier asset = ClientVfxManager.getSelectedAsset();
        if (asset == null) return;
        String ph = ClientVfxManager.getSelectedPhaseFilter();
        ClientVfxManager.spawnFromWorkbench(asset, ph, ph != null, ClientVfxManager.isLoopPhaseMode());
    }

    static void stepSelected(int delta) {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        if (pb != null) pb.stepTicks(delta);
    }

    private void reloadCatalog() {
        if (minecraft == null || reloadInFlight) return;
        finishScrub();
        var current = ClientVfxManager.selectedPlayback();
        reloadInFlight = true;
        reloadBtn.active = false;
        VdfAssetCatalog.reloadAsync(minecraft.getResourceManager(), minecraft).whenCompleteAsync((snap, error) -> {
            reloadInFlight = false;
            if (error != null) {
                if (minecraft.player != null) {
                    minecraft.player.sendSystemMessage(Component.literal("Lỗi tải lại VDF: " + error.getMessage()));
                }
                if (minecraft.screen == this) {
                    syncDynamicState();
                }
                return;
            }
            if (current != null) {
                var entry = findEntry(current.asset());
                String reloadNotice = null;
                if (entry == null) {
                    reloadNotice = "Thiếu VDF " + current.asset() + " · Đang giữ bản xem trước";
                } else if (!entry.isValid()) {
                    reloadNotice = "Lỗi VDF " + current.asset() + " · " + entry.error();
                } else if (!ClientVfxManager.reloadPreview(current, entry.definition())) {
                    reloadNotice = "Không khôi phục được pha " + current.currentPhase() + " · Nhấn Enter để phát bản mới";
                }
                if (reloadNotice != null && minecraft.player != null) {
                    minecraft.player.sendSystemMessage(Component.literal(reloadNotice));
                }
            }
            builtForAsset = null;
            builtForPlayback = null;
            if (minecraft.screen == this) {
                syncDynamicState();
            }
        }, minecraft);
    }

    private void applyAttachMode(boolean follow) {
        ClientVfxManager.setAttachToMe(follow);
        respawnOrSyncSelected();
    }

    private void respawnOrSyncSelected() {
        if (ClientVfxManager.selectedPlayback() != null) {
            playSelected();
        }
    }

    private void resetAllTransforms() {
        ClientVfxManager.resetWorkbenchTransform();
        syncSlidersFromState();
    }

    private void syncSlidersFromState() {
        for (int a = 0; a < 4; a++) {
            if (sliders[a] != null) sliders[a].syncFromModel(readAxis(a));
        }
    }

    static void setAxis(int axis, double snapped) {
        double x = axis == 0 ? snapped : ClientVfxManager.wbOffX();
        double y = axis == 1 ? snapped : ClientVfxManager.wbOffY();
        double z = axis == 2 ? snapped : ClientVfxManager.wbOffZ();
        double yaw = axis == 3 ? snapped : ClientVfxManager.wbYawDeg();
        ClientVfxManager.setWorkbenchTransform(x, y, z, yaw);
    }

    static double readAxis(int axis) {
        return switch (axis) {
            case 0 -> ClientVfxManager.wbOffX();
            case 1 -> ClientVfxManager.wbOffY();
            case 2 -> ClientVfxManager.wbOffZ();
            default -> ClientVfxManager.wbYawDeg();
        };
    }

    private int rowIndexAt(double mx, double my, List<VdfAssetCatalog.Entry> entries) {
        return layout.rowIndexAt(mx, my, ClientVfxManager.isTransformOpen(), listOffset, entries.size());
    }

    @Override
    public void tick() {
        super.tick();
        syncDynamicState();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
        List<VdfAssetCatalog.Entry> entries = filteredEntries();
        hoveredRow = rowIndexAt(mx, my, entries);

        drawTopLeftStatusPill(g);
        if (VfxPerfMonitor.isEnabled()) {
            VfxPerfMonitor.drawHudCentered(g, this.font, this.width, layout.statusPillY(),
                    layout.vdfX() - 6, layout.statusPillY() + 24);
        }
        if (layout.drawerVisible(ClientVfxManager.isTransformOpen())) drawTopRightVdfDrawer(g, entries);
        drawBottomDock(g, mx, my);
        if (ClientVfxManager.isTransformOpen()) {
            drawTransformPopover(g);
        }

        super.extractRenderState(g, mx, my, pt);

        if (hoveredRow >= 0 && hoveredRow < rowTooltips.length) {
            g.setTooltipForNextFrame(this.font, rowTooltips[hoveredRow], mx, my);
        }
    }

    private void drawTopLeftStatusPill(GuiGraphicsExtractor g) {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        String keyTag = "[" + ClientVfxManager.workbenchKeyName() + "]";
        String text;
        boolean err = false;

        Identifier sel = ClientVfxManager.getSelectedAsset();
        VdfAssetCatalog.Entry selEntry = findEntry(sel);
        if (selEntry != null && !selEntry.isValid()) {
            err = true;
            text = sel.getPath() + " · Lỗi: " + selEntry.error() + " · " + keyTag;
        } else if (pb != null) {
            VfxGeometry geom = pb.geometry();
            text = String.format(Locale.ROOT, "%s · Pha %s (%.2fs/%.2fs) · P%d V%d · %s",
                    pb.asset().getPath().replace("demo/", ""),
                    pb.currentPhase(), pb.phaseTime(), pb.phaseDuration(),
                    geom.particles, geom.volumeQuads, keyTag);
        } else {
            text = "RunRender Workbench · Chọn VDF bên phải · " + keyTag;
        }

        int px = layout.statusPillX(), py = layout.statusPillY();
        int ph = layout.statusPillHeight();
        int maxWidth = layout.drawerVisible(ClientVfxManager.isTransformOpen())
                ? layout.statusPillMaxWidth() : width - 2 * px;
        int pw = Math.min(maxWidth, this.font.width(text) + 14);
        g.fill(px, py, px + pw, py + ph, err ? 0xEE35161B : 0xCC111B29);
        g.fill(px, py, px + pw, py + 1, err ? 0xFFB85A64 : 0x804F6481);
        g.text(this.font, this.font.plainSubstrByWidth(text, pw - 12), px + 6, py + (ph - 8) / 2, err ? 0xFFFFB4B4 : 0xFFE6F1FF);
    }

    private VdfAssetCatalog.Entry findEntry(Identifier id) {
        if (id == null) return null;
        if (!VdfAssetCatalog.hasScanned() && minecraft != null) {
            VdfAssetCatalog.list(minecraft.getResourceManager());
        }
        return VdfAssetCatalog.entry(id);
    }

    private void drawTopRightVdfDrawer(GuiGraphicsExtractor g, List<VdfAssetCatalog.Entry> entries) {
        int vx = layout.vdfX(), vy = layout.vdfY(), vr = vx + layout.vdfWidth(), vb = vy + layout.vdfHeight();
        int rowsVis = layout.rows();
        g.fill(vx, vy, vr, vb, 0xEC111B29);
        g.fill(vx, vy, vr, vy + 19, 0xEE1F2E44);
        g.outline(vx, vy, layout.vdfWidth(), layout.vdfHeight(), 0x804F6481);
        String title = "Bảng VFX · " + entries.size();
        int titleWidth = layout.instantBtnX() - layout.vdfInnerX() - 3;
        if (font.width(title) > titleWidth) title = "VFX · " + entries.size();
        g.text(this.font, font.plainSubstrByWidth(title, titleWidth), layout.vdfInnerX(), vy + 6, 0xFFECF4FF);

        Identifier sel = ClientVfxManager.getSelectedAsset();
        int safeOffset = clampListOffset(listOffset, entries.size(), rowsVis);
        listOffset = safeOffset;
        for (int r = 0; r < rowsVis && r + safeOffset < entries.size(); r++) {
            int idx = r + safeOffset;
            VdfAssetCatalog.Entry e = entries.get(idx);
            int top = layout.listTop() + r * VdfWorkbenchLayout.ROW_HEIGHT;
            boolean chosen = e.id().equals(sel);
            boolean running = ClientVfxManager.isAssetRunning(e.id());
            boolean pin = ClientVfxManager.isPinned(e.id());
            boolean inv = !e.isValid();

            g.fill(layout.vdfInnerX(), top, vr - 8, top + 15,
                    idx == hoveredRow ? 0xE6334760 : chosen ? 0xD22B435F : 0x681B293B);
            if (chosen) g.fill(layout.vdfInnerX(), top, layout.vdfInnerX() + 2, top + 15, 0xFF8DCFFF);

            g.fill(layout.vdfInnerX() + 5, top + 6, layout.vdfInnerX() + 8, top + 9,
                    inv ? 0xFFFF7D7D : running ? 0xFF82E2A4 : 0xFF7188A3);

            String badge = inv ? "ERR" : (e.hasVolume() ? "Khói" : (e.phases().size() > 1 ? e.phases().size() + " pha" : ""));
            int maxLabelW = Math.max(24, layout.vdfInnerWidth() - 34 - (badge.isEmpty() ? 0 : this.font.width(badge) + 6));
            String label = this.font.plainSubstrByWidth(e.id().getPath().replace("demo/", ""), maxLabelW);

            g.text(this.font, label, layout.vdfInnerX() + 12, top + 4,
                    inv ? 0xFFFFB18D : chosen ? 0xFFE6F3FF : 0xFFB5C7DC);
            if (!badge.isEmpty()) {
                g.text(this.font, badge, vr - 22 - this.font.width(badge), top + 4,
                        inv ? 0xFFFF8888 : 0xFF93B8E2);
            }
            g.text(this.font, pin ? "★" : "☆", vr - 18, top + 4, pin ? 0xFFFFD166 : 0xFF5D728C);
        }

        if (entries.isEmpty()) {
            boolean noAssets = VdfAssetCatalog.list(null).isEmpty();
            int x = layout.vdfInnerX() + 4, y = layout.listTop() + 6;
            g.text(this.font, noAssets ? "Chưa nạp VDF" : "Không có VDF phù hợp", x, y, 0xFFADBFD4);
            g.text(this.font, noAssets ? "Bật gói tài nguyên VFX" : "Đổi bộ lọc hoặc từ khóa", x, y + 14, 0xFFADBFD4);
            if (noAssets) g.text(this.font, "Nhấn F3 + T để nạp lại", x, y + 28, 0xFFADBFD4);
        }
        if (entries.size() > rowsVis) {
            int th = rowsVis * VdfWorkbenchLayout.ROW_HEIGHT;
            int bh = Math.max(8, th * rowsVis / entries.size());
            int bt = layout.listTop() + (th - bh) * listOffset / Math.max(1, entries.size() - rowsVis);
            g.fill(vr - 5, layout.listTop(), vr - 3, layout.listTop() + th, 0x40334760);
            g.fill(vr - 5, bt, vr - 3, bt + bh, 0xFF7FA2CA);
        }
    }

    private void drawBottomDock(GuiGraphicsExtractor g, int mx, int my) {
        int dx = layout.dockX(), dy = layout.dockY(), dr = dx + layout.dockWidth(), db = dy + layout.dockHeight();
        g.fill(dx, dy, dr, db, 0xEC111B29);
        g.fill(dx, dy, dr, dy + 1, 0x80587091);

        if (phaseButtons.isEmpty()) {
            g.text(this.font, font.plainSubstrByWidth("Pha: Chọn một VDF ở Bảng VFX", layout.phasesMaxWidth() - 2),
                    layout.phasesX() + 2, layout.row1Y() + 5, 0xFF8BA0BA);
        }

        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        int tx = layout.scrubberX(), tw = layout.scrubberTrackWidth(), ty = layout.row2Y() + layout.controlHeight() / 2;
        double curT = pb != null ? pb.timelineTime() : 0.0;
        double totT = pb != null ? pb.timelineDuration() : 1.0;
        int fw = totT > 0.0 ? (int) Math.round(tw * Math.clamp(curT / totT, 0.0, 1.0)) : 0;
        g.fill(tx, ty - 2, tx + tw, ty + 2, 0xFF233246);
        if (fw > 0) g.fill(tx, ty - 2, tx + fw, ty + 2, 0xFF66B2FF);
        g.fill(tx + fw - 2, ty - 5, tx + fw + 3, ty + 5, 0xFFEAF4FF);
        String time = String.format(Locale.ROOT, "%.2fs/%.2fs", curT, totT);
        if (layout.timeFits(font.width(time))) {
            g.text(this.font, time, tx + tw + 6, layout.row2Y() + 6, 0xFFCCDDF0);
        } else if (layout.scrubberAt(mx, my)) {
            g.setTooltipForNextFrame(font, Component.literal(time), mx, my);
        }
    }

    private void drawTransformPopover(GuiGraphicsExtractor g) {
        int px = layout.popX(), py = layout.popY(), pr = px + layout.popWidth(), pb = py + layout.popHeight();
        g.fill(px, py, pr, pb, 0xF2121D2C);
        g.fill(px, py, pr, py + 18, 0xF0203047);
        g.outline(px, py, layout.popWidth(), layout.popHeight(), 0x806284AD);
        g.text(this.font, font.plainSubstrByWidth("Tọa độ & Bám", layout.resetXyzBtnX() - layout.popInnerX() - 3),
                layout.popInnerX(), py + 5, 0xFFECF4FF);

        for (int a = 0; a < 4; a++) {
            int ry = layout.popAxisTop() + a * layout.popAxisStride();
            g.text(this.font, AXES[a], layout.popInnerX(), ry + 4, 0xFF000000 | AXIS_COLORS[a]);
            String valStr = a == 3
                    ? String.format(Locale.ROOT, "%.0f°", readAxis(a))
                    : String.format(Locale.ROOT, "%.1f", readAxis(a));
            g.text(this.font, valStr, pr - 8 - this.font.width(valStr), ry + 4, 0xFFDDE8F5);
        }
    }

    static boolean selectEntry(VdfAssetCatalog.Entry entry, boolean doubled) {
        ClientVfxManager.setSelectedAsset(entry.id());
        return entry.isValid() && (ClientVfxManager.isSingleClickPlay() || doubled);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubled) {
        if (ClientVfxManager.WORKBENCH_KEY.matchesMouse(e)) {
            onClose();
            return true;
        }
        if (super.mouseClicked(e, doubled)) return true;

        if (e.button() == 0) {
            double mx = e.x(), my = e.y();
            if (layout.scrubberAt(mx, my)) {
                setFocused(null);
                if (search != null) search.setFocused(false);
                finishScrub();
                scrubPlayback = ClientVfxManager.selectedPlayback();
                if (scrubPlayback != null) {
                    resumeAfterScrub = scrubPlayback.state() == SkillSession.State.RUNNING;
                    scrubPlayback.setPaused(true);
                    scrubAt(mx);
                }
                syncDynamicState();
                return true;
            }
            var entries = filteredEntries();
            int idx = rowIndexAt(mx, my, entries);
            if (idx >= 0) {
                setFocused(null);
                if (search != null) search.setFocused(false);
                var clicked = entries.get(idx);
                if (mx >= layout.vdfInnerX() + layout.vdfInnerWidth() - 20) {
                    ClientVfxManager.togglePin(clicked.id());
                    syncDynamicState();
                    return true;
                }
                if (selectEntry(clicked, doubled)) {
                    playSelected();
                }
                syncDynamicState();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
        if (scrubPlayback != null && e.button() == 0) {
            scrubAt(e.x());
            syncDynamicState();
            return true;
        }
        return super.mouseDragged(e, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        if (e.button() == 0 && scrubPlayback != null) {
            finishScrub();
            return true;
        }
        return super.mouseReleased(e);
    }

    private void scrubAt(double mouseX) {
        scrubPlayback.scrubTimeline((mouseX - layout.scrubberX()) / layout.scrubberTrackWidth());
    }

    private void finishScrub() {
        if (scrubPlayback != null && resumeAfterScrub) scrubPlayback.setPaused(false);
        scrubPlayback = null;
        resumeAfterScrub = false;
    }

    @Override
    public void removed() {
        finishScrub();
        super.removed();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (layout.scrollsListAt(mx, my, ClientVfxManager.isTransformOpen())) {
            var entries = filteredEntries();
            listOffset = clampListOffset(listOffset - (int) Math.signum(v) * 2, entries.size(), layout.rows());
            return true;
        }
        return super.mouseScrolled(mx, my, h, v);
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        if (ClientVfxManager.WORKBENCH_KEY.matches(e) && (search == null || !search.isFocused())) {
            onClose();
            return true;
        }
        int key = e.key();
        if (search == null || !search.isFocused()) {
            if (key == GLFW.GLFW_KEY_SLASH && search != null && search.visible) {
                setFocused(search);
                search.setFocused(true);
                return true;
            }
            if (key == GLFW.GLFW_KEY_SPACE) {
                playOrPauseSelected();
                syncDynamicState();
                return true;
            }
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
                stepSelected(key == GLFW.GLFW_KEY_LEFT ? -1 : 1);
                syncDynamicState();
                return true;
            }
            if ((key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) && layout.drawerVisible(ClientVfxManager.isTransformOpen())) {
                stepEffect(key == GLFW.GLFW_KEY_UP ? -1 : 1);
                return true;
            }
            if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
                int idx = key - GLFW.GLFW_KEY_0;
                if (idx < phaseIds.size()) {
                    selectPhase(phaseIds.get(idx));
                    syncDynamicState();
                    return true;
                }
            }
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            playSelected();
            syncDynamicState();
            return true;
        }
        return super.keyPressed(e);
    }

    private void stepEffect(int delta) {
        var entries = filteredEntries();
        if (entries.isEmpty()) return;
        Identifier cur = ClientVfxManager.getSelectedAsset();
        int curIdx = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id().equals(cur)) { curIdx = i; break; }
        }
        int next = curIdx < 0 ? 0 : Math.floorMod(curIdx + delta, entries.size());
        boolean play = selectEntry(entries.get(next), false);
        if (next < listOffset) listOffset = next;
        else if (next >= listOffset + layout.rows()) listOffset = next - layout.rows() + 1;
        listOffset = clampListOffset(listOffset, entries.size(), layout.rows());
        if (play) {
            playSelected();
        }
        syncDynamicState();
    }

    @Override
    public void onClose() {
        while (ClientVfxManager.WORKBENCH_KEY.consumeClick()) {
            // Drain pending toggle key clicks so closing does not immediately re-open.
        }
        super.onClose();
    }

    private static final class WorkbenchButton extends Button {
        private final BooleanSupplier accent;

        WorkbenchButton(int x, int y, int w, int h, Component label, OnPress onPress, BooleanSupplier accent) {
            super(x, y, w, h, label, onPress, DEFAULT_NARRATION);
            this.accent = accent;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mx, int my, float pt) {
            int bg = !this.active ? 0xAA141A24 : (this.isHoveredOrFocused() ? 0xE62E415B : 0xCC1B283A);
            g.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bg);
            g.outline(getX(), getY(), getWidth(), getHeight(), this.isHoveredOrFocused() ? 0xFF70BFFF : 0xFF344966);
            if (accent != null && accent.getAsBoolean()) {
                g.fill(getX(), getY() + getHeight() - 2, getX() + getWidth(), getY() + getHeight(), 0xFF70BFFF);
            }
            int fg = !this.active ? 0xFF6B7B90 : 0xFFE8F2FF;
            var font = Minecraft.getInstance().font;
            String lbl = font.plainSubstrByWidth(getMessage().getString(), Math.max(8, getWidth() - 6));
            g.centeredText(font, lbl, getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2, fg);
        }
    }

    private final class TransformSlider extends AbstractSliderButton {
        private final int axis;
        private final double min, max;

        TransformSlider(int x, int y, int w, int h, int axis, double currentVal) {
            super(x, y, w, h, Component.empty(), toFrac(axis, currentVal));
            this.axis = axis;
            this.min = axis == 3 ? -180.0 : -10.0;
            this.max = axis == 3 ? 180.0 : 10.0;
            setTooltip(Tooltip.create(Component.literal(switch (axis) {
                case 0 -> "Dịch Trái / Phải theo hướng nhìn ngang (±10 block)";
                case 1 -> "Dịch Lên / Xuống theo chiều cao (±10 block)";
                case 2 -> "Dịch Gần / Xa theo hướng nhìn ngang (±10 block)";
                default -> "Xoay góc Yaw hiệu ứng & mốc quanh tâm (-180°..+180°)";
            })));
        }

        private static double toFrac(int axis, double v) {
            double mn = axis == 3 ? -180.0 : -10.0, mx = axis == 3 ? 180.0 : 10.0;
            return Math.clamp((v - mn) / (mx - mn), 0.0, 1.0);
        }

        void syncFromModel(double val) {
            this.value = toFrac(axis, val);
        }

        @Override
        protected void updateMessage() {
            // Value label is rendered directly on the popover axis row.
        }

        @Override
        protected void applyValue() {
            double snapped = axis == 3
                    ? Math.round((min + value * (max - min)) / 5.0) * 5.0
                    : Math.round((min + value * (max - min)) * 10.0) / 10.0;
            setAxis(axis, snapped);
        }

        @Override
        public void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
            if (!visible) return;
            int l = getX() + 2, r = getX() + getWidth() - 2, mid = (l + r) / 2;
            int c = l + (int) Math.round(value * (r - l));
            int t = getY() + getHeight() / 2 - 2;
            g.fill(l, t, r, t + 4, 0x90000000 | AXIS_COLORS[axis]);
            g.fill(Math.min(mid, c), t, Math.max(mid, c), t + 4, 0xFF000000 | AXIS_COLORS[axis]);
            g.fill(mid, t - 2, mid + 1, t + 6, 0xFF7D94AD);
            g.fill(c - 3, getY() + 1, c + 4, getY() + getHeight() - 1,
                    isHoveredOrFocused() ? 0xFFF0F6FD : (0xFF000000 | AXIS_COLORS[axis]));
        }
    }
}
