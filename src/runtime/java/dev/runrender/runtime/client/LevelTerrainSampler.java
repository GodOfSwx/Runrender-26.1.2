package dev.runrender.runtime.client;

import dev.runrender.runtime.TerrainColumnSearch;
import dev.runrender.simulation.TerrainSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;

import java.util.IdentityHashMap;

/**
 * Allocation-free Minecraft client terrain sampler supporting vertical solid-column search
 * (caves/overhangs, slabs, stairs), smooth local slope normal estimation, and block color tinting.
 */
public final class LevelTerrainSampler {
    private static final double SLOPE_STEP = 0.45;
    private static final double SLOPE_MAX_JUMP = 1.25;
    private static final double NEIGHBOR_WINDOW = 1.25;

    /** Platform-neutral column interface extending shared terrain probing with color/visual lookups. */
    public interface ColumnProbe extends TerrainColumnSearch.ColumnProbe {
        /** Writes normalized RGB block color into outRgb[0..2]. */
        void sampleColor(int bx, int by, int bz, float[] outRgb);

        /** Optional rich surface visuals (block texture atlas sprite + terrain particle tint) for debris chunks. */
        default void sampleVisual(int bx, int by, int bz, TerrainSample out) {}
    }

    private final MinecraftColumnProbe minecraftProbe = new MinecraftColumnProbe();
    private final float[] colorScratch = new float[3];
    private final int[] hitYScratch = new int[1];

    public boolean sampleMinecraft(
            ClientLevel level, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, TerrainSample out
    ) {
        if (level == null || out == null) {
            if (out != null) out.reset();
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        BlockColors colors = mc != null ? mc.getBlockColors() : null;
        // Static samplers outlive a client world. Keep the binding scoped to this call,
        // restoring the caller's level if a tint or collision callback samples again.
        ClientLevel previousLevel = minecraftProbe.level;
        BlockColors previousColors = minecraftProbe.blockColors;
        minecraftProbe.bind(level, colors);
        try {
            return sample(minecraftProbe, worldX, refY, worldZ, stepUp, maxDrop, out, colorScratch, hitYScratch);
        } finally {
            minecraftProbe.bind(previousLevel, previousColors);
        }
    }

    public static boolean sample(
            ColumnProbe col, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, TerrainSample out
    ) {
        return sample(col, worldX, refY, worldZ, stepUp, maxDrop, out, new float[3], new int[1]);
    }

    static boolean sample(
            ColumnProbe col, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, TerrainSample out, float[] colorTmp, int[] hitYTmp
    ) {
        out.reset();
        if (col == null || !Double.isFinite(worldX) || !Double.isFinite(refY) || !Double.isFinite(worldZ)) {
            return false;
        }
        int bx = (int) Math.floor(worldX);
        int bz = (int) Math.floor(worldZ);
        if (!col.isLoaded(bx, bz)) {
            return false;
        }

        double surfaceY = probeHeight(col, worldX, refY, worldZ, stepUp, maxDrop, colorTmp, out, hitYTmp);
        if (!Double.isFinite(surfaceY)) {
            return false;
        }

        out.found = true;
        out.surfaceY = surfaceY;
        out.r = colorTmp[0];
        out.g = colorTmp[1];
        out.b = colorTmp[2];

        computeSlopeNormal(col, worldX, surfaceY, worldZ, out, colorTmp);
        return true;
    }

    private static double probeHeight(
            ColumnProbe col, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, float[] outColor, TerrainSample outVisual, int[] hitYTmp
    ) {
        double surfaceY = TerrainColumnSearch.probeSurfaceY(col, worldX, refY, worldZ, stepUp, maxDrop, hitYTmp);
        if (!Double.isFinite(surfaceY)) return Double.NaN;
        if ((outColor != null || outVisual != null) && hitYTmp != null) {
            int bx = (int) Math.floor(worldX);
            int by = hitYTmp[0];
            int bz = (int) Math.floor(worldZ);
            if (outColor != null) col.sampleColor(bx, by, bz, outColor);
            if (outVisual != null) col.sampleVisual(bx, by, bz, outVisual);
        }
        return surfaceY;
    }

    private static void computeSlopeNormal(
            ColumnProbe col, double x, double centerY, double z,
            TerrainSample out, float[] scratchColor
    ) {
        double hL = probeNeighbor(col, x - SLOPE_STEP, centerY, z, scratchColor);
        double hR = probeNeighbor(col, x + SLOPE_STEP, centerY, z, scratchColor);
        double hD = probeNeighbor(col, x, centerY, z - SLOPE_STEP, scratchColor);
        double hU = probeNeighbor(col, x, centerY, z + SLOPE_STEP, scratchColor);

        double dhdx = slopeComponent(hL, hR, centerY);
        double dhdz = slopeComponent(hD, hU, centerY);

        double nx = -dhdx;
        double ny = 1.0;
        double nz = -dhdz;
        double len = Math.hypot(Math.hypot(nx, ny), nz);
        if (len > 1e-9) {
            out.normalX = nx / len;
            out.normalY = ny / len;
            out.normalZ = nz / len;
        } else {
            out.normalX = 0.0;
            out.normalY = 1.0;
            out.normalZ = 0.0;
        }
    }

    private static double probeNeighbor(ColumnProbe col, double x, double centerY, double z, float[] dummy) {
        double y = TerrainColumnSearch.probeSurfaceY(col, x, centerY, z, NEIGHBOR_WINDOW, NEIGHBOR_WINDOW, null);
        if (!Double.isFinite(y) || Math.abs(y - centerY) > SLOPE_MAX_JUMP) {
            return Double.NaN;
        }
        return y;
    }

    private static double slopeComponent(double neg, double pos, double center) {
        boolean hasNeg = Double.isFinite(neg);
        boolean hasPos = Double.isFinite(pos);
        if (hasNeg && hasPos) return (pos - neg) / (2.0 * SLOPE_STEP);
        if (hasPos) return (pos - center) / SLOPE_STEP;
        if (hasNeg) return (center - neg) / SLOPE_STEP;
        return 0.0;
    }

    private static final class MinecraftColumnProbe implements ColumnProbe {
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final IdentityHashMap<Identifier, String> atlasLocationCache = new IdentityHashMap<>();
        private ClientLevel level;
        private BlockColors blockColors;

        void bind(ClientLevel level, BlockColors colors) {
            this.level = level;
            this.blockColors = colors;
        }

        @Override public int minY() { return level.getMinY(); }
        @Override public int maxY() { return level.getMaxY(); }

        @Override
        public boolean isLoaded(int blockX, int blockZ) {
            return level.getChunkSource().hasChunk(blockX >> 4, blockZ >> 4);
        }

        @Override
        public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
            return TerrainColumnSearch.levelCollisionTopOffset(level, bx, by, bz, fx, fz, pos);
        }

        @Override
        public void sampleColor(int bx, int by, int bz, float[] outRgb) {
            pos.set(bx, by, bz);
            BlockState state = level.getBlockState(pos);
            int rgb = 0;
            if (blockColors != null) {
                BlockTintSource tint = blockColors.getTintSource(state, 0);
                if (tint != null) {
                    rgb = tint.colorInWorld(state, level, pos);
                }
            }
            int masked = rgb & 0xFFFFFF;
            if (masked == 0 || masked == 0xFFFFFF) {
                rgb = state.getMapColor(level, pos).col;
            }
            if ((rgb & 0xFFFFFF) == 0) {
                outRgb[0] = 1.0f;
                outRgb[1] = 1.0f;
                outRgb[2] = 1.0f;
            } else {
                outRgb[0] = ((rgb >>> 16) & 0xFF) / 255.0f;
                outRgb[1] = ((rgb >>> 8) & 0xFF) / 255.0f;
                outRgb[2] = (rgb & 0xFF) / 255.0f;
            }
        }

        @Override
        public void sampleVisual(int bx, int by, int bz, TerrainSample out) {
            pos.set(bx, by, bz);
            BlockState state = level.getBlockState(pos);
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getModelManager() != null) {
                var models = mc.getModelManager().getBlockStateModelSet();
                if (models != null) {
                    var material = models.getParticleMaterial(state, level, pos);
                    TextureAtlasSprite sprite = material != null ? material.sprite() : null;
                    if (sprite != null) {
                        out.blockTexture = atlasLocationCache.computeIfAbsent(sprite.atlasLocation(), Identifier::toString);
                        out.spriteU0 = sprite.getU0();
                        out.spriteV0 = sprite.getV0();
                        out.spriteU1 = sprite.getU1();
                        out.spriteV1 = sprite.getV1();
                    }
                }
            }
            int chunkRgb = -1;
            if (blockColors != null) {
                BlockTintSource tint = blockColors.getTintSource(state, 0);
                if (tint != null) {
                    chunkRgb = tint.colorAsTerrainParticle(state, level, pos);
                }
            }
            int chunkMasked = chunkRgb & 0xFFFFFF;
            if (chunkRgb == -1 || chunkMasked == 0 || chunkMasked == 0xFFFFFF) {
                out.chunkR = 1.0f;
                out.chunkG = 1.0f;
                out.chunkB = 1.0f;
            } else {
                out.chunkR = ((chunkRgb >>> 16) & 0xFF) / 255.0f;
                out.chunkG = ((chunkRgb >>> 8) & 0xFF) / 255.0f;
                out.chunkB = (chunkRgb & 0xFF) / 255.0f;
            }
        }
    }
}
