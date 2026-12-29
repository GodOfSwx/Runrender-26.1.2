package dev.runrender.engine.rules;

import dev.runrender.engine.model.TargetConditionSpec;

import java.util.List;

/**
 * Pure JVM target-condition filter and priority scorer shared by homing steering,
 * periodic pulse detectors, chain jumps, and area skills.
 */
public final class TargetSelector {
    public record Candidate(
            int id,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double healthRatio,
            boolean hasRequiredStatus,
            int prioritizedStatusStacks,
            boolean isLockedTarget
    ) {
        public double centerX() { return (minX + maxX) * 0.5; }

        public double centerY() { return (minY + maxY) * 0.5; }

        public double centerZ() { return (minZ + maxZ) * 0.5; }

        public boolean overlapsCylinder(double x, double y, double z, double radius) {
            return minY < y + radius && maxY > y - radius
                    && Math.hypot(centerX() - x, centerZ() - z) <= radius + 1.0e-9;
        }

        public double distanceSqToPoint(double px, double py, double pz) {
            double dx = axisGapPoint(px, minX, maxX);
            double dy = axisGapPoint(py, minY, maxY);
            double dz = axisGapPoint(pz, minZ, maxZ);
            return dx * dx + dy * dy + dz * dz;
        }

        public double distanceToPoint(double px, double py, double pz) {
            return Math.sqrt(distanceSqToPoint(px, py, pz));
        }

        public double distanceToBox(Candidate other) {
            double dx = axisGapBoxes(minX, maxX, other.minX, other.maxX);
            double dy = axisGapBoxes(minY, maxY, other.minY, other.maxY);
            double dz = axisGapBoxes(minZ, maxZ, other.minZ, other.maxZ);
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        private static double axisGapPoint(double p, double lo, double hi) {
            if (p < lo) return lo - p;
            if (p > hi) return p - hi;
            return 0.0;
        }

        private static double axisGapBoxes(double loA, double hiA, double loB, double hiB) {
            if (hiA < loB) return loB - hiA;
            if (hiB < loA) return loA - hiB;
            return 0.0;
        }
    }

    @FunctionalInterface
    public interface LosProbe {
        boolean hasLineOfSight(double x0, double y0, double z0, double x1, double y1, double z1);
    }

    private TargetSelector() {}

    public static boolean matchesCondition(Candidate c, TargetConditionSpec condition) {
        if (c == null) return false;
        if (condition == null) return true;
        if (!condition.requireStatusId().isEmpty() && !c.hasRequiredStatus()) return false;
        if (condition.healthRatioBelow() < 1.0 && c.healthRatio() > condition.healthRatioBelow() + 1.0e-9) {
            return false;
        }
        return true;
    }

    /**
     * Selects the best candidate index within {@code maxRadius} matching {@code condition} and optional
     * forward cone {@code minCos} ({@code <= -1.0} disables cone restriction). Returns {@code -1} if none matches.
     */
    public static int pickBestIndex(
            double originX, double originY, double originZ,
            double dirX, double dirY, double dirZ,
            double minCos, double maxRadius,
            TargetConditionSpec condition,
            List<Candidate> candidates,
            LosProbe los
    ) {
        int n = candidates.size();
        if (n == 0 || maxRadius <= 0.0) return -1;
        TargetConditionSpec cond = condition == null ? TargetConditionSpec.DEFAULT : condition;
        double maxDistSq = maxRadius * maxRadius + 1.0e-9;
        int bestIdx = -1;
        for (int i = 0; i < n; i++) {
            Candidate c = candidates.get(i);
            if (!matchesCondition(c, cond)) continue;
            double distSq = c.distanceSqToPoint(originX, originY, originZ);
            if (distSq > maxDistSq) continue;
            if (minCos > -1.0) {
                double vx = c.centerX() - originX;
                double vy = c.centerY() - originY;
                double vz = c.centerZ() - originZ;
                double vSq = vx * vx + vy * vy + vz * vz;
                if (vSq > 1.0e-12) {
                    double cos = (vx * dirX + vy * dirY + vz * dirZ) / Math.sqrt(vSq);
                    if (cos < minCos - 1.0e-9) continue;
                }
            }
            if (cond.requireLos() && los != null
                    && !los.hasLineOfSight(originX, originY, originZ, c.centerX(), c.centerY(), c.centerZ())) {
                continue;
            }
            if (bestIdx < 0 || isBetter(c, distSq, candidates.get(bestIdx),
                    candidates.get(bestIdx).distanceSqToPoint(originX, originY, originZ), cond)) {
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /**
     * Selects the globally best matching indices that fit {@code outIndices} and the optional positive target cap
     * by {@link TargetConditionSpec.Priority}. Allocates no heap objects when caller reuses {@code outIndices}.
     */
    public static int collectOrdered(
            double originX, double originY, double originZ,
            double maxRadius,
            TargetConditionSpec condition,
            List<Candidate> candidates,
            LosProbe los,
            int maxTargets,
            int[] outIndices
    ) {
        return collectOrdered(originX, originY, originZ, maxRadius, condition, candidates,
                los, maxTargets, outIndices, Shape.SPHERE, candidates.size());
    }

    /**
     * Non-chain cylinder pulse: require vertical box overlap and a horizontal center inside
     * the radius before spending a target slot. Ranking still uses 3D distance to the box.
     */
    public static int collectCylinderOrdered(
            double originX, double originY, double originZ, double radius,
            TargetConditionSpec condition, List<Candidate> candidates, LosProbe los,
            int maxTargets, int[] outIndices
    ) {
        return collectOrdered(originX, originY, originZ, radius, condition, candidates,
                los, maxTargets, outIndices, Shape.CYLINDER, candidates.size());
    }

    /**
     * Orders original candidate indices from a caller's exact shape query. The first
     * {@code matchCount} entries are both input and scratch: the heap only writes to
     * slots already read. Keep the original candidate list intact for chain hops.
     */
    public static int collectMatchedOrdered(
            double originX, double originY, double originZ,
            TargetConditionSpec condition, List<Candidate> candidates,
            int maxTargets, int[] indices, int matchCount
    ) {
        return collectOrdered(originX, originY, originZ, 0, condition, candidates,
                null, maxTargets, indices, Shape.MATCHED, matchCount);
    }

    private enum Shape { SPHERE, CYLINDER, MATCHED }

    private static int collectOrdered(
            double originX, double originY, double originZ, double maxRadius,
            TargetConditionSpec condition, List<Candidate> candidates, LosProbe los,
            int maxTargets, int[] outIndices, Shape shape, int n
    ) {
        TargetConditionSpec cond = condition == null ? TargetConditionSpec.DEFAULT : condition;
        int capacity = maxTargets > 0 ? Math.min(maxTargets, outIndices.length) : outIndices.length;
        if (capacity == 0) return 0;
        int count = 0;
        double maxDistSq = maxRadius * maxRadius + 1.0e-9;
        for (int p = 0; p < n; p++) {
            int i = shape == Shape.MATCHED ? outIndices[p] : p;
            Candidate c = candidates.get(i);
            if (!matchesCondition(c, cond)) continue;
            if (shape == Shape.CYLINDER) {
                if (!c.overlapsCylinder(originX, originY, originZ, maxRadius)) continue;
            } else if (shape == Shape.SPHERE && c.distanceSqToPoint(originX, originY, originZ) > maxDistSq) {
                continue;
            }
            // The root of a full heap is the worst retained candidate. Don't raycast for
            // candidates that cannot change the result, even if visible.
            if (count == capacity && !betterIndex(i, outIndices[0], candidates, cond, originX, originY, originZ)) {
                continue;
            }
            if (cond.requireLos() && los != null
                    && !los.hasLineOfSight(originX, originY, originZ, c.centerX(), c.centerY(), c.centerZ())) {
                continue;
            }
            if (count < capacity) {
                // Push into a worst-first heap in the caller's scratch array.
                int slot = count++;
                while (slot > 0) {
                    int parent = (slot - 1) >>> 1;
                    if (!betterIndex(outIndices[parent], i, candidates, cond, originX, originY, originZ)) break;
                    outIndices[slot] = outIndices[parent];
                    slot = parent;
                }
                outIndices[slot] = i;
            } else {
                siftDown(outIndices, count, i, candidates, cond, originX, originY, originZ);
            }
        }
        // Pop worst to the right, leaving the selected indices in best-first order.
        for (int end = count - 1; end > 0; end--) {
            int replacement = outIndices[end];
            outIndices[end] = outIndices[0];
            siftDown(outIndices, end, replacement, candidates, cond, originX, originY, originZ);
        }
        return count;
    }

    private static void siftDown(int[] heap, int size, int idx, List<Candidate> candidates,
                                 TargetConditionSpec cond, double x, double y, double z) {
        int slot = 0;
        while (slot < size / 2) {
            int child = 2 * slot + 1;
            if (child + 1 < size && betterIndex(heap[child], heap[child + 1], candidates, cond, x, y, z)) child++;
            if (!betterIndex(idx, heap[child], candidates, cond, x, y, z)) break;
            heap[slot] = heap[child];
            slot = child;
        }
        heap[slot] = idx;
    }

    private static boolean betterIndex(int i, int j, List<Candidate> candidates,
                                       TargetConditionSpec cond, double x, double y, double z) {
        Candidate a = candidates.get(i);
        Candidate b = candidates.get(j);
        int cmp = compare(a, a.distanceSqToPoint(x, y, z), b, b.distanceSqToPoint(x, y, z), cond);
        return cmp < 0 || (cmp == 0 && i < j);
    }

    static boolean isBetter(Candidate a, double aDistSq, Candidate b, double bDistSq, TargetConditionSpec cond) {
        return compare(a, aDistSq, b, bDistSq, cond) < 0;
    }

    private static int compare(Candidate a, double aDistSq, Candidate b, double bDistSq, TargetConditionSpec cond) {
        if (!cond.prioritizeStatusId().isEmpty()) {
            boolean aHas = a.prioritizedStatusStacks() > 0;
            boolean bHas = b.prioritizedStatusStacks() > 0;
            if (aHas != bHas) return aHas ? -1 : 1;
        }
        int cmp = switch (cond.priority()) {
            case LOCKED_TARGET -> Boolean.compare(b.isLockedTarget(), a.isLockedTarget());
            case LOWEST_HP -> Double.compare(a.healthRatio(), b.healthRatio());
            case HIGHEST_HP -> Double.compare(b.healthRatio(), a.healthRatio());
            case MOST_STATUS_STACKS -> Integer.compare(b.prioritizedStatusStacks(), a.prioritizedStatusStacks());
            case NEAREST -> Double.compare(aDistSq, bDistSq);
        };
        if (cmp != 0) return cmp;
        // Pairwise epsilon equality is not transitive, so it cannot define a heap order.
        // Quantize *secondary* distance ties; NEAREST above still uses exact distance.
        if (aDistSq != bDistSq) {
            cmp = (aDistSq < 1.0e7 && bDistSq < 1.0e7)
                    ? Double.compare(Math.rint(aDistSq * 1.0e9), Math.rint(bDistSq * 1.0e9))
                    : Double.compare(aDistSq, bDistSq); // at this scale an ULP exceeds the tolerance
            if (cmp != 0) return cmp;
        }
        return Integer.compare(a.id(), b.id());
    }
}
