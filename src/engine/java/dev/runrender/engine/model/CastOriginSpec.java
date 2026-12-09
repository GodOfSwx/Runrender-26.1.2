package dev.runrender.engine.model;

import java.util.Objects;

/**
 * Pure gameplay and visual anchor specification describing where a skill spawns its projectile,
 * beam, tether, or portal cluster relative to the caster's body before converging on the player's aim point.
 * Linear offsets are in world blocks (right &gt; 0 is screen-right unless mirrored for left-handed players).
 */
public record CastOriginSpec(
        Base base,
        double rightOffset,
        double upOffset,
        double forwardOffset,
        boolean mirrorMainArm
) {
    public enum Base {
        EYES,
        HAND,
        SHOULDER,
        BACK_RING,
        BODY_CENTER,
        FEET;

        public boolean isHorizontalBodySpace() {
            return this == BACK_RING || this == BODY_CENTER || this == FEET;
        }
    }

    public static final CastOriginSpec HAND_DEFAULT = new CastOriginSpec(Base.HAND, 0.36, -0.34, 0.50, true);
    public static final CastOriginSpec BACK_RING_DEFAULT = new CastOriginSpec(Base.BACK_RING, 0.0, 0.0, -0.60, false);

    public CastOriginSpec {
        Objects.requireNonNull(base, "cast_origin.base");
        validateOffset(rightOffset, "cast_origin.right_offset");
        validateOffset(upOffset, "cast_origin.up_offset");
        validateOffset(forwardOffset, "cast_origin.forward_offset");
    }

    public static CastOriginSpec eyes(double forwardOffset) {
        return new CastOriginSpec(Base.EYES, 0.0, 0.0, forwardOffset, false);
    }

    public boolean isPlainEyeForward() {
        return base == Base.EYES && rightOffset == 0.0 && upOffset == 0.0 && !mirrorMainArm;
    }

    private static void validateOffset(double v, String field) {
        if (!Double.isFinite(v) || Math.abs(v) > 8.0) {
            throw new IllegalArgumentException("Invalid " + field + ": " + v);
        }
    }
}
