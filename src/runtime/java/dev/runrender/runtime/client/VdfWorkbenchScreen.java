package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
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
import org.slf4j.Logger;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Balanced timeline with a single, bottom-right tool panel. */
public final class VdfWorkbenchScreen extends Screen {
    private static final Logger LOGGER = LogUtils.getLogger();
    private enum FilterCategory { ALL, PINNED, MULTI_PHASE, VOLUME, INVALID }

    private static final FilterCategory[] FILTERS = FilterCategory.values();
    private static final String[] FILTER_LABELS = {"Tất cả", "Đã ghim", "Nhiều pha", "Khói", "Lỗi"};
    private static final String[] SHORT_FILTERS = {"Tất", "★", "Pha", "Khói", "Lỗi"};
    private static final String[] MINI_FILTERS = {"Tất", "★", "P", "K", "!"};
    private static final int ACCENT = 0xFF89DCCF;
    private static final int SCRUB_STEPS_PER_FRAME = 96;
    private static final long SCRUB_NANOS_PER_FRAME = 2_000_000L;
    private static final String[] AXES = {"X", "Y", "Z", "Yaw"};
    private static final int[] AXIS_COLORS = {0xE89E99, 0xA0D4AA, 0x9BBFEC, 0xE8C87A};

    private VdfWorkbenchLayout layout;
    private int scale;
    private boolean collapsed;
    private WorkbenchButton collapseBtn, closeXyzBtn;
    private VdfParameterScreen parameters;
    private int listOffset;
    private final Map<AbstractWidget, Tooltip> scaledTips = new IdentityHashMap<>();
    private VfxPlayback.TimelineScrub scrub;
    private long scrubCatalogGeneration;
    private FilterCategory activeFilter = FilterCategory.ALL;

    private EditBox search;
    private final WorkbenchButton[] filters = new WorkbenchButton[FILTERS.length];
    private boolean paramsAvailable;
    private WorkbenchButton instantBtn, paramsBtn, perfBtn, stackBtn, lockBtn, loopBtn;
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
        finishScrub();
        boolean opening = layout == null;
        scale = VdfWorkbenchLayout.uiScale(width, height);
        scaledTips.clear();
        // Keep the search box stationary when a filter changes the visible row count.
        layout = VdfWorkbenchLayout.compute(width / scale, height / scale,
                VdfAssetCatalog.list(minecraft.getResourceManager()).size());
        phaseButtons.clear();
        phaseIds.clear();
        builtForAsset = null;
        builtForCatalogGen = -1L;
        builtForPhase = "";
        builtForPlayback = null;

        clearWidgets();

        paramsBtn = btn("A/B", layout.presetBtnX(), layout.instantBtnY(), 22, 15,
                this::openParameters, "Chỉnh tham số VFX và so sánh bộ A/B.", null);
        instantBtn = btn("1×", layout.instantBtnX(), layout.instantBtnY(), layout.instantBtnWidth(), 15,
                ClientVfxManager::toggleSingleClickPlay, "Chạm 1 lần phát ngay hoặc nhấp đúp.", ClientVfxManager::isSingleClickPlay);

        collapseBtn = btn("−", layout.collapseX(), layout.instantBtnY(), 13, 15,
                () -> collapsed = !collapsed, "Thu gọn / mở bảng VFX.", null);
        search = new EditBox(this.font, layout.searchX(), layout.searchY(), layout.searchWidth(),
                layout.searchHeight(), Component.literal("Tìm VDF"));
        search.setHint(Component.literal(layout.searchWidth() < 70 ? "Tìm (/)" : "Tìm VFX… (/)"));
        search.setValue(ClientVfxManager.getSearchText());
        search.setResponder(v -> {
            ClientVfxManager.setSearchText(v);
            listOffset = 0;
        });
        addRenderableWidget(search);

        int required = (FILTERS.length - 1) * 2;
        for (String label : SHORT_FILTERS) required += font.width(label) + 4;
        String[] labels = required <= layout.vdfInnerWidth() ? SHORT_FILTERS : MINI_FILTERS;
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

        int right = layout.rightX(), wing = layout.wingWidth(), h = layout.buttonHeight();
        stackBtn = btn("1 VFX", right, layout.buttonY(0), wing, h, () -> {
            showLibrary();
            ClientVfxManager.setStackMode(!ClientVfxManager.isStackMode());
        }, "Phát một hoặc nhiều hiệu ứng cùng lúc.", ClientVfxManager::isStackMode);
        xyzBtn = btn("XYZ", right, layout.buttonY(1), wing, h, ClientVfxManager::toggleTransformOpen,
                "Tọa độ và điểm bám.", ClientVfxManager::isTransformOpen);
        perfBtn = btn("Thông số", right, layout.buttonY(2), wing, h, VfxPerfMonitor::toggle,
                "Bật/tắt Perf HUD (/vdf perf).", VfxPerfMonitor::isEnabled);
        lockBtn = btn("Khóa", layout.lockBtnX(), layout.row1Y(), layout.lockBtnWidth(), layout.phaseHeight(),
                VdfWorkbenchScreen::toggleLockPhase, "Khóa pha hiện tại hoặc trở về toàn bộ.", ClientVfxManager::isLockPhaseMode);

        int first = layout.buttonY(1), second = layout.buttonY(2);
        stepBackBtn = btn("Lùi", layout.leftX(), first, layout.stepWidth(), h,
                () -> stepSelected(-1), "Lùi 1 tick (←).", null).icon(Icon.BACK);
        playBtn = btn("Chạy", layout.middleX(), first, layout.middleWidth(), h,
                this::playOrPauseSelected, "Phát / Tạm dừng (Space).", this::isSelectedRunningUnpaused).icon(Icon.PLAY);
        stepFwdBtn = btn("Tiến", layout.lastX(), first, layout.stepWidth(), h,
                () -> stepSelected(1), "Tiến 1 tick (→).", null).icon(Icon.NEXT);
        stopBtn = btn("Dừng", layout.leftX(), second, layout.stepWidth(), h,
                ClientVfxManager::stopAllLocal, "Dừng hết hiệu ứng thử.", null).icon(Icon.STOP);
        restartBtn = btn("Phát lại", layout.middleX(), second, layout.middleWidth(), h,
                this::playSelected, "Phát lại (Enter).", null).icon(Icon.RESTART);
        loopBtn = btn("Lặp", layout.lastX(), second, layout.stepWidth(), h,
                this::toggleLoopPhase, "Tự lặp lại khi hết pha.", ClientVfxManager::isLoopPhaseMode).icon(Icon.LOOP);

        reloadBtn = btn("Tải", layout.reloadBtnX(), layout.searchY(), 23, layout.searchHeight(),
                this::reloadCatalog, "Tải lại tất cả file .vdf.json.", null);
        markerBtn = btn("Mốc", layout.markerBtnX(), layout.resetXyzBtnY(), 28, 14,
                () -> ClientVfxManager.setMarkerEnabled(!ClientVfxManager.isMarkerEnabled()),
                "Hiện/ẩn mốc trục 3D (X phải, Y lên, Z tới).", ClientVfxManager::isMarkerEnabled);
        closeXyzBtn = btn("×", layout.closeXyzBtnX(), layout.resetXyzBtnY(), 15, 14,
                this::showLibrary, "Đóng tọa độ.", null);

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

        if (opening || ClientVfxManager.getSelectedAsset() == null) {
            listOffset = selectOnOpen(filteredEntries(), layout.rows());
        }

        for (int a = 0; a < 4; a++) {
            double initVal = readAxis(a);
            sliders[a] = addRenderableWidget(new TransformSlider(
                    layout.sliderX(),
                    layout.popAxisTop() + a * layout.popAxisStride(),
                    layout.sliderWidth(),
                    layout.popAxisHeight(),
                    a, initVal));
        }

        if (parameters != null) attachParameters();
        syncDynamicState();
        setFocused(null);
    }

    void setTip(AbstractWidget widget, String text) {
        Tooltip tip = Tooltip.create(Component.literal(text));
        if (scale == 1) widget.setTooltip(tip);
        else scaledTips.put(widget, tip);
    }

    @Override
    protected void removeWidget(net.minecraft.client.gui.components.events.GuiEventListener widget) {
        scaledTips.remove(widget);
        super.removeWidget(widget);
    }

    private WorkbenchButton btn(String text, int x, int y, int w, int h, Runnable action, String tip, BooleanSupplier activeFn) {
        var b = new WorkbenchButton(x, y, w, h, Component.literal(text), ignored -> {
            setFocused(null);
            if (search != null) search.setFocused(false);
            // Release the editor's pause before dispatching a transport or phase action.
            if (parameters != null && ignored != perfBtn) closeParameters();
            action.run();
            syncDynamicState();
        }, activeFn);
        if (tip != null && !tip.isEmpty()) {
            setTip(b, tip);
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
            tips[i] = Component.literal(e.id() + (inv ? "\nLỗi: " + e.error()
                    : "\n" + e.phases().size() + " pha" + (e.hasVolume() ? " · Khói" : "") + " · ★ để ghim"));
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

    static int selectOnOpen(List<VdfAssetCatalog.Entry> entries, int rows) {
        ClientVfxManager.selectWorkbenchPreview();
        Identifier selected = ClientVfxManager.getSelectedAsset();
        if (selected == null) {
            if (!entries.isEmpty()) ClientVfxManager.setSelectedAsset(entries.getFirst().id());
        } else {
            // Reveal a matching row without clearing a search that hides the active preview.
            for (int i = rows; i < entries.size(); i++) {
                if (selected.equals(entries.get(i).id())) return i - rows + 1;
            }
        }
        return 0;
    }

    static int clampListOffset(int offset, int entryCount, int visibleRows) {
        int maxOffset = Math.max(0, entryCount - Math.max(0, visibleRows));
        return Math.clamp(offset, 0, maxOffset);
    }

    private boolean isSelectedRunningUnpaused() {
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        return pb != null && pb.state() == SkillSession.State.RUNNING;
    }

    private boolean listVisible() {
        return parameters == null && !ClientVfxManager.isTransformOpen() && !collapsed;
    }

    private void showLibrary() {
        closeParameters();
        ClientVfxManager.setTransformOpenIfNeeded(false);
        collapsed = false;
    }

    private void openParameters() {
        var pb = ClientVfxManager.selectedPlayback();
        var asset = pb != null ? pb.asset() : ClientVfxManager.getSelectedAsset();
        var definition = findDefinition(asset);
        if (definition == null || definition.params().isEmpty()) return;
        finishScrub();
        showLibrary();
        parameters = new VdfParameterScreen(this, asset, definition, pb);
        attachParameters();
    }

    private void attachParameters() {
        parameters.init(layout, font);
        for (var widget : parameters.widgets) addRenderableWidget(widget);
    }

    void closeParameters() {
        if (parameters == null) return;
        setFocused(null);
        for (var widget : parameters.widgets) removeWidget(widget);
        parameters.close();
        parameters = null;
        syncDynamicState();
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

        boolean singleClick = ClientVfxManager.isSingleClickPlay();
        instantBtn.setMessage(Component.literal(layout.instantBtnWidth() < 30
                ? (singleClick ? "1×" : "2×") : (singleClick ? "Chạm" : "Đúp")));
        stackBtn.setMessage(Component.literal(ClientVfxManager.isStackMode()
                ? (font.width("Nhiều VFX") <= layout.wingWidth() - 4 ? "Nhiều VFX" : "Nhiều") : "1 VFX"));
        boolean playing = pb != null && pb.state() == SkillSession.State.RUNNING;
        playBtn.setMessage(Component.literal(playing ? "Tạm dừng" : "Chạy"));
        playBtn.active = sel != null;
        stepBackBtn.active = stepFwdBtn.active = restartBtn.active = (sel != null);
        stopBtn.active = ClientVfxManager.hasActiveLocal();
        reloadBtn.active = !reloadInFlight;
        boolean pop = ClientVfxManager.isTransformOpen();
        boolean drawer = listVisible();
        instantBtn.visible = search.visible = reloadBtn.visible = drawer;
        collapseBtn.visible = !pop && parameters == null;
        collapseBtn.setY(collapsed ? layout.vdfY() + layout.vdfHeight() - 18 : layout.instantBtnY());
        collapseBtn.setMessage(Component.literal(collapsed ? "+" : "−"));
        paramsBtn.visible = drawer && paramsAvailable;
        for (WorkbenchButton filter : filters) filter.visible = drawer;
        markerBtn.visible = closeXyzBtn.visible = pop;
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
        lockBtn.setX(layout.lockBtnX());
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
                String label = pid == null ? "Toàn bộ" : pid;
                int w = Math.min(row.buttonWidth(), Math.clamp(font.width(label) + 12, 38, 86));
                if (font.width(label) > w - 6) label = Integer.toString(i);
                String tip = pid == null ? "Chạy trọn toàn bộ các pha" : "Khóa & chạy pha " + pid;
                if (i <= 9) tip += " (phím " + i + ")";
                phaseButtons.add(btn(label, x, layout.row1Y(), w, layout.phaseHeight(), () -> selectPhase(pid), tip,
                        () -> isPhaseActive(pid, ClientVfxManager.selectedPlayback())));
                x += w + 2;
            } else {
                int index = i - phaseIds.size();
                String sig = signals.get(index);
                String label = "Sig:" + sig;
                int w = Math.min(row.buttonWidth(), font.width(label) + 12);
                if (font.width(label) > w - 6) label = "S" + (index + 1);
                phaseButtons.add(btn(label, x, layout.row1Y(), w, layout.phaseHeight(), () -> {
                    VfxPlayback live = ClientVfxManager.selectedPlayback();
                    if (live != null) live.signal(sig);
                }, "Gửi tín hiệu '" + sig + "' sang pha tiếp theo.", () -> true));
                x += w + 2;
            }
        }
        lockBtn.setX(row.next() >= 0 ? layout.lockBtnX() : Math.min(layout.lockBtnX(), x + 2));
        if (row.next() >= 0) {
            int right = layout.phasesX() + layout.phasesMaxWidth();
            phaseButtons.add(btn(row.next() == 0 ? "«" : "»", right - row.buttonWidth(), layout.row1Y(),
                    row.buttonWidth(), layout.phaseHeight(), () -> {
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
        pb.cancelTimelineScrub();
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
        finishScrub();
        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        if (pb != null && pb.state() != SkillSession.State.COMPLETED) {
            pb.setPaused(!pb.isPaused());
        } else {
            playSelected();
        }
    }

    private void playSelected() {
        finishScrub();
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
            if (minecraft == null || minecraft.screen != this) return;
            if (error != null) {
                if (minecraft.player != null) {
                    minecraft.player.sendSystemMessage(Component.literal("Lỗi tải lại VDF: " + error.getMessage()));
                }
                syncDynamicState();
                return;
            }
            if (snap == null || snap.generation() != VdfAssetCatalog.generation()) {
                syncDynamicState();
                return;
            }
            if (current != null && current == ClientVfxManager.selectedPlayback()) {
                var entry = snap.byId().get(current.asset());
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
            rebuildWidgets();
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
        return layout.rowIndexAt(mx, my, listVisible(), listOffset, entries.size());
    }

    @Override
    public void tick() {
        super.tick();
        syncDynamicState();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
        updateScrub();
        if (VfxPerfMonitor.isEnabled()) {
            VfxPerfMonitor.drawWorkbenchHud(g, font, width, minecraft.getWindow().getGuiScale());
        }
        g.pose().pushMatrix();
        try {
            g.pose().scale(scale);
            drawWorkbench(g, mx / scale, my / scale, pt);
        } finally {
            g.pose().popMatrix();
        }
    }

    private void drawWorkbench(GuiGraphicsExtractor g, int mx, int my, float pt) {
        if (parameters != null) {
            parameters.draw(g, font, mx, my);
        } else if (ClientVfxManager.isTransformOpen()) {
            drawTransformPopover(g);
        } else {
            drawLibrary(g, mx, my);
        }
        drawBottomDock(g, mx, my);
        super.extractRenderState(g, mx, my, pt);
        if (!scaledTips.isEmpty()) {
            var target = getChildAt(mx, my).orElse(minecraft.getLastInputType().isKeyboard() ? getFocused() : null);
            var tip = scaledTips.get(target);
            if (tip != null) g.setTooltipForNextFrame(font, tip.toCharSequence(minecraft), mx * scale, my * scale);
        }
    }

    // Deferred tooltips are rendered after the Workbench transform is popped.
    void tooltip(GuiGraphicsExtractor g, Component text, int mx, int my) {
        g.setTooltipForNextFrame(font, Tooltip.splitTooltip(minecraft, text), mx * scale, my * scale);
    }

    static void drawPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xBD101522);
        g.outline(x, y, w, h, 0x787F92A9);
    }

    private String status(VfxPlayback pb) {
        if (pb == null) {
            var entry = findEntry(ClientVfxManager.getSelectedAsset());
            return entry == null ? "Chưa chọn" : entry.isValid() ? "Sẵn sàng" : "Lỗi VDF";
        }
        return switch (pb.state()) {
            case RUNNING -> "Đang chạy";
            case PAUSED -> "Tạm dừng";
            case COMPLETED -> "Đã xong";
            default -> "Đã dừng";
        };
    }

    private void drawSelection(GuiGraphicsExtractor g, VfxPlayback pb, int mx, int my) {
        var id = ClientVfxManager.getSelectedAsset();
        var entry = findEntry(id);
        boolean error = entry != null && !entry.isValid();
        int x = layout.leftX(), y = layout.buttonY(0), w = layout.wingWidth(), h = layout.buttonHeight();
        int mid = y + h / 2;
        g.fill(x + 1, mid - 2, x + 5, mid + 2, error ? 0xFFFF8080 : pb == null ? 0xFF7188A3 : 0xFFFFAC62);
        String name = id == null ? "VFX" : id.getPath();
        name = name.substring(name.lastIndexOf('/') + 1);
        g.text(font, font.plainSubstrByWidth(name, w - 9), x + 8, mid - 4, error ? 0xFFFFAAAA : 0xFFE6F1FF);
        if (mx < x || mx >= x + w || my < y || my >= y + h) return;
        String details = (id == null ? "Chọn VFX" : id.toString()) + " · " + status(pb)
                + " [" + ClientVfxManager.workbenchKeyName() + "]";
        if (error) details += "\n" + entry.error();
        if (pb != null) {
            details += String.format(Locale.ROOT, "\nPha %s · %.2f/%.2fs\n%d hạt · %d quad thể tích",
                    pb.currentPhase(), pb.phaseTime(), pb.phaseDuration(), pb.geometry().particles, pb.geometry().volumeQuads);
        }
        tooltip(g, Component.literal(details), mx, my);
    }

    private VdfAssetCatalog.Entry findEntry(Identifier id) {
        if (id == null) return null;
        if (!VdfAssetCatalog.hasScanned() && minecraft != null) {
            VdfAssetCatalog.list(minecraft.getResourceManager());
        }
        return VdfAssetCatalog.entry(id);
    }

    private void drawLibrary(GuiGraphicsExtractor g, int mx, int my) {
        var entries = filteredEntries();
        int vx = layout.vdfX(), vy = layout.vdfY(), vr = vx + layout.vdfWidth();
        if (collapsed) vy += layout.vdfHeight() - 21;
        drawPanel(g, vx, vy, layout.vdfWidth(), collapsed ? 21 : layout.vdfHeight());
        String title = "VFX · " + entries.size();
        int titleEnd = collapsed ? layout.collapseX() : paramsBtn.visible ? layout.presetBtnX() : layout.instantBtnX();
        int titleWidth = titleEnd - layout.vdfInnerX() - 2;
        if (font.width(title) > titleWidth) title = "VFX";
        g.text(this.font, font.plainSubstrByWidth(title, titleWidth), layout.vdfInnerX(), vy + 6, 0xFFECF4FF);
        if (collapsed) return;
        int rowsVis = layout.rows();
        int hoveredRow = rowIndexAt(mx, my, entries);
        if (hoveredRow >= 0) tooltip(g, rowTooltips[hoveredRow], mx, my);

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

            int left = layout.vdfInnerX();
            int rowRight = left + layout.vdfInnerWidth();
            g.fill(left, top, rowRight, top + 15,
                    idx == hoveredRow ? 0xB644556D : chosen ? 0xB02A545B : 0x33222E40);
            if (chosen) g.fill(left, top, left + 1, top + 15, ACCENT);
            g.fill(left + 3, top + 6, left + 6, top + 9,
                    inv ? 0xFFFF918B : running ? ACCENT : 0xFF8498AF);

            String name = e.id().getPath().replace("demo/", "");
            String badge = inv ? "!" : e.hasVolume() ? "Khói" : e.phases().size() > 1 ? e.phases().size() + " pha" : "";
            int textX = left + 9, textRight = layout.pinX() - 1;
            int room = textRight - textX;
            int badgeWidth = font.width(badge);
            // Give the ID priority. Hover still reveals the full path, phase count and volume type.
            boolean showBadge = !badge.isEmpty() && (inv || font.width(name) + badgeWidth + 4 <= room);
            int nameWidth = room - (showBadge ? badgeWidth + 4 : 0);
            String label = font.width(name) <= nameWidth ? name
                    : font.plainSubstrByWidth(name, nameWidth - font.width("…")) + "…";
            g.text(font, label, textX, top + 4, inv ? 0xFFFFB18D : chosen ? 0xFFF2FFFB : 0xFFE2E9F4);
            if (showBadge) {
                g.text(font, badge, textRight - badgeWidth, top + 4, inv ? 0xFFFF8888 : 0xFFB2C8D8);
            }
            g.centeredText(font, pin ? "★" : "☆", layout.pinX() + 6, top + 4, pin ? 0xFFFFD18A : 0xFF96AABD);
        }

        if (entries.isEmpty()) {
            boolean noAssets = VdfAssetCatalog.list(null).isEmpty();
            int x = vx + layout.vdfWidth() / 2, y = layout.listTop() + 6;
            g.centeredText(font, noAssets ? "Chưa nạp VFX" : "Không tìm thấy", x, y, 0xFFDBE6F4);
            g.centeredText(font, noAssets ? "Bật gói VFX" : "Đổi bộ lọc", x, y + 14, 0xFFB8C9DB);
            if (noAssets) g.centeredText(font, "F3 + T", x, y + 28, 0xFFB8C9DB);
        }
        if (entries.size() > rowsVis) {
            int th = rowsVis * VdfWorkbenchLayout.ROW_HEIGHT;
            int bh = Math.max(8, th * rowsVis / entries.size());
            int bt = layout.listTop() + (th - bh) * listOffset / Math.max(1, entries.size() - rowsVis);
            g.fill(vr - 3, layout.listTop(), vr - 2, layout.listTop() + th, 0x40334760);
            g.fill(vr - 3, bt, vr - 2, bt + bh, 0xFF7FA2CA);
        }
    }

    private void drawBottomDock(GuiGraphicsExtractor g, int mx, int my) {
        int dy = layout.dockY();
        drawPanel(g, layout.dockX(), dy, layout.dockWidth(), layout.dockHeight());
        int x = layout.scrubberX(), w = layout.scrubberTrackWidth();
        int gap = (x - layout.leftX() - layout.wingWidth()) / 2;
        int top = dy + 3, bottom = dy + layout.dockHeight() - 3;
        g.fill(x - gap, top, x - gap + 1, bottom, 0x827B8EA6);
        g.fill(x + w + gap, top, x + w + gap + 1, bottom, 0x827B8EA6);
        if (phaseButtons.isEmpty()) {
            g.text(font, font.plainSubstrByWidth("Chọn VFX bên phải", layout.phasesMaxWidth() - 2),
                    layout.phasesX() + 2, layout.phaseTextY(), 0xFF8BA0BA);
        }

        VfxPlayback pb = ClientVfxManager.selectedPlayback();
        drawSelection(g, pb, mx, my);
        int y = layout.row2Y() + layout.controlHeight() / 2;
        double cur = pb != null ? pb.timelineTime() : 0.0;
        double total = pb != null ? pb.timelineDuration() : 0.0;
        int head = x + (total > 0.0 ? (int) Math.round(w * Math.clamp(cur / total, 0.0, 1.0)) : 0);
        int requested = scrub != null && scrub.owner() == pb && scrub.pending()
                ? x + (int) Math.round(w * scrub.fraction()) : head;
        int marks = w >= 240 ? 20 : 10;
        for (int i = 0; i <= marks; i++) {
            int tick = x + i * w / marks;
            g.fill(tick, y - 6, tick + 1, y - (i % 5 == 0 ? 3 : 5), 0xCEAEC4D4);
        }
        g.fill(x, y - 1, x + w, y + 2, 0xC956687C);
        if (head > x) g.fill(x, y - 1, head, y + 2, ACCENT);
        if (pb != null && !pb.isPhaseLocked() && total > 0.0) {
            double start = pb.effectTime() - pb.phaseTime();
            drawBoundary(g, x, y, w, start, total);
            // A signal or timer can end a phase early. Only mark a known completion.
            var transitions = pb.definition().phase(pb.currentPhase()).transitions();
            if (transitions.size() == 1 && transitions.getFirst().trigger() == SkillDefinition.TransitionTrigger.COMPLETE) {
                drawBoundary(g, x, y, w, start + pb.phaseDuration(), total);
            }
        }
        if (requested != head) g.fill(requested - 1, y - 5, requested + 1, y + 6, ACCENT);
        g.fill(head - 2, y - 5, head + 2, y + 6, 0xFFEAF4FF);
        String time = pb == null ? "– / –" : String.format(Locale.ROOT, "%.2f / %.2fs", cur, total);
        int room = layout.readoutWidth() - 4;
        if (room >= font.width(time)) {
            String label = status(pb) + "   " + time;
            if (font.width(label) > room) label = time;
            g.text(font, label, x + w - font.width(label), layout.phaseTextY(), 0xFFD8E6F4);
        } else if (layout.scrubberAt(mx, my)) {
            tooltip(g, Component.literal(status(pb) + " · " + time), mx, my);
        }
    }

    private static void drawBoundary(GuiGraphicsExtractor g, int x, int y, int width, double at, double duration) {
        int offset = (int) Math.round(width * at / duration);
        if (offset > 0 && offset < width) g.fill(x + offset, y - 5, x + offset + 1, y + 6, 0xFFF8C97A);
    }

    private void drawTransformPopover(GuiGraphicsExtractor g) {
        int px = layout.popX(), py = layout.popY(), pr = px + layout.popWidth();
        drawPanel(g, px, py, layout.popWidth(), layout.popHeight());
        g.text(font, font.width("Tọa độ & bám") <= layout.markerBtnX() - layout.popInnerX() - 3 ? "Tọa độ & bám" : "Tọa độ",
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

    private MouseButtonEvent logical(MouseButtonEvent e) {
        return scale == 1 ? e : new MouseButtonEvent(e.x() / scale, e.y() / scale, e.buttonInfo());
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubled) {
        if (ClientVfxManager.WORKBENCH_KEY.matchesMouse(e)) {
            onClose();
            return true;
        }
        e = logical(e);
        if (super.mouseClicked(e, doubled)) {
            if (getFocused() instanceof AbstractWidget w && (!w.visible || !children().contains(w))) setFocused(null);
            return true;
        }

        if (e.button() == 0) {
            double mx = e.x(), my = e.y();
            if (layout.scrubberAt(mx, my)) {
                closeParameters();
                setFocused(null);
                if (search != null) search.setFocused(false);
                finishScrub();
                VfxPlayback selected = ClientVfxManager.selectedPlayback();
                if (selected != null) {
                    scrub = selected.beginTimelineScrub();
                    scrubCatalogGeneration = VdfAssetCatalog.generation();
                    if (scrub != null) scrub.request(scrubFraction(mx));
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
                if (mx >= layout.pinX()) {
                    ClientVfxManager.togglePin(clicked.id());
                    syncDynamicState();
                    return true;
                }
                finishScrub();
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
        e = logical(e);
        if (scrub != null && scrub.dragging() && e.button() == 0) {
            scrub.request(scrubFraction(e.x()));
            return true;
        }
        return super.mouseDragged(e, dx / scale, dy / scale);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        e = logical(e);
        if (e.button() == 0 && scrub != null && scrub.dragging()) {
            if (minecraft == null || !minecraft.isWindowActive()) finishScrub();
            else scrub.release(scrubFraction(e.x()));
            return true;
        }
        return super.mouseReleased(e);
    }

    private double scrubFraction(double mouseX) {
        return (mouseX - layout.scrubberX()) / layout.scrubberTrackWidth();
    }

    private void updateScrub() {
        if (scrub == null) return;
        if (!scrub.active() || minecraft == null || !minecraft.isWindowActive()
                || scrub.owner() != ClientVfxManager.selectedPlayback()
                || scrubCatalogGeneration != VdfAssetCatalog.generation()) {
            finishScrub();
            return;
        }
        try {
            if (scrub.advance(SCRUB_STEPS_PER_FRAME, SCRUB_NANOS_PER_FRAME)) syncDynamicState();
            if (!scrub.active()) scrub = null;
        } catch (RuntimeException failure) {
            finishScrub();
            LOGGER.warn("Could not replay Workbench timeline; keeping the last preview", failure);
        }
    }

    private void finishScrub() {
        if (scrub != null) scrub.cancel();
        scrub = null;
    }

    @Override
    public void removed() {
        finishScrub();
        if (parameters != null) {
            parameters.close();
            parameters = null;
        }
        super.removed();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        mx /= scale;
        my /= scale;
        if (layout.scrollsListAt(mx, my, listVisible())) {
            var entries = filteredEntries();
            listOffset = clampListOffset(listOffset - (int) Math.signum(v) * 2, entries.size(), layout.rows());
            return true;
        }
        return super.mouseScrolled(mx, my, h, v);
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        if (e.isEscape() && (parameters != null || ClientVfxManager.isTransformOpen())) {
            showLibrary();
            syncDynamicState();
            return true;
        }
        if (parameters != null && parameters.editing() && !ClientVfxManager.WORKBENCH_KEY.matches(e)) {
            return parameters.keyPressed(e) || super.keyPressed(e);
        }
        if (ClientVfxManager.WORKBENCH_KEY.matches(e) && (search == null || !search.isFocused())) {
            onClose();
            return true;
        }
        int key = e.key();
        if (search == null || !search.isFocused()) {
            if (key == GLFW.GLFW_KEY_SLASH && search != null) {
                showLibrary();
                syncDynamicState();
                setFocused(search);
                search.setFocused(true);
                return true;
            }
            if (key == GLFW.GLFW_KEY_SPACE) {
                closeParameters();
                playOrPauseSelected();
                syncDynamicState();
                return true;
            }
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
                closeParameters();
                stepSelected(key == GLFW.GLFW_KEY_LEFT ? -1 : 1);
                syncDynamicState();
                return true;
            }
            if ((key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) && listVisible()) {
                stepEffect(key == GLFW.GLFW_KEY_UP ? -1 : 1);
                return true;
            }
            if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
                int idx = key - GLFW.GLFW_KEY_0;
                if (idx < phaseIds.size()) {
                    closeParameters();
                    selectPhase(phaseIds.get(idx));
                    syncDynamicState();
                    return true;
                }
            }
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            closeParameters();
            playSelected();
            syncDynamicState();
            return true;
        }
        return super.keyPressed(e);
    }

    private void stepEffect(int delta) {
        var entries = filteredEntries();
        if (entries.isEmpty()) return;
        finishScrub();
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

    private enum Icon { BACK, PLAY, NEXT, STOP, RESTART, LOOP }

    static final class WorkbenchButton extends Button {
        private final BooleanSupplier accent;
        private Icon icon;

        WorkbenchButton(int x, int y, int w, int h, Component label, OnPress onPress, BooleanSupplier accent) {
            super(x, y, w, h, label, onPress, DEFAULT_NARRATION);
            this.accent = accent;
        }

        WorkbenchButton icon(Icon icon) {
            this.icon = icon;
            return this;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mx, int my, float pt) {
            boolean selected = accent != null && accent.getAsBoolean();
            boolean play = icon == Icon.PLAY && active;
            int bg = !active ? 0x651A2434 : play ? ACCENT : isHoveredOrFocused() ? 0xCF445970
                    : selected ? 0xB32C535D : 0x88283448;
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            g.fill(x, y, x + w, y + h, bg);
            if (isHoveredOrFocused()) g.outline(x, y, w, h, 0xB8A5E6E1);
            if (selected && !play) {
                if (h <= 10) g.fill(x, y, x + 1, y + h, ACCENT);
                else g.fill(x, y + h - 1, x + w, y + h, ACCENT);
            }
            int fg = !active ? 0xFFA0AEC1 : play ? 0xFF11242B : selected ? ACCENT : 0xFFEBEFF7;
            if (icon != null) {
                drawIcon(g, x + w / 2, y + h / 2, fg, selected);
                return;
            }
            var font = Minecraft.getInstance().font;
            String lbl = font.plainSubstrByWidth(getMessage().getString(), w - 4);
            g.centeredText(font, lbl, x + w / 2, y + (h - 8) / 2, fg);
        }

        // Pixel glyphs keep transport symbols legible with both default and Unicode fonts.
        private void drawIcon(GuiGraphicsExtractor g, int x, int y, int color, boolean selected) {
            switch (icon) {
                case PLAY -> {
                    if (selected) {
                        g.fill(x - 3, y - 3, x - 1, y + 4, color);
                        g.fill(x + 1, y - 3, x + 3, y + 4, color);
                    } else triangle(g, x, y, 1, color);
                }
                case STOP -> g.fill(x - 3, y - 3, x + 3, y + 3, color);
                case NEXT, BACK, RESTART -> {
                    int dir = icon == Icon.BACK ? -1 : 1;
                    int bar = icon == Icon.NEXT ? 3 : -4;
                    triangle(g, x - (bar > 0 ? 1 : -1), y, dir, color);
                    g.fill(x + bar, y - 3, x + bar + 1, y + 4, color);
                }
                case LOOP -> {
                    g.fill(x - 4, y - 3, x + 3, y - 2, color);
                    g.fill(x - 4, y - 2, x - 3, y + 1, color);
                    g.fill(x - 2, y + 2, x + 5, y + 3, color);
                    g.fill(x + 4, y, x + 5, y + 2, color);
                    for (int i = 0; i < 3; i++) {
                        g.fill(x + 2 + i, y - 5 + i, x + 3 + i, y - i, color);
                        g.fill(x - 2 - i, y + i, x - 1 - i, y + 5 - i, color);
                    }
                }
            }
        }

        private static void triangle(GuiGraphicsExtractor g, int x, int y, int dir, int color) {
            for (int i = 0; i < 6; i++) {
                int dx = (i - 2) * dir;
                int r = (6 - i) / 2;
                g.fill(x + dx, y - r, x + dx + 1, y + r + 1, color);
            }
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
            setTip(this, switch (axis) {
                case 0 -> "Dịch Trái / Phải theo hướng nhìn ngang (±10 block)";
                case 1 -> "Dịch Lên / Xuống theo chiều cao (±10 block)";
                case 2 -> "Dịch Gần / Xa theo hướng nhìn ngang (±10 block)";
                default -> "Xoay góc Yaw hiệu ứng & mốc quanh tâm (-180°..+180°)";
            });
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
