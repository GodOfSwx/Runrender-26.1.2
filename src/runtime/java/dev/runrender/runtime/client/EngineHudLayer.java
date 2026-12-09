package dev.runrender.runtime.client;

import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.Locale;

/**
 * Compact bottom-right Skill Engine HUD displaying slot index, selected skill, keybinds,
 * energy gauge, cooldown timer, and charge progress bar.
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class EngineHudLayer {
    private static final Identifier LAYER_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_hud");
    private static final int BOX_W = 176;
    private static final int BOX_H = 44;

    private EngineHudLayer() {}

    @SubscribeEvent
    public static void registerGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.HOTBAR, LAYER_ID, (g, delta) -> extractHud(g));
    }

    private static void extractHud(GuiGraphicsExtractor g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        EnginePayloads.HudSync hud = EngineClientState.current();
        if ((!EngineClientState.hasSync() && !hud.charging())
                || (hud.totalSkills() <= 0 && hud.activeSkillId().isEmpty())) {
            return;
        }

        int sw = g.guiWidth();
        int sh = g.guiHeight();
        EngineTelegraphRenderer.drawReticle(g, mc.font);
        int x = sw - BOX_W - 10;
        int y = sh - BOX_H - 10;

        g.fill(x, y, x + BOX_W, y + BOX_H, 0xCC0D1420);
        g.outline(x, y, BOX_W, BOX_H, hud.charging() ? 0xFF56D4FF : 0x804F739E);

        // Header: [idx/total] Skill Name   [K] [G]
        String castKey = EngineClientInput.CAST_SKILL_KEY.getTranslatedKeyMessage().getString();
        String cycleKey = EngineClientInput.CYCLE_SKILL_KEY.getTranslatedKeyMessage().getString();
        String keyLabel = "[" + castKey + "/" + cycleKey + "]";
        int kw = mc.font.width(keyLabel);

        String slotTag = hud.totalSkills() > 1 ? hud.selectedIndex() + "/" + hud.totalSkills() + " " : "";
        String title = slotTag + Component.translatable(hud.displayName()).getString();
        int maxTitleW = Math.max(24, BOX_W - 16 - kw);
        String fittedTitle = mc.font.plainSubstrByWidth(title, maxTitleW);
        g.text(mc.font, fittedTitle, x + 6, y + 5, 0xFFEAF4FF);
        g.text(mc.font, keyLabel, x + BOX_W - 6 - kw, y + 5, 0xFF7FD9FF);

        // Charge bar OR Cooldown status row
        int barX = x + 6;
        int barW = BOX_W - 12;
        int chargeY = y + 17;
        String cooldownText = "0.0s";
        g.fill(barX, chargeY, barX + barW, chargeY + 5, 0xFF1A2535);
        if (hud.charging()) {
            double max = Math.max(1, hud.maxChargeTicks());
            double ratio = Math.clamp(hud.chargeHeldTicks() / max, 0.0, 1.0);
            double minRatio = Math.clamp(hud.minChargeTicks() / max, 0.0, 1.0);
            int fillW = (int) Math.round(barW * ratio);
            boolean ready = hud.chargeHeldTicks() >= hud.minChargeTicks();
            int fillColor = hud.chargeHeldTicks() >= hud.maxChargeTicks()
                    ? 0xFFB892FF
                    : (ready ? 0xFF4BE8FF : 0xFF6B849E);
            if (fillW > 0) {
                g.fill(barX, chargeY, barX + fillW, chargeY + 5, fillColor);
            }
            int minTickX = barX + (int) Math.round(barW * minRatio);
            g.fill(minTickX, chargeY - 1, minTickX + 1, chargeY + 6, 0xFFFFFFFF);
        } else if (hud.recastRemainingTicks() > 0) {
            String recastLabel = String.format(Locale.ROOT, "RECAST %.1fs",
                    hud.recastRemainingTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
            int rw = mc.font.width(recastLabel);
            g.fill(barX, chargeY, barX + barW, chargeY + 5, 0xFF2B233D);
            g.text(mc.font, recastLabel, x + BOX_W - 6 - rw, chargeY - 1, 0xFFF5C96B);
        } else if (hud.cooldownRemainingTicks() > 0 && hud.cooldownTotalTicks() > 0) {
            cooldownText = String.format(Locale.ROOT, "%.1fs",
                    hud.cooldownRemainingTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
            int cdTextW = mc.font.width(cooldownText);
            int cdBarW = Math.max(8, barW - cdTextW - 5);
            double frac = Math.clamp((double) hud.cooldownRemainingTicks() / hud.cooldownTotalTicks(), 0.0, 1.0);
            int cdW = (int) Math.round(cdBarW * frac);
            g.fill(barX, chargeY, barX + cdBarW, chargeY + 5, 0xFF1A2535);
            if (cdW > 0) g.fill(barX, chargeY, barX + cdW, chargeY + 5, 0xFFE88B5A);
            g.text(mc.font, cooldownText, x + BOX_W - 6 - cdTextW, chargeY - 1, 0xFFFFCFA8);
        } else {
            g.fill(barX, chargeY, barX + barW, chargeY + 5, 0xFF1F384C);
        }

        if (hud.maxCharges() > 1) {
            int pipSize = 5;
            int gap = 2;
            int maxPips = Math.min(8, hud.maxCharges());
            for (int c = 0; c < maxPips; c++) {
                int px = barX + c * (pipSize + gap);
                int py = y - 7;
                int fill = c < hud.chargesAvailable() ? 0xFF63E6FF : 0xCC1A2535;
                g.fill(px, py, px + pipSize, py + pipSize, fill);
                g.outline(px, py, pipSize, pipSize, 0xFF4F739E);
            }
        }

        // Energy bar row
        int energyY = y + 26;
        double maxE = Math.max(1.0, hud.maxEnergy());
        double eFrac = Math.clamp(hud.energy() / maxE, 0.0, 1.0);
        int eW = (int) Math.round(barW * eFrac);
        g.fill(barX, energyY, barX + barW, energyY + 4, 0xFF14212F);
        if (eW > 0) g.fill(barX, energyY, barX + eW, energyY + 4, 0xFF3AD0E6);

        String eText = String.format(Locale.ROOT, "%.0f/%.0f", hud.energy(), hud.maxEnergy());
        g.text(mc.font, eText, x + 6, y + 33, 0xFF9AC5DC);
        String feedbackKey = EngineClientState.activeFeedbackKey();
        if (hud.charging()) {
            double p = Math.clamp((double) hud.chargeHeldTicks() / Math.max(1, hud.maxChargeTicks()), 0.0, 1.0);
            String pct = Math.round(p * 100.0) + "%";
            g.text(mc.font, pct, x + BOX_W - 6 - mc.font.width(pct), y + 33, 0xFFCCF6FF);
        } else if (hud.channeling()) {
            String tag = "CHAN";
            g.text(mc.font, tag, x + BOX_W - 6 - mc.font.width(tag), y + 33, 0xFF7CE8FF);
        } else if (!hud.activeSustainedSkillId().isEmpty() && hud.activeSustainedSkillId().equals(hud.activeSkillId())) {
            String tag = "ACTIVE";
            g.text(mc.font, tag, x + BOX_W - 6 - mc.font.width(tag), y + 33, 0xFF8EF5A5);
        } else if (hud.comboStep() > 0) {
            String tag = "C" + (hud.comboStep() + 1);
            g.text(mc.font, tag, x + BOX_W - 6 - mc.font.width(tag), y + 33, 0xFFF5C96B);
        } else if (hud.shieldPotency() > 0.0) {
            String shText = hud.shieldPotency() >= 1.0
                    ? String.format(Locale.ROOT, "SHD %.0f", hud.shieldPotency())
                    : String.format(Locale.ROOT, "SHD %.1f", hud.shieldPotency());
            g.text(mc.font, shText, x + BOX_W - 6 - mc.font.width(shText), y + 33, 0xFF7CE8FF);
        } else if (!feedbackKey.isEmpty()) {
            Component fb = "skill.runrender.feedback.cooldown".equals(feedbackKey)
                    ? Component.translatable(feedbackKey, cooldownText)
                    : Component.translatable(feedbackKey);
            int fw = mc.font.width(fb);
            g.text(mc.font, fb, x + BOX_W - 6 - Math.min(fw, barW - 44), y + 33, 0xFFFFB28A);
        }
    }
}
