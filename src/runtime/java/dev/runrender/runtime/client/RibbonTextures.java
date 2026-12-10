package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.runrender.model.VisualSpec.Ribbon.Style;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** Lazy, deterministic ribbon lookups shared by playbacks. No new shader or pipeline. */
final class RibbonTextures {
    static final Identifier SLASH = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/ribbon_slash");
    private static final Identifier FLOW = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/ribbon_flow");
    private static final Identifier WIND = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/ribbon_wind");
    private static final Identifier BEAM = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/ribbon_beam");
    private static final Style[] STYLES = { Style.SLASH, Style.FLOW, Style.WIND, Style.BEAM };
    private static final int SIZE = 256;
    private static ClientLevel textureWorld;
    private static int registeredStyles;

    private RibbonTextures() {}

    static Identifier texture(Style style) {
        var id = idFor(style);
        if (id == null) return null;
        Minecraft game = Minecraft.getInstance();
        if (game == null || game.level == null || game.getTextureManager() == null) return null;
        releaseOutside(game.level);
        int bit = 1 << style.ordinal();
        if ((registeredStyles & bit) == 0) {
            NativeImage image = new NativeImage(SIZE, SIZE, false);
            for (int y = 0; y < SIZE; y++) {
                double v = style == Style.SLASH ? (double) y / (SIZE - 1) : (y + 0.5) / SIZE;
                for (int x = 0; x < SIZE; x++) {
                    image.setPixel(x, y, pixel(style, (double) x / (SIZE - 1), v));
                }
            }
            game.getTextureManager().register(id, new DynamicTexture(id::toString, image));
            textureWorld = game.level;
            registeredStyles |= bit;
        }
        return id;
    }

    private static Identifier idFor(Style style) {
        return switch (style) {
            case AUTO -> null;
            case SLASH -> SLASH;
            case FLOW -> FLOW;
            case WIND -> WIND;
            case BEAM -> BEAM;
        };
    }

    static void releaseOutside(ClientLevel world) {
        if (textureWorld != null && textureWorld != world) release();
    }

    static void release() {
        if (textureWorld == null) return;
        Minecraft game = Minecraft.getInstance();
        if (game != null && game.getTextureManager() != null) {
            for (Style style : STYLES) {
                if ((registeredStyles & (1 << style.ordinal())) != 0) game.getTextureManager().release(idFor(style));
            }
        }
        textureWorld = null;
        registeredStyles = 0;
    }

    static int pixel(Style style, double u, double v) {
        // Work on one period: seam test and sampling agree exactly at whole UV offsets.
        if (style != Style.SLASH) v -= Math.floor(v);
        return switch (style) {
            case AUTO -> 0xFFFFFFFF;
            case SLASH -> slashPixel(u, v);
            case FLOW -> flowPixel(u, v);
            case WIND -> windPixel(u, v);
            case BEAM -> beamPixel(u, v);
        };
    }

    private static int flowPixel(double u, double v) {
        // Both axes tile continuously so a tube has no dim slit along its UV join.
        double drift = 0.22 * wave(2 * v + u) + 0.09 * wave(5 * v - 2 * u);
        double filament = unitWave(3 * u - 4 * v + drift);
        double fine = unitWave(9 * u - 11 * v + 0.23 * wave(3 * u + 3 * v));
        double heat = Math.clamp(0.71 * filament * filament + 0.29 * fine, 0.0, 1.0);
        return rgba(0.49 + 0.47 * heat, 1.0, 0.59 + 0.41 * heat, 0.34 + 0.66 * heat);
    }

    private static int windPixel(double u, double v) {
        double strands = 0;
        for (int i = 0; i < 3; i++) {
            double center = 0.24 + i * 0.25 + 0.06 * wave((i + 1) * v + 0.31 * i);
            double band = gaussian((u - center) / (0.045 + i * 0.007));
            double breaks = smooth(0.08, 0.9, unitWave((i + 2) * v - 0.28 * i));
            strands += band * (0.18 + 0.64 * breaks);
        }
        double edge = smooth(0, 0.22, u) * smooth(0, 0.22, 1 - u);
        return rgba(Math.min(1, strands) * edge, 0.76, 0.95, 1.0);
    }

    private static int beamPixel(double u, double v) {
        double delta = u - 0.5;
        double corona = gaussian(delta / 0.25);
        double core = gaussian(delta / (0.075 + 0.014 * wave(4 * v)));
        double edge = smooth(0, 0.16, u) * smooth(0, 0.16, 1 - u);
        return rgba(edge * (0.25 * corona + 0.75 * core), 0.62 + 0.38 * core, 0.80 + 0.20 * core, 1);
    }

    private static double gaussian(double t) { return Math.exp(-t * t); }
    private static double unitWave(double t) { return 0.5 + 0.5 * wave(t); }
    private static double wave(double t) { return Math.sin(Math.TAU * t); }

    private static int rgba(double a, double r, double g, double b) {
        return channel(a) << 24 | channel(r) << 16 | channel(g) << 8 | channel(b);
    }

    private static int channel(double x) { return (int) Math.round(Math.clamp(x, 0.0, 1.0) * 255); }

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
