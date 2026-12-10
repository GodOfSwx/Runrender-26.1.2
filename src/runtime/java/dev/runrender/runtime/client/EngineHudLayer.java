package dev.runrender.runtime.client;

import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.List;
import java.util.Locale;

/**
 * Unified bottom-right Obsidian Combat Dock HUD supporting 5-7 active skills and up to 10 passive
 * micro-gems simultaneously, paired with custom procedural pixel-art RPG icons, a clean side-by-side
 * energy bar, compact keycap badges, floating shield/debuff pills, ephemeral combat toasts, and a
 * minimal crosshair charge/channel bar. Uses pure {@link GuiGraphicsExtractor} primitives (Iris-safe).
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class EngineHudLayer {
    private static final Identifier LAYER_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_hud");

    private static final int ACTIVE_TILE = 28;
    private static final int ACTIVE_GAP = 4;
    private static final int PASSIVE_TILE = 16;
    private static final int PASSIVE_GAP = 3;
    private static final int PANEL_PAD_X = 7;
    private static final int PANEL_PAD_Y = 6;
    private static final int HEADER_H = 11;
    private static final int ENERGY_ROW_H = 9;
    private static final int MIN_INNER_W = 188;
    private static final int MARGIN = 10;

    private static final int[] PASSIVE_PALETTE = {
            0xFF5EEAD4, 0xFFFDE047, 0xFF7DD3FC, 0xFF60A5FA, 0xFFF87171,
            0xFFA78BFA, 0xFF34D399, 0xFFFBBF24, 0xFFF472B6, 0xFF38BDF8
    };

    // Cached state for allocation-light steady-state frames
    private static EnginePayloads.DockSync cachedDock;
    private static EnginePayloads.HudSync cachedHud;
    private static long cachedGameTime = Long.MIN_VALUE;
    private static final String[] activeSlotNumbers = new String[EnginePayloads.MAX_DOCK_ACTIVE_SLOTS];
    private static final String[] activeTimerLabels = new String[EnginePayloads.MAX_DOCK_ACTIVE_SLOTS];
    private static final String[] activeChargeLabels = new String[EnginePayloads.MAX_DOCK_ACTIVE_SLOTS];
    private static final int[] activeAccents = new int[EnginePayloads.MAX_DOCK_ACTIVE_SLOTS];
    private static final String[] passiveIcdLabels = new String[EnginePayloads.MAX_DOCK_PASSIVE_SLOTS];
    private static final int[] passiveColors = new int[EnginePayloads.MAX_DOCK_PASSIVE_SLOTS];
    private static String cachedSelectedName = "";
    private static String cachedCastKey = "K";
    private static String cachedCycleKey = "G";
    private static String cachedEnergyLabel = "0/100";
    private static String cachedShieldLabel = "";
    private static EnginePayloads.CombatToast cachedToastRef;
    private static String cachedToastLabel = "";
    private static double displayedEnergy = -1.0;
    private static double displayedCharge = 0.0;

    private EngineHudLayer() {}

    @SubscribeEvent
    public static void registerGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.HOTBAR, LAYER_ID,
                (g, delta) -> extractHud(g, delta.getGameTimeDeltaTicks()));
    }

    private static void extractHud(GuiGraphicsExtractor g, float deltaTicks) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        EnginePayloads.HudSync hud = EngineClientState.current();
        EnginePayloads.DockSync dock = EngineClientState.dock();
        if ((!EngineClientState.hasSync() && !hud.charging())
                || (hud.totalSkills() <= 0 && hud.activeSkillId().isEmpty() && dock.activeSlots().isEmpty())) {
            return;
        }

        long gameTime = mc.level.getGameTime();
        long nowMs = System.currentTimeMillis();
        refreshCachesIfNeeded(hud, dock, gameTime);

        // Smooth frame-rate-independent bar interpolation (zero heap alloc)
        double lerpAlpha = Math.clamp(deltaTicks * 0.45, 0.08, 1.0);
        if (displayedEnergy < 0.0 || Math.abs(displayedEnergy - hud.energy()) > hud.maxEnergy() * 0.6) {
            displayedEnergy = hud.energy();
        } else {
            displayedEnergy += (hud.energy() - displayedEnergy) * lerpAlpha;
        }
        double targetCharge = hud.charging()
                ? Math.clamp((double) hud.chargeHeldTicks() / Math.max(1, hud.maxChargeTicks()), 0.0, 1.0)
                : 0.0;
        if (!hud.charging()) {
            displayedCharge = 0.0;
        } else {
            displayedCharge += (targetCharge - displayedCharge) * Math.clamp(deltaTicks * 0.55, 0.15, 1.0);
        }

        Font font = mc.font;
        EngineTelegraphRenderer.drawReticle(g, font);
        drawReticleActionBar(g, font, hud);

        List<EnginePayloads.ActiveSlotHud> slots = dock.activeSlots();
        int slotCount = Math.min(EnginePayloads.MAX_DOCK_ACTIVE_SLOTS, slots.size());
        boolean fallbackSingle = slotCount == 0;
        int visualSlots = fallbackSingle ? 1 : slotCount;

        int slotsStripW = visualSlots * ACTIVE_TILE + Math.max(0, visualSlots - 1) * ACTIVE_GAP;
        boolean hasLeftOverflow = !fallbackSingle && dock.windowOffset() > 0;
        boolean hasRightOverflow = !fallbackSingle && (dock.windowOffset() + slotCount) < dock.totalSkills();
        int leftArrowSpace = hasLeftOverflow ? 9 : 0;
        int rightArrowSpace = hasRightOverflow ? 9 : 0;
        int activeRowW = slotsStripW + leftArrowSpace + rightArrowSpace;

        List<EnginePayloads.PassiveSlotHud> passives = dock.passives();
        int passiveCount = Math.min(EnginePayloads.MAX_DOCK_PASSIVE_SLOTS, passives.size());
        int passiveStripW = passiveCount > 0
                ? passiveCount * PASSIVE_TILE + (passiveCount - 1) * PASSIVE_GAP
                : 0;

        int innerW = Math.max(MIN_INNER_W, Math.max(activeRowW, passiveStripW));
        int panelW = innerW + PANEL_PAD_X * 2;

        // Compute exact panel height from rows inside the unified obsidian frame
        int innerH = HEADER_H + 4 + ENERGY_ROW_H + 5 + ACTIVE_TILE;
        if (passiveCount > 0) {
            innerH += PASSIVE_TILE + 4;
        }
        int panelH = innerH + PANEL_PAD_Y * 2;

        int sw = g.guiWidth();
        int sh = g.guiHeight();
        int panelRight = sw - MARGIN;
        int panelLeft = panelRight - panelW;
        int panelBottom = sh - MARGIN;
        int panelTop = panelBottom - panelH;

        // Determine selected skill accent & cost for coherent frame tinting
        double selectedCost = 0.0;
        int selectedAccent = SkillIconRenderer.accentForSkill(hud.activeSkillId(), EnginePayloads.MODE_INSTANT);
        if (!fallbackSingle) {
            for (int i = 0; i < slotCount; i++) {
                if ((dock.windowOffset() + i) == dock.selectedIndex()) {
                    selectedCost = slots.get(i).energyCost();
                    selectedAccent = activeAccents[i];
                    break;
                }
            }
        }

        // 0) Unified Obsidian Glass Panel
        drawObsidianPanel(g, panelLeft, panelTop, panelW, panelH, selectedAccent);

        int innerLeft = panelLeft + PANEL_PAD_X;
        int innerRight = panelRight - PANEL_PAD_X;
        int cursorY = panelTop + PANEL_PAD_Y;

        // 1) Header Row inside panel: accent dot + skill name (or feedback) + compact keycap pills
        drawHeaderRow(g, font, innerLeft, innerRight, cursorY, hud, selectedAccent);
        cursorY += HEADER_H + 4;

        // 2) Energy Bar Row inside panel: recessed gradient bar (left) + clean numeric readout (right)
        drawEnergyRow(g, font, innerLeft, innerRight, cursorY, hud.maxEnergy(), selectedCost);
        cursorY += ENERGY_ROW_H + 4;

        // 3) Optional Passive Micro-Gem Strip inside panel (right-aligned)
        if (passiveCount > 0) {
            int pStartX = innerRight - passiveStripW;
            for (int i = 0; i < passiveCount; i++) {
                drawPassiveGem(g, font, pStartX + i * (PASSIVE_TILE + PASSIVE_GAP), cursorY,
                        i, passives.get(i), nowMs);
            }
            cursorY += PASSIVE_TILE + 4;
        } else {
            cursorY += 1;
        }

        // 4) Active Skill Tiles Row inside panel (centered cleanly within innerW)
        int rowOriginX = innerLeft + (innerW - activeRowW) / 2;
        int activeStartX = rowOriginX + leftArrowSpace;
        if (hasLeftOverflow) {
            drawOverflowChevron(g, rowOriginX + 2, cursorY + ACTIVE_TILE / 2, true);
        }
        if (hasRightOverflow) {
            drawOverflowChevron(g, activeStartX + slotsStripW + 3, cursorY + ACTIVE_TILE / 2, false);
        }

        if (fallbackSingle) {
            drawFallbackSingleTile(g, activeStartX, cursorY, hud, selectedAccent);
        } else {
            for (int i = 0; i < slotCount; i++) {
                EnginePayloads.ActiveSlotHud slot = slots.get(i);
                boolean selected = (dock.windowOffset() + i) == dock.selectedIndex();
                int tx = activeStartX + i * (ACTIVE_TILE + ACTIVE_GAP);
                drawActiveTile(g, font, tx, cursorY, i, slot, selected, hud.energy(), gameTime, nowMs);
            }
        }

        // 5) Floating Status Pills (Shield + CC/Lock) cleanly above the panel top-right
        int floatY = panelTop - 15;
        boolean drewPills = drawFloatingStatusPills(g, font, panelRight, floatY, hud, dock.statusFlags());

        // 6) Ephemeral Combat Toast cleanly above floating pills
        EnginePayloads.CombatToast toast = EngineClientState.activeToast();
        if (toast != null) {
            int toastY = drewPills ? floatY - 15 : floatY;
            drawCombatToast(g, font, panelRight, toastY, panelW, toast);
        }
    }

    private static void drawObsidianPanel(GuiGraphicsExtractor g, int x, int y, int w, int h, int accent) {
        // Soft outer drop shadow
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0x7002050A);
        // Deep beveled obsidian gradient backdrop
        g.fillGradient(x, y, x + w, y + h, 0xDC0F1826, 0xEC080D16);
        // Subtle metallic outer border
        g.outline(x, y, w, h, 0xB83C5674);
        // Top specular rim highlight
        g.fill(x + 2, y + 1, x + w - 2, y + 2, 0x369CD8FF);
        // Subtle inner bottom shadow
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0x6602050A);
        // 4 subtle corner rivets tinted toward selected skill accent
        int corner = (accent & 0x00FFFFFF) | 0xBB000000;
        g.fill(x, y, x + 2, y + 2, corner);
        g.fill(x + w - 2, y, x + w, y + 2, corner);
        g.fill(x, y + h - 2, x + 2, y + h, 0x994B6A8C);
        g.fill(x + w - 2, y + h - 2, x + w, y + h, 0x994B6A8C);
    }

    private static void drawHeaderRow(
            GuiGraphicsExtractor g, Font font, int left, int right, int y,
            EnginePayloads.HudSync hud, int selectedAccent
    ) {
        // Right side: compact keycap pills [M4] [R]
        int cursorRight = right;
        cursorRight = drawKeycap(g, font, cursorRight, y, cachedCycleKey);
        cursorRight -= 3;
        cursorRight = drawKeycap(g, font, cursorRight, y, cachedCastKey);

        int maxLeftW = Math.max(40, cursorRight - left - 6);
        String fbKey = EngineClientState.activeFeedbackKey();
        if (!fbKey.isEmpty()) {
            String fbText = "skill.runrender.feedback.cooldown".equals(fbKey)
                    ? Component.translatable(fbKey, formatSeconds(hud.cooldownRemainingTicks())).getString()
                    : Component.translatable(fbKey).getString();
            String fitted = font.plainSubstrByWidth(fbText, maxLeftW);
            g.fill(left, y + 3, left + 3, y + 8, 0xFFFF8A65);
            g.text(font, fitted, left + 6, y + 1, 0xFFFFB28A);
            return;
        }

        // Accent diamond/bar beside skill title
        g.fill(left, y + 2, left + 2, y + 9, selectedAccent);
        String fittedName = font.plainSubstrByWidth(cachedSelectedName, Math.max(24, maxLeftW - 6));
        g.text(font, fittedName, left + 5, y + 1, 0xFFF0F7FF);
    }

    private static int drawKeycap(GuiGraphicsExtractor g, Font font, int rightX, int y, String keyText) {
        float scale = 0.78f;
        int scaledTextW = Math.max(6, Math.round(font.width(keyText) * scale));
        int capW = scaledTextW + 6;
        int capX = rightX - capW;
        g.fillGradient(capX, y, rightX, y + HEADER_H, 0xE61D2E46, 0xE6121D2E);
        g.outline(capX, y, capW, HEADER_H, 0xAA4D7399);
        g.fill(capX + 1, y + HEADER_H - 2, rightX - 1, y + HEADER_H - 1, 0x5504080F);
        drawScaledText(g, font, keyText, capX + 3, y + 2, scale, 0xFFB8E8FF);
        return capX;
    }

    private static void drawEnergyRow(
            GuiGraphicsExtractor g, Font font, int left, int right, int y, double maxEnergy, double selectedCost
    ) {
        double maxE = Math.max(1.0, maxEnergy);
        double frac = Math.clamp(displayedEnergy / maxE, 0.0, 1.0);
        boolean enough = selectedCost <= 0.0 || displayedEnergy + 0.5 >= selectedCost;

        float numScale = 0.80f;
        int numW = Math.round(font.width(cachedEnergyLabel) * numScale);
        int barW = Math.max(48, (right - left) - numW - 6);
        int barY = y + 2;
        int barH = 5;

        // Recessed trough
        g.fill(left, barY, left + barW, barY + barH, 0xFF0A111B);
        g.outline(left, barY, barW, barH, enough ? 0x99385573 : 0xCCC95462);

        int innerBarW = barW - 2;
        int fillW = (int) Math.round(innerBarW * frac);
        if (fillW > 0) {
            int topCol = enough ? 0xFF56E8FF : 0xFFE66474;
            int botCol = enough ? 0xFF1D8AB0 : 0xFF9C2C3A;
            g.fillGradient(left + 1, barY + 1, left + 1 + fillW, barY + barH - 1, topCol, botCol);
        }

        // Crisp cost marker notch on the bar
        if (selectedCost > 0.0 && selectedCost < maxE) {
            int notchX = left + 1 + (int) Math.round(innerBarW * (selectedCost / maxE));
            g.fill(notchX, barY - 1, notchX + 1, barY + barH + 1, 0xE6FFFFFF);
        }

        // Side-by-side numeric readout (zero overlap with the bar!)
        int numColor = enough ? 0xFFC2E2F2 : 0xFFFF9CA8;
        drawScaledText(g, font, cachedEnergyLabel, right - numW, y + 1, numScale, numColor);
    }

    private static void drawActiveTile(
            GuiGraphicsExtractor g, Font font, int x, int y, int idx,
            EnginePayloads.ActiveSlotHud slot, boolean selected,
            double energy, long gameTime, long nowMs
    ) {
        boolean onCooldown = slot.cooldownRemainingTicks() > 0 && slot.chargesAvailable() <= 0;
        boolean rechargingPip = slot.cooldownRemainingTicks() > 0 && slot.chargesAvailable() > 0;
        long recastRem = slot.recastExpiresServerTick() > gameTime ? slot.recastExpiresServerTick() - gameTime : 0L;
        long comboRem = slot.comboExpiresServerTick() > gameTime ? slot.comboExpiresServerTick() - gameTime : 0L;
        boolean comboActive = slot.comboStep() > 0 && slot.comboTotalSteps() > 1 && comboRem > 0L;
        boolean insufficientEnergy = !slot.sustaining() && slot.energyCost() > 0.0 && energy + 1.0e-6 < slot.energyCost();

        int accent = activeAccents[idx];
        int bgTop = selected ? 0xF0223E60 : (insufficientEnergy ? 0xD8111622 : 0xE6141F30);
        int bgBot = selected ? 0xF0101F34 : 0xE60A101B;
        int border = selected ? 0xFF6BE6FF : 0xA63B5470;

        if (slot.sustaining()) {
            boolean pulse = ((nowMs / 420L) & 1L) == 0L;
            border = pulse ? 0xFF5AE89C : 0xCC34B570;
        } else if (recastRem > 0L) {
            boolean pulse = ((nowMs / 320L) & 1L) == 0L;
            border = pulse ? 0xFFF5C96B : 0xCCD19E3E;
        } else if (insufficientEnergy && !selected) {
            border = 0xAAEF5A6A;
        }

        // Recessed bevel slot well
        g.fillGradient(x, y, x + ACTIVE_TILE, y + ACTIVE_TILE, bgTop, bgBot);
        g.outline(x, y, ACTIVE_TILE, ACTIVE_TILE, border);

        // Selected luminous top accent bar
        if (selected) {
            g.fill(x + 1, y + 1, x + ACTIVE_TILE - 1, y + 2, 0xCC9AF0FF);
        }

        // Custom 12x12 pixel-art RPG icon centered cleanly
        boolean dimIcon = onCooldown || insufficientEnergy;
        SkillIconRenderer.drawSkillIcon(g,
                x + (ACTIVE_TILE - SkillIconRenderer.ICON_SIZE) / 2,
                y + (ACTIVE_TILE - SkillIconRenderer.ICON_SIZE) / 2,
                slot.skillId(), slot.castMode(), accent, dimIcon);

        // Micro-scaled slot number tucked neatly at top-left
        String num = activeSlotNumbers[idx];
        if (num != null) {
            drawScaledText(g, font, num, x + 2, y + 2, 0.65f, selected ? 0xFFD8F3FF : 0xFF7B93AB);
        }

        // State overlays (clean, non-crowded)
        if (slot.sustaining()) {
            int dotCol = ((nowMs / 360L) & 1L) == 0L ? 0xFF5AE89C : 0xFF2A8A59;
            g.fill(x + ACTIVE_TILE - 5, y + 2, x + ACTIVE_TILE - 2, y + 5, dotCol);
            g.fill(x + 2, y + ACTIVE_TILE - 3, x + ACTIVE_TILE - 2, y + ACTIVE_TILE - 1, 0xFF5AE89C);
        } else if (recastRem > 0L) {
            g.fill(x + 1, y + ACTIVE_TILE - 8, x + ACTIVE_TILE - 1, y + ACTIVE_TILE - 1, 0xD8291F0B);
            String rt = activeTimerLabels[idx];
            if (rt != null && !rt.isEmpty()) {
                int rw = Math.round(font.width(rt) * 0.72f);
                drawScaledText(g, font, rt, x + (ACTIVE_TILE - rw) / 2, y + ACTIVE_TILE - 7, 0.72f, 0xFFFEF08A);
            }
        } else if (comboActive) {
            int totalSteps = Math.min(5, slot.comboTotalSteps());
            int segGap = 1;
            int totalW = ACTIVE_TILE - 6;
            int segW = Math.max(3, (totalW - (totalSteps - 1) * segGap) / totalSteps);
            int startSegX = x + (ACTIVE_TILE - (totalSteps * segW + (totalSteps - 1) * segGap)) / 2;
            int segY = y + ACTIVE_TILE - 4;
            for (int s = 0; s < totalSteps; s++) {
                int sx = startSegX + s * (segW + segGap);
                int col = s < slot.comboStep() ? 0xFFF5C96B : 0xFF243347;
                g.fill(sx, segY, sx + segW, segY + 2, col);
            }
        } else if (onCooldown && slot.cooldownTotalTicks() > 0) {
            double frac = Math.clamp((double) slot.cooldownRemainingTicks() / slot.cooldownTotalTicks(), 0.0, 1.0);
            int sweepH = (int) Math.round((ACTIVE_TILE - 2) * frac);
            if (sweepH > 0) {
                g.fill(x + 1, y + ACTIVE_TILE - 1 - sweepH, x + ACTIVE_TILE - 1, y + ACTIVE_TILE - 1, 0xC4070C14);
            }
            String cdText = activeTimerLabels[idx];
            if (cdText != null && !cdText.isEmpty()) {
                int cw = font.width(cdText);
                g.text(font, cdText, x + (ACTIVE_TILE - cw) / 2, y + 10, 0xFFFFD8B0);
            }
        } else if (rechargingPip && slot.cooldownTotalTicks() > 0) {
            double frac = Math.clamp(1.0 - (double) slot.cooldownRemainingTicks() / slot.cooldownTotalTicks(), 0.0, 1.0);
            int fillW = (int) Math.round((ACTIVE_TILE - 4) * frac);
            g.fill(x + 2, y + ACTIVE_TILE - 3, x + ACTIVE_TILE - 2, y + ACTIVE_TILE - 2, 0xFF1A2535);
            if (fillW > 0) {
                g.fill(x + 2, y + ACTIVE_TILE - 3, x + 2 + fillW, y + ACTIVE_TILE - 2, 0xFF63E6FF);
            }
        } else if (insufficientEnergy) {
            g.fill(x + ACTIVE_TILE - 4, y + 2, x + ACTIVE_TILE - 2, y + 4, 0xFFFB7185);
        }

        // Bottom-right micro charge counter for multi-charge skills
        if (slot.maxCharges() > 1) {
            String ch = activeChargeLabels[idx];
            if (ch != null && !ch.isEmpty()) {
                int cw = Math.round(font.width(ch) * 0.72f);
                g.fill(x + ACTIVE_TILE - cw - 3, y + ACTIVE_TILE - 8, x + ACTIVE_TILE - 1, y + ACTIVE_TILE - 1, 0xCC09111C);
                drawScaledText(g, font, ch, x + ACTIVE_TILE - cw - 2, y + ACTIVE_TILE - 7, 0.72f,
                        slot.chargesAvailable() > 0 ? 0xFFA5F3FC : 0xFF94A3B8);
            }
        }
    }

    private static void drawFallbackSingleTile(
            GuiGraphicsExtractor g, int x, int y, EnginePayloads.HudSync hud, int accent
    ) {
        g.fillGradient(x, y, x + ACTIVE_TILE, y + ACTIVE_TILE, 0xF0223E60, 0xF0101F34);
        g.outline(x, y, ACTIVE_TILE, ACTIVE_TILE, hud.charging() ? 0xFF56D4FF : 0xFF6BE6FF);
        SkillIconRenderer.drawSkillIcon(g,
                x + (ACTIVE_TILE - SkillIconRenderer.ICON_SIZE) / 2,
                y + (ACTIVE_TILE - SkillIconRenderer.ICON_SIZE) / 2,
                hud.activeSkillId(), EnginePayloads.MODE_INSTANT, accent, false);
    }

    private static void drawPassiveGem(
            GuiGraphicsExtractor g, Font font, int x, int y, int idx,
            EnginePayloads.PassiveSlotHud passive, long nowMs
    ) {
        boolean onIcd = passive.icdRemainingTicks() > 0 && passive.icdTotalTicks() > 0;
        float flash = EngineClientState.passiveFlashAlpha(passive.passiveId(), nowMs);
        int accent = passiveColors[idx];
        int border = flash > 0.05f ? 0xFFFFFFFF : (onIcd ? 0x8864748B : ((accent & 0x00FFFFFF) | 0xBB000000));
        int bgTop = flash > 0.05f ? 0xEE23465C : 0xE0142030;
        int bgBot = 0xE00A101B;

        g.fillGradient(x, y, x + PASSIVE_TILE, y + PASSIVE_TILE, bgTop, bgBot);
        g.outline(x, y, PASSIVE_TILE, PASSIVE_TILE, border);

        SkillIconRenderer.drawPassiveIcon(g,
                x + (PASSIVE_TILE - SkillIconRenderer.PASSIVE_ICON_SIZE) / 2,
                y + (PASSIVE_TILE - SkillIconRenderer.PASSIVE_ICON_SIZE) / 2,
                passive.passiveId(), accent, onIcd);

        if (onIcd) {
            double frac = Math.clamp((double) passive.icdRemainingTicks() / passive.icdTotalTicks(), 0.0, 1.0);
            int h = (int) Math.round((PASSIVE_TILE - 2) * frac);
            if (h > 0) {
                g.fill(x + 1, y + PASSIVE_TILE - 1 - h, x + PASSIVE_TILE - 1, y + PASSIVE_TILE - 1, 0xBC070C14);
            }
            String icdText = passiveIcdLabels[idx];
            if (icdText != null && !icdText.isEmpty()) {
                int iw = Math.round(font.width(icdText) * 0.72f);
                drawScaledText(g, font, icdText, x + (PASSIVE_TILE - iw) / 2, y + 5, 0.72f, 0xFFF1F5F9);
            }
        }
    }

    private static boolean drawFloatingStatusPills(
            GuiGraphicsExtractor g, Font font, int rightX, int y,
            EnginePayloads.HudSync hud, int statusFlags
    ) {
        int cursorRight = rightX;
        boolean drewAny = false;

        String ccText = resolveStatusBadge(statusFlags);
        if (!ccText.isEmpty()) {
            int pw = font.width(ccText) + 8;
            int px = cursorRight - pw;
            g.fillGradient(px, y, cursorRight, y + 12, 0xE642141E, 0xE6280B12);
            g.outline(px, y, pw, 12, 0xFFFF6E7A);
            g.text(font, ccText, px + 4, y + 2, 0xFFFECDD3);
            cursorRight = px - 4;
            drewAny = true;
        }

        if (hud.shieldPotency() > 0.0 && !cachedShieldLabel.isEmpty()) {
            int sw = font.width(cachedShieldLabel) + 8;
            int sx = cursorRight - sw;
            g.fillGradient(sx, y, cursorRight, y + 12, 0xE6122E42, 0xE60B1D2B);
            g.outline(sx, y, sw, 12, 0xFF58D8FF);
            g.text(font, cachedShieldLabel, sx + 4, y + 2, 0xFFBAE6FD);
            drewAny = true;
        }
        return drewAny;
    }

    private static void drawCombatToast(
            GuiGraphicsExtractor g, Font font, int rightX, int y, int maxW, EnginePayloads.CombatToast toast
    ) {
        if (toast != cachedToastRef) {
            cachedToastRef = toast;
            cachedToastLabel = formatToastLabel(toast);
        }
        if (cachedToastLabel.isEmpty()) return;
        String text = font.plainSubstrByWidth(cachedToastLabel, Math.max(80, maxW - 10));
        int tw = font.width(text) + 10;
        int tx = rightX - tw;
        int bgTop, bgBot, border, fg;
        if (toast.kind() == EnginePayloads.TOAST_REACTION) {
            bgTop = 0xEA2B194C; bgBot = 0xEA170D2C; border = 0xFFC084FC; fg = 0xFFF3E8FF;
        } else if (toast.kind() == EnginePayloads.TOAST_PASSIVE) {
            bgTop = 0xE6103235; bgBot = 0xE60A1E21; border = 0xFF5EEAD4; fg = 0xFFCCFBF1;
        } else {
            bgTop = 0xEA3B1F14; bgBot = 0xEA22110B; border = 0xFFF59E0B; fg = 0xFFFEF3C7;
        }
        g.fillGradient(tx, y, rightX, y + 12, bgTop, bgBot);
        g.outline(tx, y, tw, 12, border);
        g.text(font, text, tx + 5, y + 2, fg);
    }

    private static void drawReticleActionBar(GuiGraphicsExtractor g, Font font, EnginePayloads.HudSync hud) {
        if (!hud.charging() && !hud.channeling()) return;
        int cx = g.guiWidth() / 2;
        int cy = g.guiHeight() / 2 + 14;
        int barW = 74;
        int bx = cx - barW / 2;

        g.fill(bx - 1, cy - 1, bx + barW + 1, cy + 6, 0x8002050A);
        g.fill(bx, cy, bx + barW, cy + 5, 0xDE0B121E);
        if (hud.charging()) {
            double max = Math.max(1, hud.maxChargeTicks());
            double minFrac = Math.clamp(hud.minChargeTicks() / max, 0.0, 1.0);
            int fillW = (int) Math.round((barW - 2) * Math.clamp(displayedCharge, 0.0, 1.0));
            boolean ready = hud.chargeHeldTicks() >= hud.minChargeTicks();
            int fillCol = hud.chargeHeldTicks() >= hud.maxChargeTicks()
                    ? 0xFFC084FC
                    : (ready ? 0xFF56E8FF : 0xFF6B849E);
            g.outline(bx, cy, barW, 5, fillCol);
            if (fillW > 0) g.fill(bx + 1, cy + 1, bx + 1 + fillW, cy + 4, fillCol);
            int minX = bx + 1 + (int) Math.round((barW - 2) * minFrac);
            g.fill(minX, cy - 1, minX + 1, cy + 6, 0xFFFFFFFF);
        } else {
            g.outline(bx, cy, barW, 5, 0xFF7CE8FF);
            double eFrac = Math.clamp(displayedEnergy / Math.max(1.0, hud.maxEnergy()), 0.0, 1.0);
            int fillW = (int) Math.round((barW - 2) * eFrac);
            if (fillW > 0) g.fill(bx + 1, cy + 1, bx + 1 + fillW, cy + 4, 0xFF7CE8FF);
        }
    }

    private static void drawOverflowChevron(GuiGraphicsExtractor g, int x, int midY, boolean left) {
        int col = 0xCC7FA8C9;
        if (left) {
            g.fill(x + 2, midY - 3, x + 3, midY - 2, col);
            g.fill(x + 1, midY - 2, x + 2, midY - 1, col);
            g.fill(x, midY - 1, x + 1, midY + 1, col);
            g.fill(x + 1, midY + 1, x + 2, midY + 2, col);
            g.fill(x + 2, midY + 2, x + 3, midY + 3, col);
        } else {
            g.fill(x, midY - 3, x + 1, midY - 2, col);
            g.fill(x + 1, midY - 2, x + 2, midY - 1, col);
            g.fill(x + 2, midY - 1, x + 3, midY + 1, col);
            g.fill(x + 1, midY + 1, x + 2, midY + 2, col);
            g.fill(x, midY + 2, x + 1, midY + 3, col);
        }
    }

    private static void drawScaledText(
            GuiGraphicsExtractor g, Font font, String text, int x, int y, float scale, int color
    ) {
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(scale, scale);
        g.text(font, text, 0, 0, color);
        pose.popMatrix();
    }

    private static void refreshCachesIfNeeded(
            EnginePayloads.HudSync hud, EnginePayloads.DockSync dock, long gameTime
    ) {
        boolean dockChanged = dock != cachedDock;
        boolean hudChanged = hud != cachedHud;
        boolean tickChanged = gameTime != cachedGameTime;
        if (!dockChanged && !hudChanged && !tickChanged) return;

        if (hudChanged) {
            cachedHud = hud;
            cachedCastKey = shortKeyLabel(EngineClientInput.CAST_SKILL_KEY);
            cachedCycleKey = shortKeyLabel(EngineClientInput.CYCLE_SKILL_KEY);
            cachedSelectedName = Component.translatable(hud.displayName()).getString();
            cachedEnergyLabel = String.format(Locale.ROOT, "%.0f/%.0f", hud.energy(), hud.maxEnergy());
            cachedShieldLabel = hud.shieldPotency() > 0.0
                    ? (hud.shieldPotency() >= 1.0
                            ? String.format(Locale.ROOT, "SHD %.0f", hud.shieldPotency())
                            : String.format(Locale.ROOT, "SHD %.1f", hud.shieldPotency()))
                    : "";
        }

        if (dockChanged) {
            cachedDock = dock;
            var slots = dock.activeSlots();
            int n = Math.min(EnginePayloads.MAX_DOCK_ACTIVE_SLOTS, slots.size());
            for (int i = 0; i < n; i++) {
                var s = slots.get(i);
                activeSlotNumbers[i] = Integer.toString(dock.windowOffset() + i + 1);
                activeChargeLabels[i] = s.maxCharges() > 1 ? Integer.toString(s.chargesAvailable()) : "";
                activeAccents[i] = SkillIconRenderer.accentForSkill(s.skillId(), s.castMode());
            }
            var passives = dock.passives();
            int pn = Math.min(EnginePayloads.MAX_DOCK_PASSIVE_SLOTS, passives.size());
            for (int i = 0; i < pn; i++) {
                var p = passives.get(i);
                passiveColors[i] = PASSIVE_PALETTE[Math.floorMod(p.passiveId().hashCode(), PASSIVE_PALETTE.length)];
                passiveIcdLabels[i] = p.icdRemainingTicks() > 0
                        ? formatWholeSeconds(p.icdRemainingTicks()) : "";
            }
        }

        if (dockChanged || tickChanged) {
            cachedGameTime = gameTime;
            var slots = dock.activeSlots();
            int n = Math.min(EnginePayloads.MAX_DOCK_ACTIVE_SLOTS, slots.size());
            for (int i = 0; i < n; i++) {
                var s = slots.get(i);
                long recastRem = s.recastExpiresServerTick() > gameTime ? s.recastExpiresServerTick() - gameTime : 0L;
                if (recastRem > 0L) {
                    activeTimerLabels[i] = formatShortSeconds(recastRem);
                } else if (s.cooldownRemainingTicks() > 0 && s.chargesAvailable() <= 0) {
                    activeTimerLabels[i] = formatShortSeconds(s.cooldownRemainingTicks());
                } else {
                    activeTimerLabels[i] = "";
                }
            }
        }
    }

    private static String shortKeyLabel(KeyMapping key) {
        if (key == null) return "?";
        return abbreviateKeyName(key.getTranslatedKeyMessage().getString());
    }

    /** Shortens verbose Minecraft key names ("Button 4", "Left Shift", "Right Button") into compact keycaps. */
    static String abbreviateKeyName(String raw) {
        if (raw == null || raw.isBlank()) return "?";
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("button ") || lower.startsWith("mouse ")) {
            String tail = trimmed.substring(trimmed.indexOf(' ') + 1).trim();
            if (!tail.isEmpty() && tail.length() <= 2) return "M" + tail;
        }
        if (lower.equals("left button") || lower.equals("mouse left")) return "LMB";
        if (lower.equals("right button") || lower.equals("mouse right")) return "RMB";
        if (lower.equals("middle button") || lower.equals("mouse middle")) return "MMB";
        if (lower.equals("left shift") || lower.equals("right shift")) return "SHF";
        if (lower.equals("left control") || lower.equals("right control")) return "CTL";
        if (lower.equals("left alt") || lower.equals("right alt")) return "ALT";
        if (lower.equals("space")) return "SPC";
        if (lower.equals("tab")) return "TAB";
        if (trimmed.length() <= 3) return trimmed.toUpperCase(Locale.ROOT);
        return trimmed.substring(0, 3).toUpperCase(Locale.ROOT);
    }

    private static String resolveStatusBadge(int statusFlags) {
        if ((statusFlags & EnginePayloads.STATUS_STUN_BIT) != 0) {
            return Component.translatable("hud.runrender.status.stun").getString();
        }
        if ((statusFlags & EnginePayloads.STATUS_SILENCE_BIT) != 0) {
            return Component.translatable("hud.runrender.status.silence").getString();
        }
        if ((statusFlags & EnginePayloads.STATUS_ROOT_BIT) != 0) {
            return Component.translatable("hud.runrender.status.root").getString();
        }
        if (EngineClientState.isMoveLocked() || EngineClientState.isCastLocked()) {
            return Component.translatable("hud.runrender.status.locked").getString();
        }
        return "";
    }

    private static String formatToastLabel(EnginePayloads.CombatToast toast) {
        String raw = toast.idOrKey();
        if (toast.kind() == EnginePayloads.TOAST_REACTION) {
            String key = toLangKey("reaction", raw);
            String name = Component.translatable(key).getString();
            if (name.equals(key)) name = humanizeId(raw);
            return "⚡ " + name;
        }
        if (toast.kind() == EnginePayloads.TOAST_PASSIVE) {
            String key = toLangKey("passive", raw);
            String name = Component.translatable(key).getString();
            if (name.equals(key)) name = humanizeId(raw);
            return "✦ " + name;
        }
        return Component.translatable(raw).getString();
    }

    private static String toLangKey(String prefix, String id) {
        int colon = id.indexOf(':');
        if (colon > 0 && colon + 1 < id.length()) {
            return prefix + "." + id.substring(0, colon) + "." + id.substring(colon + 1);
        }
        return prefix + ".runrender." + id;
    }

    private static String humanizeId(String id) {
        int colon = id.indexOf(':');
        String tail = colon >= 0 ? id.substring(colon + 1) : id;
        return tail.replace('_', ' ').toUpperCase(Locale.ROOT);
    }

    static String monogramFor(String text) {
        if (text == null || text.isBlank()) return "SK";
        String cleaned = text.trim();
        int colon = cleaned.indexOf(':');
        if (colon >= 0 && !cleaned.contains(" ")) {
            cleaned = cleaned.substring(colon + 1).replace('_', ' ');
        }
        int firstCp = -1;
        int secondCp = -1;
        boolean atWordStart = true;
        for (int i = 0; i < cleaned.length(); ) {
            int cp = cleaned.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || cp == '_' || cp == '-' || cp == '.') {
                atWordStart = true;
                continue;
            }
            if (Character.isLetterOrDigit(cp)) {
                if (firstCp < 0) {
                    firstCp = Character.toUpperCase(cp);
                } else if (atWordStart && secondCp < 0) {
                    secondCp = Character.toUpperCase(cp);
                    break;
                }
                atWordStart = false;
            }
        }
        if (firstCp < 0) return "SK";
        StringBuilder sb = new StringBuilder(2);
        sb.appendCodePoint(firstCp);
        if (secondCp >= 0) sb.appendCodePoint(secondCp);
        return sb.toString();
    }

    private static String formatSeconds(int ticks) {
        return String.format(Locale.ROOT, "%.1fs", Math.max(0, ticks) / ThreeBeatEnvelope.TICKS_PER_SECOND);
    }

    private static String formatShortSeconds(long ticks) {
        double sec = Math.max(0L, ticks) / ThreeBeatEnvelope.TICKS_PER_SECOND;
        if (sec >= 10.0) {
            return Long.toString(Math.round(sec));
        }
        return String.format(Locale.ROOT, "%.1f", sec);
    }

    private static String formatWholeSeconds(int ticks) {
        int sec = (int) Math.ceil(Math.max(0, ticks) / ThreeBeatEnvelope.TICKS_PER_SECOND);
        return Integer.toString(Math.max(1, sec));
    }
}
