package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * Lazy-initialized procedural 128x128 Gaussian capsule textures for joint-safe 3D electric arc rendering.
 * Uses vanilla emissive/additive pipelines (no custom GLSL shaders) for full Iris/shader-pack compatibility.
 */
final class ArcGlowTextures {
    static final Identifier TEX_CORONA = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/arc_capsule_corona");
    static final Identifier TEX_CORE = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/arc_capsule_core");

    private static final int SIZE = 128;
    private static final double CAP_FRACTION = 0.22;
    private static boolean registered;

    private ArcGlowTextures() {}

    static boolean ensureRegistered() {
        if (registered) return true;
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc == null || mc.getTextureManager() == null) return false;
        var tm = mc.getTextureManager();
        tm.register(TEX_CORONA, new DynamicTexture(() -> "runrender_arc_capsule_corona", generateCapsuleTexture(false)));
        tm.register(TEX_CORE, new DynamicTexture(() -> "runrender_arc_capsule_core", generateCapsuleTexture(true)));
        registered = true;
        return true;
    }

    static void release() {
        if (!registered) return;
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && mc.getTextureManager() != null) {
            var tm = mc.getTextureManager();
            tm.release(TEX_CORONA);
            tm.release(TEX_CORE);
        }
        registered = false;
    }

    private static NativeImage generateCapsuleTexture(boolean core) {
        NativeImage img = new NativeImage(SIZE, SIZE, false);
        for (int y = 0; y < SIZE; y++) {
            double v = (y + 0.5) / SIZE;
            double dy;
            if (v < CAP_FRACTION) {
                dy = (CAP_FRACTION - v) / CAP_FRACTION;
            } else if (v > 1.0 - CAP_FRACTION) {
                dy = (v - (1.0 - CAP_FRACTION)) / CAP_FRACTION;
            } else {
                dy = 0.0;
            }
            for (int x = 0; x < SIZE; x++) {
                double u = ((x + 0.5) / SIZE) * 2.0 - 1.0;
                double d = Math.hypot(u, dy);
                double intensity;
                if (d >= 1.0) {
                    intensity = 0.0;
                } else {
                    double edgeWindow = 1.0 - d * d;
                    if (core) {
                        double t = Math.clamp((d - 0.30) / 0.68, 0.0, 1.0);
                        double smooth = 1.0 - t * t * (3.0 - 2.0 * t);
                        double hot = Math.exp(-6.5 * d * d);
                        intensity = Math.clamp(smooth * 0.80 + hot * 0.42, 0.0, 1.0) * edgeWindow;
                    } else {
                        intensity = Math.exp(-3.6 * d * d) * edgeWindow * (1.0 - 0.22 * d * d);
                    }
                }
                int a = Math.clamp((int) Math.round(intensity * 255.0), 0, 255);
                img.setPixel(x, y, (a << 24) | 0xFFFFFF);
            }
        }
        return img;
    }
}
