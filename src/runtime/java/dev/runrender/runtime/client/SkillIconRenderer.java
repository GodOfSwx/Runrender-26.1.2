package dev.runrender.runtime.client;

import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.Locale;

/**
 * Zero-allocation procedural pixel-art RPG icon renderer for the Combat Dock HUD.
 * Draws crisp multi-tone 12x12 active skill glyphs and 8x8 passive emblems using pure
 * {@link GuiGraphicsExtractor#fill} calls (no custom shaders, 100% Iris-safe).
 */
final class SkillIconRenderer {
    static final int ICON_SIZE = 12;
    static final int PASSIVE_ICON_SIZE = 8;

    private record Glyph(byte[] pixels, int size) {}

    private static final Glyph ORB = parse(12,
            ".....2......",
            "....232.....",
            "...12221...2",
            "..1223321.2.",
            ".122333221..",
            ".122333221..",
            ".122232221..",
            "..1222221...",
            ".2.12221....",
            "2...111.....",
            ".....2......",
            "............");

    private static final Glyph SHIELD = parse(12,
            "..11111111..",
            ".1222332221.",
            ".1211331121.",
            ".1212332121.",
            ".1223333221.",
            ".1212332121.",
            "..12133121..",
            "..12233221..",
            "...122221...",
            "....1221....",
            ".....11.....",
            "............");

    private static final Glyph CLOCK = parse(12,
            "...122221...",
            "..12111121..",
            ".121.33.121.",
            ".121.3..121.",
            "121..3...121",
            "121..333.121",
            "121......121",
            ".121....121.",
            ".121....121.",
            "..12111121..",
            "...122221...",
            "............");

    private static final Glyph WALL = parse(12,
            ".121.121.121",
            ".12111211121",
            ".12223322221",
            ".12123321221",
            ".12223322221",
            ".12123321221",
            ".12223322221",
            ".12123321221",
            ".12223322221",
            ".11111111111",
            "............",
            "............");

    private static final Glyph TETHER = parse(12,
            ".121........",
            "12321.......",
            ".121.2......",
            "....232.....",
            ".....2.2....",
            "......232...",
            ".......2....",
            "........121.",
            ".......12321",
            "........121.",
            "............",
            "............");

    private static final Glyph BEAM = parse(12,
            ".........3.3",
            "........233.",
            ".......2332.",
            "......2332..",
            ".....2332...",
            "....2332....",
            "...2332.....",
            "..2332......",
            ".1232.......",
            "1221........",
            "11..........",
            "............");

    private static final Glyph METEOR = parse(12,
            "........1.2.",
            ".......12.2.",
            "......1221..",
            ".....1222...",
            "...122321...",
            "..1223321...",
            ".12233321...",
            ".12233221...",
            "..122221....",
            "...1111.....",
            "............",
            "............");

    private static final Glyph SINGULARITY = parse(12,
            "....2222....",
            "..22111122..",
            ".21..22..12.",
            ".2..2112..2.",
            "21.21..12.12",
            "21.213312.12",
            "21.21..12.12",
            ".2..2112..2.",
            ".21..22..12.",
            "..22111122..",
            "....2222....",
            "............");

    private static final Glyph ORBIT = parse(12,
            ".....33.....",
            "....2332....",
            "..11.22.11..",
            ".1........1.",
            "1....11....1",
            "1...1221...1",
            "1....11....1",
            ".1........1.",
            "232..11..232",
            "333......333",
            ".2........2.",
            "............");

    private static final Glyph BLADES = parse(12,
            "..23....32..",
            ".2332..2332.",
            "2332....2332",
            ".232....232.",
            "..232..232..",
            "...233332...",
            "....2332....",
            "...123321...",
            "..121..121..",
            ".11......11.",
            "............",
            "............");

    private static final Glyph[] PASSIVE_GLYPHS = {
            parse(8,
                    "...3....",
                    "...2....",
                    "..232...",
                    "3233323.",
                    "..232...",
                    "...2....",
                    "...3....",
                    "........"),
            parse(8,
                    "....23..",
                    "...23...",
                    "..232...",
                    ".23332..",
                    "...23...",
                    "..23....",
                    ".21.....",
                    "........"),
            parse(8,
                    "...2....",
                    "..232...",
                    ".12321..",
                    "1233321.",
                    ".12321..",
                    "..121...",
                    "...1....",
                    "........"),
            parse(8,
                    ".22..22.",
                    "23322332",
                    "23333332",
                    ".223322.",
                    "..2222..",
                    "...22...",
                    "........",
                    "........"),
            parse(8,
                    "..1221..",
                    ".12..21.",
                    "12.33.21",
                    "12.33.21",
                    ".12..21.",
                    "..1221..",
                    "........",
                    "........"),
            parse(8,
                    ".....23.",
                    "....232.",
                    "...232..",
                    "..232...",
                    ".1221...",
                    "11.1....",
                    "........",
                    "........")
    };

    private SkillIconRenderer() {}

    static int accentForSkill(String skillId, byte castMode) {
        String s = skillId == null ? "" : skillId.toLowerCase(Locale.ROOT);
        if (s.contains("singularity") || s.contains("void")) return 0xFFC084FC;
        if (s.contains("solaris") || s.contains("sun")) return 0xFFFBBF24;
        if (s.contains("astral") || s.contains("orbit")) return 0xFF5AE89C;
        if (s.contains("tempest") || s.contains("storm") || s.contains("combo")) return 0xFFF5C96B;
        if (s.contains("chrono") || s.contains("time")) return 0xFF7DD3FC;
        if (s.contains("bastion") || s.contains("wall") || s.contains("aegis")) return 0xFF60A5FA;
        if (s.contains("electric") || s.contains("arc") || s.contains("tether")) return 0xFF56D4FF;
        return switch (castMode) {
            case EnginePayloads.MODE_TOGGLE -> 0xFF5AE89C;
            case EnginePayloads.MODE_COMBO -> 0xFFF5C96B;
            case EnginePayloads.MODE_CHANNEL -> 0xFF7CE8FF;
            case EnginePayloads.MODE_CHARGE -> 0xFF56D4FF;
            default -> 0xFF7CC4FA;
        };
    }

    static void drawSkillIcon(
            GuiGraphicsExtractor g, int x, int y, String skillId, byte castMode,
            int mainColor, boolean dimmed
    ) {
        Glyph glyph = selectSkillGlyph(skillId, castMode);
        drawGlyph(g, x, y, glyph, mainColor, dimmed);
    }

    static void drawPassiveIcon(
            GuiGraphicsExtractor g, int x, int y, String passiveId, int mainColor, boolean dimmed
    ) {
        String p = passiveId == null ? "" : passiveId.toLowerCase(Locale.ROOT);
        Glyph glyph;
        if (p.contains("resonance") || p.contains("astral") || p.contains("star")) {
            glyph = PASSIVE_GLYPHS[0];
        } else if (p.contains("storm") || p.contains("shock") || p.contains("volt")) {
            glyph = PASSIVE_GLYPHS[1];
        } else if (p.contains("shield") || p.contains("ward") || p.contains("aegis")) {
            glyph = PASSIVE_GLYPHS[2];
        } else if (p.contains("heal") || p.contains("vital") || p.contains("blood")) {
            glyph = PASSIVE_GLYPHS[3];
        } else {
            int idx = Math.floorMod(p.hashCode(), PASSIVE_GLYPHS.length);
            glyph = PASSIVE_GLYPHS[idx];
        }
        drawGlyph(g, x, y, glyph, mainColor, dimmed);
    }

    private static Glyph selectSkillGlyph(String skillId, byte castMode) {
        String s = skillId == null ? "" : skillId.toLowerCase(Locale.ROOT);
        if (s.contains("singularity")) return SINGULARITY;
        if (s.contains("void_orb") || s.contains("drop") || s.contains("meteor")) return METEOR;
        if (s.contains("astral") || s.contains("orbit")) return ORBIT;
        if (s.contains("tempest") || s.contains("combo") || s.contains("slash")) return BLADES;
        if (s.contains("tether") || s.contains("chain")) return TETHER;
        if (s.contains("beam") || s.contains("solaris") || s.contains("ray")) return BEAM;
        if (s.contains("wall") || s.contains("bastion")) return WALL;
        if (s.contains("aegis") || s.contains("ward") || s.contains("shield")) return SHIELD;
        if (s.contains("chrono") || s.contains("time") || s.contains("zone")) return CLOCK;
        if (s.contains("orb") || s.contains("electric")) return ORB;
        return switch (castMode) {
            case EnginePayloads.MODE_TOGGLE -> ORBIT;
            case EnginePayloads.MODE_COMBO -> BLADES;
            case EnginePayloads.MODE_CHANNEL -> BEAM;
            case EnginePayloads.MODE_CHARGE -> ORB;
            default -> SINGULARITY;
        };
    }

    private static void drawGlyph(GuiGraphicsExtractor g, int x, int y, Glyph glyph, int mainColor, boolean dimmed) {
        int shade = dimmed ? 0xFF334155 : scaleRgb(mainColor, 0.52f);
        int mid = dimmed ? 0xFF64748B : mainColor;
        int bright = dimmed ? 0xFF94A3B8 : blendToWhite(mainColor, 0.62f);

        int size = glyph.size;
        byte[] px = glyph.pixels;
        for (int row = 0; row < size; row++) {
            int rowOff = row * size;
            int col = 0;
            while (col < size) {
                byte v = px[rowOff + col];
                if (v == 0) {
                    col++;
                    continue;
                }
                int runEnd = col + 1;
                while (runEnd < size && px[rowOff + runEnd] == v) {
                    runEnd++;
                }
                int color = v == 3 ? bright : (v == 2 ? mid : shade);
                g.fill(x + col, y + row, x + runEnd, y + row + 1, color);
                col = runEnd;
            }
        }
    }

    private static int scaleRgb(int argb, float factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.clamp(Math.round(((argb >>> 16) & 0xFF) * factor), 0, 255);
        int gr = Math.clamp(Math.round(((argb >>> 8) & 0xFF) * factor), 0, 255);
        int b = Math.clamp(Math.round((argb & 0xFF) * factor), 0, 255);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    private static int blendToWhite(int argb, float t) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.clamp(Math.round(((argb >>> 16) & 0xFF) * (1f - t) + 255f * t), 0, 255);
        int gr = Math.clamp(Math.round(((argb >>> 8) & 0xFF) * (1f - t) + 255f * t), 0, 255);
        int b = Math.clamp(Math.round((argb & 0xFF) * (1f - t) + 255f * t), 0, 255);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    private static Glyph parse(int size, String... rows) {
        byte[] px = new byte[size * size];
        for (int r = 0; r < size && r < rows.length; r++) {
            String line = rows[r];
            for (int c = 0; c < size && c < line.length(); c++) {
                char ch = line.charAt(c);
                px[r * size + c] = ch == '3' ? (byte) 3 : (ch == '2' ? (byte) 2 : (ch == '1' ? (byte) 1 : (byte) 0));
            }
        }
        return new Glyph(px, size);
    }
}
