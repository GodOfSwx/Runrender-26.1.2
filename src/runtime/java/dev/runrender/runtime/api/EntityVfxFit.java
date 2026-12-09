package dev.runrender.runtime.api;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Map;

/**
 * Shared runtime sizing and attachment helpers so entity-bound VFX clear model geometry cleanly.
 * All linear measurements are in Minecraft world blocks (1.0 block = 1.0 unit).
 */
public final class EntityVfxFit {
    private static final double HALF_DIAGONAL = Math.sqrt(2.0) * 0.5;
    private static final double DEFAULT_RING_MARGIN = 0.22;
    private static final double MIN_CROWN_CLEARANCE = 0.34;
    private static final double MAX_CROWN_CLEARANCE = 0.56;

    private EntityVfxFit() {}

    /** Radius of a horizontal circle enclosing the square footprint of an entity hitbox plus safety margin. */
    public static double circumscribedRadius(double bbWidth, double margin) {
        return Math.max(0.05, bbWidth) * HALF_DIAGONAL + margin;
    }

    /** Vertical offset above entity feet (1.0 unit = 1 block) that clears tall heads, horns, or hats. */
    public static double crownOffsetY(double bbHeight) {
        double h = Math.max(0.1, bbHeight);
        double clearance = Math.clamp(h * 0.16, MIN_CROWN_CLEARANCE, MAX_CROWN_CLEARANCE);
        return h + clearance;
    }

    /** Crown ring radius wide enough to stay outside hitbox corners and overhanging head limbs. */
    public static double crownRadius(double bbWidth) {
        return circumscribedRadius(bbWidth, DEFAULT_RING_MARGIN);
    }

    /** Appropriate ring radius for a front-surface contact collar sized to the target entity. */
    public static double tetherCollarRadius(Entity target) {
        double minExtent = Math.min(target.getBbWidth(), target.getBbHeight());
        return Math.clamp(minExtent * 0.42, 0.28, 0.65);
    }

    /** Standard dimension parameters passed into entity-attached status VDF assets. */
    public static Map<String, Double> statusParams(Entity target) {
        return Map.of(
                "bbWidth", (double) target.getBbWidth(),
                "bbHeight", (double) target.getBbHeight()
        );
    }

    /**
     * Computes where a beam/tether from {@code origin} touches the outer front face of {@code target}'s hitbox,
     * keeping surface collars flush against the mob without slicing halfway through its torso.
     */
    public static Vec3 frontSurfaceContact(Vec3 origin, Entity target) {
        return frontSurfaceContact(origin, target.getBoundingBox());
    }

    /** Pure AABB overload of {@link #frontSurfaceContact(Vec3, Entity)} for deterministic unit tests. */
    public static Vec3 frontSurfaceContact(Vec3 origin, AABB box) {
        Vec3 center = box.getCenter();
        if (box.contains(origin)) {
            return center;
        }
        return box.clip(origin, center).orElse(center);
    }
}
