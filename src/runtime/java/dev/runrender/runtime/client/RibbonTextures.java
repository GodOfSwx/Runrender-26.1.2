package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** One lazy, deterministic texture shared by SLASH ribbons. No shader or additive pipeline. */
final class RibbonTextures {
    static final Identifier SLASH = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/ribbon_slash");
    private static final int SIZE = 256;
    private static ClientLevel textureWorld;

    private RibbonTextures() {}

    static boolean ensureRegistered() {
        Minecraft game = Minecraft.getInstance();
        if (game == null || game.level == null || game.getTextureManager() == null) return false;
        if (textureWorld == game.level) return true;
        release();
        NativeImage image = new NativeImage(SIZE, SIZE, false);
        for (int y = 0; y < SIZE; y++) {
            double v = (double) y / (SIZE - 1);
            for (int x = 0; x < SIZE; x++) {
                image.setPixel(x, y, slashPixel((double) x / (SIZE - 1), v));
            }
        }
        game.getTextureManager().register(SLASH, new DynamicTexture(() -> "runrender_ribbon_slash", image));
        textureWorld = game.level;
        return true;
    }

    static void releaseOutside(ClientLevel world) {
        if (textureWorld != null && textureWorld != world) release();
    }

    static void release() {
        if (textureWorld == null) return;
        Minecraft game = Minecraft.getInstance();
        if (game != null && game.getTextureManager() != null) game.getTextureManager().release(SLASH);
        textureWorld = null;
    }

    /** Across the strip: feathery inner edge, saturated body, narrow hot outer cutting edge. */
    static int slashPixel(double u, double v) {
        double rag = 0.08 * Math.sin(Math.TAU * (9 * v + 0.24 * Math.sin(Math.TAU * 3 * v)));
        double leading = Math.exp(-Math.pow((u - 0.83) / 0.065, 2));
        double body = Math.exp(-Math.pow((u - 0.63 + rag * (1 - u)) / 0.27, 2));
        double texture = 0.83 + 0.17 * Math.cos(Math.TAU * (7 * v + u * 1.6));
        double cuts = 0.65 + 0.35 * Math.sin(Math.TAU * (5 * v + u * 0.8));
        double alpha = smooth(0.02, 0.29 + rag, u) * (1 - smooth(0.91, 1.0, u))
                * Math.clamp(0.78 * body * texture * (cuts + (1 - cuts) * smooth(0.42, 0.65, u)) + 0.70 * leading, 0, 1);
        int a = (int) Math.round(alpha * 255);
        int g = (int) Math.round(142 + 113 * leading);
        int b = (int) Math.round(81 + 174 * leading);
        return a << 24 | 0xff << 16 | g << 8 | b;
    }

    private static double smooth(double lo, double hi, double value) {
        double t = Math.clamp((value - lo) / (hi - lo), 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }
}
