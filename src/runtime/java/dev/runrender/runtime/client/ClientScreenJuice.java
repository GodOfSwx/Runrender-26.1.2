package dev.runrender.runtime.client;

import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * Pure {@link GuiGraphicsExtractor} screen-space combat feedback (0 custom shaders, 100% Iris-safe,
 * zero steady-state heap allocation):
 * <ul>
 *     <li><b>Vignette:</b> low-HP heartbeat, CC locks (STUN/ROOT/SILENCE), and active status rim tints.</li>
 *     <li><b>Impact Flash:</b> brief edge-weighted flash on elemental reactions, wall slams, and heavy impacts.</li>
 * </ul>
 * Toggleable anytime via {@code /vdf juice [on|off|toggle]}.
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class ClientScreenJuice {
    private static final Identifier LAYER_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "screen_juice");
    private static final int VIGNETTE_STEPS = 8;

    private static volatile boolean enabled = true;
    private static double timeSec;
    private static float smoothedVignetteAlpha;
    private static int activeVignetteRgb = 0xFF4040;

    private static float flashAgeSec = 10.0f;
    private static float flashDurationSec = 0.16f;
    private static float flashPeakAlpha;
    private static int flashRgb = 0xFFFFFF;
    private static int lastHurtTime;

    private ClientScreenJuice() {}

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
        if (!value) {
            resetTransient();
        }
    }

    public static boolean toggle() {
        setEnabled(!enabled);
        return enabled;
    }

    static void resetTransient() {
        smoothedVignetteAlpha = 0.0f;
        flashAgeSec = 10.0f;
        flashPeakAlpha = 0.0f;
        lastHurtTime = 0;
    }

    /** Triggers a short non-blinding screen flash (clamped for comfort). */
    public static void triggerFlash(int rgb, float peakAlpha, float durationSec) {
        if (!enabled || !Float.isFinite(peakAlpha) || peakAlpha <= 0.005f) return;
        float clampedPeak = Math.clamp(peakAlpha, 0.03f, 0.58f);
        float clampedDur = Math.clamp(Float.isFinite(durationSec) ? durationSec : 0.16f, 0.08f, 0.40f);
        float current = (float) computeFlashAlpha(flashAgeSec, flashDurationSec, flashPeakAlpha);
        if (clampedPeak >= current * 0.75f) {
            flashRgb = rgb & 0xFFFFFF;
            flashPeakAlpha = clampedPeak;
            flashDurationSec = clampedDur;
            flashAgeSec = 0.0f;
        }
    }

    /** Hook called when a combat toast arrives (reaction detonation, wall slam, passive trigger). */
    public static void onCombatToast(EnginePayloads.CombatToast toast) {
        if (!enabled || toast == null) return;
        switch (toast.kind()) {
            case EnginePayloads.TOAST_REACTION -> triggerFlash(0x9CE8FF, 0.48f, 0.19f);
            case EnginePayloads.TOAST_WALL_SLAM -> triggerFlash(0xFFB45A, 0.46f, 0.18f);
            case EnginePayloads.TOAST_PASSIVE -> triggerFlash(0x74F0FF, 0.22f, 0.13f);
            default -> {}
        }
    }

    /** Hook called when a close VFX impact occurs near the local player. */
    public static void onCloseImpact(double impactX, double impactY, double impactZ,
                                     double playerX, double playerY, double playerZ) {
        if (!enabled) return;
        double dx = impactX - playerX, dy = impactY - playerY, dz = impactZ - playerZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > 16.0 * 16.0) return;
        float falloff = (float) (1.0 - Math.sqrt(distSq) / 16.0);
        triggerFlash(0xE8F6FF, 0.34f * falloff * falloff, 0.16f);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        resetTransient();
    }

    @SubscribeEvent
    public static void registerGuiLayers(RegisterGuiLayersEvent event) {
        event.registerBelow(VanillaGuiLayers.HOTBAR, LAYER_ID,
                (g, delta) -> renderJuice(g, delta.getGameTimeDeltaTicks()));
    }

    private static void renderJuice(GuiGraphicsExtractor g, float deltaTicks) {
        if (!enabled) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null || mc.options.hideGui) {
            return;
        }
        float dtSec = Math.clamp(deltaTicks * 0.05f, 0.0f, 0.05f);
        if (!mc.isPaused()) {
            timeSec += dtSec;
            if (flashAgeSec < flashDurationSec) {
                flashAgeSec += dtSec;
            }
        }

        Player player = mc.player;
        int w = g.guiWidth();
        int h = g.guiHeight();
        if (w <= 0 || h <= 0) return;

        // Detect fresh player hurt impulse for crisp hit feedback
        if (player.hurtTime > lastHurtTime && player.hurtTime >= 7) {
            triggerFlash(0xFF3A3A, 0.38f, 0.16f);
        }
        lastHurtTime = player.hurtTime;

        // 1. Determine target Vignette tint & alpha (CC lock > low HP > elemental status on self).
        // Do not mix HudSync.controlLockMask() here: cast-phase lock bits (LOCK_MOVE/AIM/CAST)
        // share bit positions with CC status bits (STUN/SILENCE/ROOT) and must not flash CC vignettes.
        int lockMask = EngineClientState.dock().statusFlags();
        int statusMask = ClientEntityStatusVisuals.getMask(player.getId());

        float targetVigAlpha = 0.0f;
        int targetVigRgb = activeVignetteRgb;

        if ((lockMask & EnginePayloads.STATUS_STUN_BIT) != 0) {
            targetVigAlpha = 0.46f + 0.08f * (float) Math.sin(timeSec * 8.0);
            targetVigRgb = 0xFFC857;
        } else if ((lockMask & EnginePayloads.STATUS_SILENCE_BIT) != 0) {
            targetVigAlpha = 0.40f + 0.07f * (float) Math.sin(timeSec * 6.0);
            targetVigRgb = 0xB873FF;
        } else if ((lockMask & EnginePayloads.STATUS_ROOT_BIT) != 0) {
            targetVigAlpha = 0.36f;
            targetVigRgb = 0x74E6FF;
        }

        float lowHpAlpha = (float) computeLowHpVignette(player.getHealth(), player.getMaxHealth(), timeSec);
        if (lowHpAlpha > targetVigAlpha) {
            targetVigAlpha = lowHpAlpha;
            targetVigRgb = 0xE62E2E;
        }

        if (targetVigAlpha < 0.10f && statusMask != 0) {
            if ((statusMask & EnginePayloads.VISUAL_FROST_BIT) != 0) {
                targetVigAlpha = 0.28f;
                targetVigRgb = 0x80ECFF;
            } else if ((statusMask & EnginePayloads.VISUAL_BURN_BIT) != 0) {
                targetVigAlpha = 0.28f;
                targetVigRgb = 0xFF7B33;
            } else if ((statusMask & EnginePayloads.VISUAL_SHOCK_BIT) != 0) {
                targetVigAlpha = 0.26f;
                targetVigRgb = 0x9CD8FF;
            }
        }

        float vigBlend = Math.clamp(dtSec * 8.0f, 0.08f, 1.0f);
        smoothedVignetteAlpha += (targetVigAlpha - smoothedVignetteAlpha) * vigBlend;
        if (targetVigAlpha > 0.01f) {
            activeVignetteRgb = targetVigRgb;
        }
        if (smoothedVignetteAlpha > 0.008f) {
            drawVignette(g, w, h, activeVignetteRgb, smoothedVignetteAlpha);
        }

        // 2. Impact Flash
        float flashAlpha = (float) computeFlashAlpha(flashAgeSec, flashDurationSec, flashPeakAlpha);
        if (flashAlpha > 0.006f) {
            drawImpactFlash(g, w, h, flashRgb, flashAlpha);
        }
    }

    private static void drawVignette(GuiGraphicsExtractor g, int w, int h, int rgb, float intensity) {
        int topBand = Math.max(22, Math.round(h * 0.22f));
        int sideBand = Math.max(26, Math.round(w * 0.16f));
        int peakA = Math.clamp(Math.round(intensity * 255.0f), 0, 230);
        int edgeCol = (peakA << 24) | (rgb & 0xFFFFFF);
        int clearCol = rgb & 0xFFFFFF;

        g.fillGradient(0, 0, w, topBand, edgeCol, clearCol);
        g.fillGradient(0, h - topBand, w, h, clearCol, edgeCol);

        for (int s = 0; s < VIGNETTE_STEPS; s++) {
            float t0 = (float) s / VIGNETTE_STEPS;
            float t1 = (float) (s + 1) / VIGNETTE_STEPS;
            float falloff = (1.0f - (t0 + t1) * 0.5f);
            int a = Math.clamp(Math.round(peakA * falloff * falloff * 0.90f), 0, 200);
            if (a <= 0) continue;
            int col = (a << 24) | (rgb & 0xFFFFFF);
            int xL0 = Math.round(sideBand * t0);
            int xL1 = Math.max(xL0 + 1, Math.round(sideBand * t1));
            int xR0 = w - xL1;
            int xR1 = w - xL0;
            g.fill(xL0, 0, xL1, h, col);
            g.fill(xR0, 0, xR1, h, col);
        }
    }

    private static void drawImpactFlash(GuiGraphicsExtractor g, int w, int h, int rgb, float alpha) {
        int centerA = Math.clamp(Math.round(alpha * 0.52f * 255.0f), 0, 105);
        if (centerA > 0) {
            g.fill(0, 0, w, h, (centerA << 24) | (rgb & 0xFFFFFF));
        }
        drawVignette(g, w, h, rgb, Math.min(0.80f, alpha * 1.65f));
    }

    /** Pure-JVM low-HP heartbeat vignette curve (unit-testable). */
    static double computeLowHpVignette(double hp, double maxHp, double tSec) {
        if (maxHp <= 1e-6 || hp <= 0.0) return 0.0;
        double ratio = hp / maxHp;
        if (ratio >= 0.30) return 0.0;
        double deficit = Math.clamp((0.30 - ratio) / 0.30, 0.0, 1.0);
        double beat = 0.72 + 0.28 * Math.sin(tSec * 4.2);
        return deficit * 0.52 * beat;
    }

    /** Pure-JVM quadratic impact flash decay curve (unit-testable). */
    static double computeFlashAlpha(double ageSec, double durationSec, double peakAlpha) {
        if (durationSec <= 1e-6 || peakAlpha <= 0.0 || ageSec < 0.0 || ageSec >= durationSec) return 0.0;
        double rem = 1.0 - (ageSec / durationSec);
        return peakAlpha * rem * rem;
    }
}
