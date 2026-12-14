package dev.runrender.runtime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Shared allocation-free vertical column terrain probe used by both server skill queries and client
 * terrain particle/debris sampling.
 */
public final class TerrainColumnSearch {
    private TerrainColumnSearch() {}

    /** Platform-neutral column interface so terrain search stays directly testable on a plain JVM. */
    public interface ColumnProbe {
        int minY();
        int maxY();
        boolean isLoaded(int blockX, int blockZ);
        double collisionTopOffset(int bx, int by, int bz, double fx, double fz);
    }

    public static double clampUnitFrac(double frac) {
        if (frac < 1.0e-4) return 1.0e-4;
        if (frac > 0.9999) return 0.9999;
        return frac;
    }

    public static double levelCollisionTopOffset(
            Level level, int bx, int by, int bz, double fx, double fz, BlockPos.MutableBlockPos scratchPos
    ) {
        scratchPos.set(bx, by, bz);
        BlockState state = level.getBlockState(scratchPos);
        VoxelShape shape = state.getCollisionShape(level, scratchPos);
        if (shape.isEmpty()) return Double.NaN;
        // In MC's VoxelShape.max(axis, b, c): forwards cycle from Y is Z, backward is X.
        double top = shape.max(Direction.Axis.Y, fz, fx);
        if (!Double.isFinite(top) || top <= 0.0) {
            top = shape.max(Direction.Axis.Y);
        }
        return (Double.isFinite(top) && top > 0.0) ? Math.clamp(top, 0.0, 1.0) : Double.NaN;
    }

    /**
     * Scans upward within {@code stepUp} then downward within {@code maxDrop} along column
     * {@code (floor(worldX), floor(worldZ))}. Returns {@code Double.NaN} if no valid surface exists,
     * otherwise returns surface Y and optionally stores the matched block Y in {@code outHitBlockY[0]}.
     */
    public static double probeSurfaceY(
            ColumnProbe col, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, int[] outHitBlockY
    ) {
        if (col == null || !Double.isFinite(worldX) || !Double.isFinite(refY) || !Double.isFinite(worldZ)) {
            return Double.NaN;
        }
        int bx = (int) Math.floor(worldX);
        int bz = (int) Math.floor(worldZ);
        if (!col.isLoaded(bx, bz)) return Double.NaN;

        double fx = clampUnitFrac(worldX - bx);
        double fz = clampUnitFrac(worldZ - bz);
        int minBound = col.minY();
        int maxExclusive = col.maxY();
        double minSurfaceY = refY - maxDrop - 1.0e-4;
        double maxSurfaceY = refY + stepUp + 1.0e-4;
        // A full block in the cell below the minimum surface can still end at that surface.
        int minSearchY = Math.max(minBound, (int) (Math.ceil(minSurfaceY) - 1.0));
        int maxSearchY = Math.min(maxExclusive - 1, (int) Math.floor(maxSurfaceY));
        int refCellY = Math.clamp((int) Math.floor(refY), minBound, maxExclusive - 1);

        // 1. Climb upward within stepUp until finding open headroom.
        double refTopOffset = col.collisionTopOffset(bx, refCellY, bz, fx, fz);
        if (Double.isFinite(refTopOffset) && refY <= refCellY + refTopOffset + 0.05) {
            for (int y = refCellY; y <= maxSearchY; y++) {
                double topOff = (y == refCellY) ? refTopOffset : col.collisionTopOffset(bx, y, bz, fx, fz);
                if (!Double.isFinite(topOff)) break;
                double candY = y + topOff;
                if (candY > maxSurfaceY) break;
                boolean headroom = topOff < 0.999
                        || y + 1 >= maxExclusive
                        || !Double.isFinite(col.collisionTopOffset(bx, y + 1, bz, fx, fz));
                if (headroom && candY >= minSurfaceY) {
                    if (outHitBlockY != null) outHitBlockY[0] = y;
                    return candY;
                }
            }
        }

        // 2. Scan downward from refCellY through open air to locate floor.
        boolean sawAir = !Double.isFinite(refTopOffset) || refY >= refCellY + refTopOffset - 1.0e-4;
        for (int y = refCellY; y >= minSearchY; y--) {
            double topOff = (y == refCellY) ? refTopOffset : col.collisionTopOffset(bx, y, bz, fx, fz);
            if (!Double.isFinite(topOff)) {
                sawAir = true;
                continue;
            }
            if (!sawAir) continue;
            double candY = y + topOff;
            if (candY <= maxSurfaceY && candY >= minSurfaceY) {
                if (outHitBlockY != null) outHitBlockY[0] = y;
                return candY;
            }
        }
        return Double.NaN;
    }
}
