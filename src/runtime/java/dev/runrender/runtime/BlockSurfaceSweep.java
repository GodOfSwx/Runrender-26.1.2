package dev.runrender.runtime;

import dev.runrender.simulation.SurfaceContact;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;
import java.util.WeakHashMap;

/** Sweeps a point through loaded block collision shapes, including thin faces and raised fences. */
public final class BlockSurfaceSweep {
    private static final ThreadLocal<BlockSurfaceSweep> LOCAL = ThreadLocal.withInitial(BlockSurfaceSweep::new);
    final SurfaceContact contact = new SurfaceContact();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final WeakHashMap<VoxelShape, List<AABB>> boxes = new WeakHashMap<>();

    public static BlockSurfaceSweep current() { return LOCAL.get(); }

    public boolean sweep(Level level, double x, double y, double z, double endX, double endY, double endZ,
                         SurfaceContact out) {
        double dx = endX - x, dy = endY - y, dz = endZ - z;
        if (level == null || !Double.isFinite(Math.abs(dx) + Math.abs(dy) + Math.abs(dz))
                || (dx == 0 && dy == 0 && dz == 0)) return false;
        out.fraction = Double.POSITIVE_INFINITY;
        int bottom = level.getMinY(), top = level.getMaxY() + 2; // Include protruding collision shapes.
        double start = 0;
        if (y < bottom || y > top) {
            if (y < bottom && endY < bottom || y > top && endY > top) return false;
            start = ((y < bottom ? bottom : top) - y) / dy;
        }
        int bx = (int) Math.floor(x + start * dx);
        int by = (int) Math.floor(y + start * dy);
        int bz = (int) Math.floor(z + start * dz);
        int sx = (int) Math.signum(dx), sy = (int) Math.signum(dy), sz = (int) Math.signum(dz);
        double tx = boundaryTime(x, dx, bx), ty = boundaryTime(y, dy, by), tz = boundaryTime(z, dz, bz);
        double stepX = Math.abs(1 / dx), stepY = Math.abs(1 / dy), stepZ = Math.abs(1 / dz);
        while (by >= bottom && by <= top && level.getChunkSource().hasChunk(bx >> 4, bz >> 4)) {
            for (int yy = by - 1; yy <= by; yy++) {
                if (yy < level.getMinY() || yy > level.getMaxY()) continue;
                pos.set(bx, yy, bz);
                VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
                if (shape.isEmpty()) continue;
                if (shape == Shapes.block()) {
                    clipBox(x, y, z, dx, dy, dz, bx, yy, bz, bx + 1, yy + 1, bz + 1, out);
                } else {
                    List<AABB> parts = boxes.computeIfAbsent(shape, VoxelShape::toAabbs);
                    for (int i = 0; i < parts.size(); i++) {
                        AABB b = parts.get(i);
                        clipBox(x, y, z, dx, dy, dz, bx + b.minX, yy + b.minY, bz + b.minZ,
                                bx + b.maxX, yy + b.maxY, bz + b.maxZ, out);
                    }
                }
            }
            double next = Math.min(tx, Math.min(ty, tz));
            if (next > 1 || out.fraction <= next) break;
            if (tx == next) { bx += sx; tx += stepX; }
            if (ty == next) { by += sy; ty += stepY; }
            if (tz == next) { bz += sz; tz += stepZ; }
        }
        return out.fraction <= 1;
    }

    private static double boundaryTime(double p, double d, int cell) {
        return d == 0 ? Double.POSITIVE_INFINITY : ((d > 0 ? cell + 1 : cell) - p) / d;
    }

    /** Slab intersection. A point on a face can leave or move tangent without hitting it again. */
    static void clipBox(double x, double y, double z, double dx, double dy, double dz,
                        double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                        SurfaceContact out) {
        // Half-open slabs assign grid-aligned paths to one cell instead of leaving cracks between blocks.
        if ((dx == 0 && (x < minX || x >= maxX)) || (dy == 0 && (y < minY || y >= maxY))
                || (dz == 0 && (z < minZ || z >= maxZ))) return;
        double ax = entry(x, dx, minX, maxX), ay = entry(y, dy, minY, maxY), az = entry(z, dz, minZ, maxZ);
        double enter = Math.max(ax, Math.max(ay, az));
        double exit = -Math.max(entry(x, -dx, minX, maxX),
                Math.max(entry(y, -dy, minY, maxY), entry(z, -dz, minZ, maxZ)));
        double t = Math.max(0, enter);
        if (t >= exit || t > 1 || t >= out.fraction) return;
        if (enter < 0 && (dx == 0 && x == minX || dy == 0 && y == minY || dz == 0 && z == minZ)) return;
        out.fraction = t;
        out.inside = enter < 0;
        out.nx = ax == enter ? -Math.signum(dx) : 0;
        out.ny = ax != enter && ay == enter ? -Math.signum(dy) : 0;
        out.nz = ax != enter && ay != enter ? -Math.signum(dz) : 0;
        if (out.nx != 0) out.plane = dx > 0 ? minX : maxX;
        else if (out.ny != 0) out.plane = dy > 0 ? minY : maxY;
        else out.plane = dz > 0 ? minZ : maxZ;
    }

    private static double entry(double p, double d, double min, double max) {
        return d == 0 ? Double.NEGATIVE_INFINITY : ((d > 0 ? min : max) - p) / d;
    }
}
