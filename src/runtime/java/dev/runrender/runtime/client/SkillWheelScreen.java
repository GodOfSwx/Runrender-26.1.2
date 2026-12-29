package dev.runrender.runtime.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.logging.LogUtils;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.engine.rules.SkillWheelMath;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.client.WheelFavorites.Slot;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.fml.loading.FMLPaths;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Translucent radial skill-selection wheel supporting both quick-tap toggle and hold-and-release casting UX.
 */
public final class SkillWheelScreen extends Screen {
    private static final double INNER_DEADZONE = 20.0;
    private static final long OPEN_ANIM_MS = 110L;

    private static final int TAB_HALF_WIDTH = 80;
    private static final int TAB_HEIGHT = 15;
    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();
    private static WheelFavorites favorites;
    private static boolean writable = true;

    private boolean favoritesTab, firstInit = true, tabHeld, pinHeld;
    private int allPage;
    private String feedback;
    private long feedbackUntil;
    private List<EnginePayloads.SkillOption> lastCatalog;
    private EnginePayloads.HudSync lastFallback;
    private List<Slot<EnginePayloads.SkillOption>> slots = List.of();

    private final long openedAtMs;
    private final SkillWheelActivation activation;
    private int scrollSelected = -1;
    private double lastMouseX;
    private double lastMouseY;
    private boolean hasMousePos;

    public SkillWheelScreen(boolean keyCurrentlyHeld) {
        super(Component.translatable("screen.runrender.skill_wheel.title"));
        this.openedAtMs = System.currentTimeMillis();
        this.activation = new SkillWheelActivation(keyCurrentlyHeld);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // Keep the live world visible and unblurred behind the skill wheel.
    }

    @Override
    protected void init() {
        super.init();
        if (firstInit) {
            firstInit = false;
            if (favorites == null) {
                try {
                    favorites = WheelFavorites.read(favoritesFile());
                } catch (IOException ex) {
                    LOGGER.warn("Could not load skill wheel favorites; leaving file untouched", ex);
                    favorites = WheelFavorites.EMPTY;
                    writable = false;
                }
            }
            favoritesTab = EngineClientState.catalog().stream().anyMatch(opt -> favorites.contains(opt.skillId()));
        }
        if (!hasMousePos) {
            lastMouseX = this.width * 0.5;
            lastMouseY = this.height * 0.5;
        }
    }

    @Override
    public void tick() {
        if (minecraft == null || minecraft.player == null || !minecraft.player.isAlive() || minecraft.player.isSpectator()) {
            onClose();
            return;
        }
        boolean focused = minecraft.isWindowActive();
        applyActivation(activation.poll(focused,
                focused && activation.keyDown() && EngineClientInput.isWheelKeyPhysicallyDown(minecraft)));
    }

    @Override
    public void mouseMoved(double mx, double my) {
        this.lastMouseX = mx;
        this.lastMouseY = my;
        this.hasMousePos = true;
        this.scrollSelected = -1;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        List<Slot<EnginePayloads.SkillOption>> options = resolveOptions();
        if (!favoritesTab && scrollY != 0.0 && tabAt(mx, my) == 0
                && WheelFavorites.pageCount(EngineClientState.catalog().size()) > 1) {
            changePage(scrollY > 0 ? -1 : 1);
            return true;
        }
        if (options.isEmpty() || scrollY == 0.0) {
            return super.mouseScrolled(mx, my, scrollX, scrollY);
        }
        int cur = activeSector(mx, my, options);
        if (cur < 0) cur = currentEquippedIndex(options);
        int dir = scrollY > 0.0 ? -1 : 1;
        scrollSelected = cur < 0 ? (dir < 0 ? options.size() - 1 : 0) : Math.floorMod(cur + dir, options.size());
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubled) {
        List<Slot<EnginePayloads.SkillOption>> options = resolveOptions();
        if (e.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int tab = tabAt(e.x(), e.y());
            if (tab >= 0) {
                switchTab(tab == 1);
                return true;
            }
            int chosen = activeSector(e.x(), e.y(), options);
            if (chosen >= 0) {
                selectAndClose(options.get(chosen));
            } else {
                onClose();
            }
            return true;
        }
        if (e.button() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            togglePin(e.x(), e.y());
            return true;
        }
        if (e.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            onClose();
            return true;
        }
        return super.mouseClicked(e, doubled);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        if (activation.keyDown() && EngineClientInput.CYCLE_SKILL_KEY.matchesMouse(e)) {
            applyActivation(activation.release(minecraft != null && minecraft.isWindowActive()));
            return true;
        }
        return super.mouseReleased(e);
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        // Match the bound key before built-in shortcuts: Minecraft delivers press and repeat alike.
        var action = activation.press(EngineClientInput.CYCLE_SKILL_KEY.matches(e));
        if (action != SkillWheelActivation.Action.PASS) {
            applyActivation(action);
            return true;
        }
        int key = e.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            if (!tabHeld) switchTab(!favoritesTab);
            tabHeld = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_F) {
            if (!pinHeld) togglePin(lastMouseX, lastMouseY);
            pinHeld = true;
            return true;
        }
        if (!favoritesTab && (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN)) {
            changePage(key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1);
            return true;
        }
        List<Slot<EnginePayloads.SkillOption>> options = resolveOptions();
        if (!options.isEmpty()) {
            if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) {
                int slot = key - GLFW.GLFW_KEY_1;
                if (slot < options.size()) {
                    selectAndClose(options.get(slot));
                    return true;
                }
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                int chosen = activeSector(lastMouseX, lastMouseY, options);
                if (chosen >= 0) {
                    selectAndClose(options.get(chosen));
                    return true;
                }
            }
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT
                    || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                int cur = activeSector(lastMouseX, lastMouseY, options);
                if (cur < 0) cur = currentEquippedIndex(options);
                int delta = (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_UP) ? -1 : 1;
                scrollSelected = cur < 0 ? (delta < 0 ? options.size() - 1 : 0) : Math.floorMod(cur + delta, options.size());
                return true;
            }
        }
        return super.keyPressed(e);
    }

    @Override
    public boolean keyReleased(KeyEvent e) {
        if (e.key() == GLFW.GLFW_KEY_TAB) tabHeld = false;
        if (e.key() == GLFW.GLFW_KEY_F) pinHeld = false;
        if (activation.keyDown() && EngineClientInput.CYCLE_SKILL_KEY.matches(e)) {
            applyActivation(activation.release(minecraft != null && minecraft.isWindowActive()));
            return true;
        }
        return super.keyReleased(e);
    }

    private void applyActivation(SkillWheelActivation.Action action) {
        if (action == SkillWheelActivation.Action.DISMISS) onClose();
        else if (action == SkillWheelActivation.Action.SELECT_ON_RELEASE) handleWheelKeyRelease();
    }

    private void handleWheelKeyRelease() {
        List<Slot<EnginePayloads.SkillOption>> options = resolveOptions();
        int chosen = activeSector(lastMouseX, lastMouseY, options);
        long heldMs = Math.max(0L, System.currentTimeMillis() - openedAtMs);
        if (SkillWheelMath.shouldCloseOnKeyRelease(heldMs, SkillWheelMath.DEFAULT_HOLD_THRESHOLD_MS, chosen)) {
            if (chosen >= 0 && chosen < options.size()) {
                selectAndClose(options.get(chosen));
            } else {
                onClose();
            }
        }
    }

    private static Path favoritesFile() {
        return FMLPaths.CONFIGDIR.get().resolve("runrender-wheel-favorites.txt");
    }

    private void invalidateOptions() {
        lastCatalog = null;
        scrollSelected = -1;
    }

    private void changePage(int dir) {
        allPage = Math.floorMod(allPage + dir, WheelFavorites.pageCount(EngineClientState.catalog().size()));
        invalidateOptions();
        activation.cancelSelection();
    }

    private void switchTab(boolean showFavorites) {
        favoritesTab = showFavorites;
        activation.cancelSelection(); // Changing/curating the wheel must not equip something on key release.
        feedback = null;
        invalidateOptions();
    }

    private void note(String key) {
        feedback = "screen.runrender.skill_wheel." + key;
        feedbackUntil = System.currentTimeMillis() + 2000L;
    }

    private void togglePin(double mx, double my) {
        activation.cancelSelection();
        var options = resolveOptions();
        int i = activeSector(mx, my, options);
        if (i < 0) return;
        var selected = options.get(i);
        if (!writable) { note("save_failed"); return; }
        boolean wasPinned = favorites.contains(selected.id());
        WheelFavorites next = favorites.toggle(selected.id());
        if (next == favorites) { note(favorites.size() == WheelFavorites.LIMIT ? "full" : "invalid"); return; }
        try {
            next.write(favoritesFile());
            favorites = next;
            invalidateOptions();
            note(wasPinned ? "unpinned" : "pinned");
        } catch (IOException ex) {
            LOGGER.warn("Could not save skill wheel favorites", ex);
            note("save_failed");
        }
    }

    private void selectAndClose(Slot<EnginePayloads.SkillOption> slot) {
        if (!slot.available()) { note("unavailable"); return; }
        if (minecraft != null && minecraft.getConnection() != null) {
            ClientPacketDistributor.sendToServer(EngineClientState.wheelSelection(slot.id()));
        }
        onClose();
    }

    private List<Slot<EnginePayloads.SkillOption>> resolveOptions() {
        List<EnginePayloads.SkillOption> catalog = EngineClientState.catalog();
        var hud = catalog.isEmpty() && !favoritesTab ? EngineClientState.current() : null;
        if (catalog == lastCatalog && hud == lastFallback) return slots;
        lastCatalog = catalog;
        lastFallback = hud;
        if (favoritesTab) {
            slots = favorites.slots(catalog, EnginePayloads.SkillOption::skillId);
        } else {
            if (hud != null && !hud.activeSkillId().isEmpty()) {
                catalog = List.of(new EnginePayloads.SkillOption(
                        hud.activeSkillId(), hud.displayName(), 0.0, hud.cooldownTotalTicks(), hud.maxCharges(),
                        hud.charging() || hud.channeling(), true, false));
            }
            allPage = Math.min(allPage, WheelFavorites.pageCount(catalog.size()) - 1);
            slots = WheelFavorites.page(catalog, EnginePayloads.SkillOption::skillId, allPage);
        }
        return slots;
    }

    private int tabY() {
        return Math.max(2, (int) (height * 0.5 - Math.clamp(Math.min(width, height) * 0.34, 86.0, 134.0) - 25));
    }

    private int tabAt(double mx, double my) {
        int cx = width / 2;
        if (my < tabY() || my >= tabY() + TAB_HEIGHT || mx < cx - TAB_HALF_WIDTH || mx >= cx + TAB_HALF_WIDTH) return -1;
        return mx < cx ? 0 : 1;
    }

    private int activeSector(double mx, double my, List<Slot<EnginePayloads.SkillOption>> options) {
        if (scrollSelected >= 0 && scrollSelected < options.size()) return scrollSelected;
        if (tabAt(mx, my) >= 0) return -1;
        return SkillWheelMath.sectorIndex(
                mx - this.width * 0.5, my - this.height * 0.5, options.size(), INNER_DEADZONE);
    }

    private static int currentEquippedIndex(List<Slot<EnginePayloads.SkillOption>> options) {
        String activeId = EngineClientState.current().activeSkillId();
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).available() && options.get(i).id().equals(activeId)) return i;
        }
        return -1;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        this.lastMouseX = mouseX;
        this.lastMouseY = mouseY;
        this.hasMousePos = true;

        List<Slot<EnginePayloads.SkillOption>> options = resolveOptions();
        double anim = Math.clamp((System.currentTimeMillis() - openedAtMs) / (double) OPEN_ANIM_MS, 0.0, 1.0);
        double ease = 1.0 - Math.pow(1.0 - anim, 3.0);

        float cx = this.width * 0.5f;
        float cy = this.height * 0.5f;
        float minDim = Math.min(this.width, this.height);
        float outerR = (float) (Math.clamp(minDim * 0.34, 86.0, 134.0) * (0.78 + 0.22 * ease));
        float innerR = (float) (Math.clamp(minDim * 0.11, 28.0, 42.0) * (0.78 + 0.22 * ease));

        int hovered = activeSector(mouseX, mouseY, options);
        int equipped = currentEquippedIndex(options);

        g.submitGuiElementRenderState(new WheelRenderState(
                new Matrix3x2f(g.pose()),
                g.peekScissorStack(),
                cx, cy, innerR, outerR,
                options.size(), hovered, equipped));

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        int tabColor = 0xFF8BE8FF, idleColor = 0xFF90A3B7;
        int pages = WheelFavorites.pageCount(EngineClientState.catalog().size());
        Component all = pages > 1 ? Component.translatable("screen.runrender.skill_wheel.all_pages", allPage + 1, pages)
                : Component.translatable("screen.runrender.skill_wheel.all");
        g.centeredText(this.font, all, (int) cx - TAB_HALF_WIDTH/2, tabY() + 3, favoritesTab ? idleColor : tabColor);
        g.centeredText(this.font, Component.translatable("screen.runrender.skill_wheel.favorites", favorites.size(), WheelFavorites.LIMIT),
                (int) cx + TAB_HALF_WIDTH/2, tabY() + 3, favoritesTab ? tabColor : idleColor);
        int controlsY = Math.min(height - 10, (int) (cy + outerR + 23));
        Component controls = feedback != null && System.currentTimeMillis() < feedbackUntil ? Component.translatable(feedback)
                : Component.translatable(!favoritesTab && pages > 1 ? "screen.runrender.skill_wheel.manage_pages" : "screen.runrender.skill_wheel.manage");
        g.centeredText(this.font, controls, (int) cx, controlsY, 0xFFE4C585);

        if (options.isEmpty()) {
            g.centeredText(this.font, Component.translatable(favoritesTab ? "screen.runrender.skill_wheel.empty_pins" : "screen.runrender.skill_wheel.empty"),
                    (int) cx, (int) cy - 4, 0xFFB8CBE0);
            return;
        }

        // Draw labels centered within each radial sector
        int n = options.size();
        float labelR = (innerR + outerR) * 0.52f;
        int maxSliceW = (int) Math.max(44, Math.min(82, (n <= 4 ? 80 : 340.0 / n)));
        for (int i = 0; i < n; i++) {
            var slot = options.get(i);
            EnginePayloads.SkillOption opt = slot.option();
            double ang = SkillWheelMath.sectorCenterAngleRad(i, n);
            float pop = (i == hovered) ? 3.5f : 0.0f;
            int sx = Math.round(cx + (float) Math.cos(ang) * (labelR + pop));
            int sy = Math.round(cy + (float) Math.sin(ang) * (labelR + pop));
            String name = opt == null ? slot.id() : Component.translatable(opt.displayName()).getString();
            String fitted = this.font.plainSubstrByWidth(name, maxSliceW);
            int textCol = opt == null ? 0xFF83909F : i == hovered ? 0xFFFFFFFF : (i == equipped ? 0xFF9DF0FF : 0xFFD0DEEE);
            if (i < 9) {
                String slotTag = (favorites.contains(slot.id()) ? "★ " : "") + (i + 1);
                g.centeredText(this.font, slotTag, sx, sy - 11, i == hovered ? 0xFF7BE8FF : 0xFF7C94AE);
                g.centeredText(this.font, fitted, sx, sy - 1, textCol);
            } else {
                g.centeredText(this.font, fitted, sx, sy - 4, textCol);
            }
        }

        // Draw center hub summary for hovered or currently equipped skill
        int inspectIdx = hovered >= 0 ? hovered : Math.clamp(equipped, 0, n - 1);
        var focus = options.get(inspectIdx);
        EnginePayloads.SkillOption focusOpt = focus.option();
        String focusName = focusOpt == null ? focus.id() : Component.translatable(focusOpt.displayName()).getString();
        String fittedFocus = this.font.plainSubstrByWidth(focusName, Math.max(46, (int) (innerR * 1.85f)));
        g.centeredText(this.font, fittedFocus, (int) cx, (int) cy - 10,
                hovered >= 0 ? 0xFFFFFFFF : 0xFF8BE8FF);

        String stats = focusOpt == null ? Component.translatable("screen.runrender.skill_wheel.missing").getString()
                : formatStats(focusOpt, EngineClientState.dock().activeSlots());
        g.centeredText(this.font, stats, (int) cx, (int) cy + 2, 0xFF9BC2DB);

        String keyName = EngineClientInput.CYCLE_SKILL_KEY.getTranslatedKeyMessage().getString();
        Component hint = Component.translatable(
                activation.awaitingSelection() ? "screen.runrender.skill_wheel.hint_hold" : "screen.runrender.skill_wheel.hint_tap",
                keyName);
        g.centeredText(this.font, hint, (int) cx, controlsY - 11, 0xCCB6CCE2);

        var passives = EngineClientState.dock().passives();
        if (!passives.isEmpty() && controlsY + 11 <= height - 8) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < passives.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(Component.translatable(passives.get(i).displayName()).getString());
            }
            String line = Component.translatable("hud.runrender.passives_label", sb.toString()).getString();
            String fittedPassives = this.font.plainSubstrByWidth(line, Math.max(120, this.width - 32));
            g.centeredText(this.font, fittedPassives, (int) cx, controlsY + 11, 0xFF99F6E4);
        }
    }

    static String formatStats(EnginePayloads.SkillOption option, List<EnginePayloads.ActiveSlotHud> slots) {
        // Only the server knows current combo, energy and status modifiers. Never use another slot's quote.
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (slot.skillId().equals(option.skillId())) {
                return String.format(Locale.ROOT, "%.0f⚡ · %.1fs", slot.energyCost(),
                        slot.cooldownTotalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
            }
        }
        if (!option.dynamicEnergyCost() && !option.dynamicCooldown()) {
            return String.format(Locale.ROOT, "%.0f⚡ · %.1fs", option.energyCost(),
                    option.cooldownTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
        }
        String varies = Component.translatable("screen.runrender.skill_wheel.varies").getString();
        String energy = option.dynamicEnergyCost() ? varies : String.format(Locale.ROOT, "%.0f", option.energyCost());
        String cooldown = option.dynamicCooldown() ? varies
                : String.format(Locale.ROOT, "%.1fs", option.cooldownTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
        return energy + "⚡ · " + cooldown;
    }

    private record WheelRenderState(
            Matrix3x2fc pose,
            ScreenRectangle scissorArea,
            float cx,
            float cy,
            float innerR,
            float outerR,
            int count,
            int hovered,
            int equipped
    ) implements GuiElementRenderState {
        @Override
        public RenderPipeline pipeline() {
            return RenderPipelines.GUI;
        }

        @Override
        public TextureSetup textureSetup() {
            return TextureSetup.noTexture();
        }

        @Override
        public ScreenRectangle bounds() {
            int pad = (int) Math.ceil(outerR + 12.0f);
            return new ScreenRectangle((int) Math.floor(cx) - pad, (int) Math.floor(cy) - pad, pad * 2, pad * 2);
        }

        @Override
        public void buildVertices(VertexConsumer vc) {
            // Subtle outer ring backdrop and center hub disk
            drawAnnulus(vc, 48, 0.0, Math.PI * 2.0, Math.max(2.0f, innerR - 4.0f), outerR + 8.0f, 0x55060C14);
            drawAnnulus(vc, 36, 0.0, Math.PI * 2.0, 0.0f, Math.max(4.0f, innerR - 4.0f), 0xD80B131F);
            drawAnnulus(vc, 36, 0.0, Math.PI * 2.0, Math.max(2.0f, innerR - 5.5f), Math.max(3.5f, innerR - 3.5f),
                    hovered >= 0 ? 0xCC56DCFF : 0x99496B8E);

            if (count <= 0) return;

            double step = (Math.PI * 2.0) / count;
            double gap = count > 1 ? Math.min(0.032, step * 0.08) : 0.0;
            int segsPerSlice = Math.max(4, (int) Math.ceil(48.0 / count));

            for (int i = 0; i < count; i++) {
                double mid = SkillWheelMath.sectorCenterAngleRad(i, count);
                double a0 = mid - step * 0.5 + gap;
                double a1 = mid + step * 0.5 - gap;
                boolean isHov = i == hovered;
                boolean isEq = i == equipped;

                float rIn = innerR + 1.0f;
                float rOut = isHov ? outerR + 6.0f : outerR;
                int fillCol = isHov ? 0xE61F5178 : (isEq ? 0xD013344D : 0xBA0E1926);
                int rimCol = isHov ? 0xFF66E6FF : (isEq ? 0xDD3AC0E0 : 0x88425E7C);

                drawAnnulus(vc, segsPerSlice, a0, a1, rIn, rOut, fillCol);
                drawAnnulus(vc, segsPerSlice, a0, a1, rOut - (isHov ? 2.6f : 1.6f), rOut, rimCol);
            }
        }

        private void drawAnnulus(VertexConsumer vc, int segs, double a0, double a1, float rIn, float rOut, int argb) {
            if (segs <= 0 || rOut <= rIn) return;
            double da = (a1 - a0) / segs;
            for (int s = 0; s < segs; s++) {
                double t0 = a0 + s * da;
                double t1 = a0 + (s + 1) * da;
                float c0 = (float) Math.cos(t0), s0 = (float) Math.sin(t0);
                float c1 = (float) Math.cos(t1), s1 = (float) Math.sin(t1);
                vc.addVertexWith2DPose(pose, cx + c0 * rOut, cy + s0 * rOut).setColor(argb);
                vc.addVertexWith2DPose(pose, cx + c0 * rIn,  cy + s0 * rIn ).setColor(argb);
                vc.addVertexWith2DPose(pose, cx + c1 * rIn,  cy + s1 * rIn ).setColor(argb);
                vc.addVertexWith2DPose(pose, cx + c1 * rOut, cy + s1 * rOut).setColor(argb);
            }
        }
    }
}
