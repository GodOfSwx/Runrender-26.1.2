package dev.runrender.runtime.api;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.Objects;

/** Server-side spatial anchor for a synced RunRender VFX instance. */
public sealed interface VfxAnchor permits VfxAnchor.World, VfxAnchor.EntityTarget {
    static VfxAnchor world(ServerLevel level, double x, double y, double z, float yawDeg, float pitchDeg) {
        return new World(Objects.requireNonNull(level, "level"), x, y, z, yawDeg, pitchDeg);
    }

    static VfxAnchor entity(Entity entity) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), false);
    }

    static VfxAnchor entityEyes(Entity entity) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), true);
    }

    static VfxAnchor entityEyes(Entity entity, double forwardOffset) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), true, forwardOffset);
    }

    static VfxAnchor entityOffset(Entity entity, boolean fromEyes, double rightOffset, double upOffset, double forwardOffset) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), fromEyes, rightOffset, upOffset, forwardOffset, null);
    }

    static VfxAnchor entityFacing(Entity entity, float yawDeg) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), false, 0.0, 0.0, 0.0, yawDeg, false, false);
    }

    static VfxAnchor entityHand(Entity entity) {
        return entityHand(entity, false);
    }

    static VfxAnchor entityHand(Entity entity, boolean offHand) {
        return new EntityTarget(Objects.requireNonNull(entity, "entity"), false, 0.0, 0.0, 0.0, null, true, offHand);
    }

    record World(ServerLevel level, double x, double y, double z, float yawDeg, float pitchDeg) implements VfxAnchor {}

    record EntityTarget(
            Entity entity,
            boolean fromEyes,
            double rightOffset,
            double upOffset,
            double forwardOffset,
            Float fixedYaw,
            boolean fromHand,
            boolean offHand
    ) implements VfxAnchor {
        public EntityTarget(Entity entity, boolean fromEyes, double rightOffset, double upOffset, double forwardOffset, Float fixedYaw) {
            this(entity, fromEyes, rightOffset, upOffset, forwardOffset, fixedYaw, false, false);
        }

        public EntityTarget(Entity entity, boolean fromEyes, double forwardOffset, Float fixedYaw) {
            this(entity, fromEyes, 0.0, 0.0, forwardOffset, fixedYaw, false, false);
        }

        public EntityTarget(Entity entity, boolean fromEyes, double forwardOffset) {
            this(entity, fromEyes, 0.0, 0.0, forwardOffset, null, false, false);
        }

        public EntityTarget(Entity entity, boolean fromEyes) { this(entity, fromEyes, 0.0); }
    }
}
