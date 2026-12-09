package dev.runrender.engine.model;

import java.util.List;
import java.util.Objects;

/**
 * Pure declarative displacement rule applicable to either {@code CASTER} or {@code TARGET}
 * across cast, impact, kill, parry, and recast combat events, including optional wall-slam payloads.
 */
public record DisplacementSpec(
        String id,
        TriggerEvent trigger,
        TargetRole targetRole,
        Mode mode,
        DirectionSource directionSource,
        double strength,
        double lift,
        double verticalScale,
        double behindDistance,
        double radius,
        boolean respectKnockbackResistance,
        double resistanceScale,
        int icdTicks,
        SlamSpec onWallSlam
) {
    public enum Mode {
        PUSH,
        PULL,
        VORTEX,
        LAUNCH,
        BLINK_BEHIND,
        SWAP
    }

    public enum TargetRole {
        CASTER,
        TARGET
    }

    public enum TriggerEvent {
        ON_CAST,
        ON_ENTITY_HIT,
        ON_KILL,
        ON_PARRY,
        ON_RECAST
    }

    public enum DirectionSource {
        AUTO,
        STAGE_AIM,
        FROM_CENTER,
        FROM_CASTER
    }

    public record SlamSpec(
            boolean enabled,
            double minHorizontalSpeed,
            double damage,
            List<StatusSpec.Entry> statuses,
            String vfxAsset,
            String followUpStage,
            int trackTicks
    ) {
        public static final SlamSpec NONE = new SlamSpec(false, 0.35, 0.0, List.of(), "", "", 20);

        public SlamSpec {
            if (!Double.isFinite(minHorizontalSpeed) || minHorizontalSpeed < 0.05 || minHorizontalSpeed > 4.0) {
                throw new IllegalArgumentException("Invalid on_wall_slam.min_horizontal_speed: " + minHorizontalSpeed);
            }
            if (!Double.isFinite(damage) || damage < 0.0) {
                throw new IllegalArgumentException("Invalid on_wall_slam.damage: " + damage);
            }
            statuses = statuses == null ? List.of() : List.copyOf(statuses);
            vfxAsset = DamageImmunity.optionalAssetId(vfxAsset, "on_wall_slam.vfx_asset");
            followUpStage = followUpStage == null ? "" : followUpStage.trim();
            if (trackTicks < 1 || trackTicks > 100) {
                throw new IllegalArgumentException("Invalid on_wall_slam.track_ticks: " + trackTicks);
            }
        }
    }

    public DisplacementSpec {
        id = id == null ? "" : id.trim();
        trigger = Objects.requireNonNullElse(trigger, TriggerEvent.ON_ENTITY_HIT);
        targetRole = Objects.requireNonNullElse(targetRole, TargetRole.TARGET);
        Objects.requireNonNull(mode, "displacement.mode");
        directionSource = Objects.requireNonNullElse(directionSource, DirectionSource.AUTO);
        if (!Double.isFinite(strength) || strength < 0.0 || strength > 6.0) {
            throw new IllegalArgumentException("Invalid displacement.strength: " + strength);
        }
        if (!Double.isFinite(lift) || lift < -2.0 || lift > 4.0) {
            throw new IllegalArgumentException("Invalid displacement.lift: " + lift);
        }
        if (!Double.isFinite(verticalScale) || verticalScale < 0.0 || verticalScale > 2.0) {
            throw new IllegalArgumentException("Invalid displacement.vertical_scale: " + verticalScale);
        }
        if (!Double.isFinite(behindDistance) || behindDistance < 0.25 || behindDistance > 6.0) {
            throw new IllegalArgumentException("Invalid displacement.behind_distance: " + behindDistance);
        }
        if (!Double.isFinite(radius) || radius < 0.0 || radius > 32.0) {
            throw new IllegalArgumentException("Invalid displacement.radius: " + radius);
        }
        if (!Double.isFinite(resistanceScale) || resistanceScale < 0.0 || resistanceScale > 1.0) {
            throw new IllegalArgumentException("Invalid displacement.resistance_scale: " + resistanceScale);
        }
        if (icdTicks < 0 || icdTicks > 20 * 300) {
            throw new IllegalArgumentException("Invalid displacement.icd_ticks: " + icdTicks);
        }
        onWallSlam = Objects.requireNonNullElse(onWallSlam, SlamSpec.NONE);
    }

    public DirectionSource effectiveDirectionSource(boolean hasStageDirection) {
        if (directionSource != DirectionSource.AUTO) {
            return directionSource;
        }
        return switch (mode) {
            case PUSH -> hasStageDirection ? DirectionSource.STAGE_AIM : DirectionSource.FROM_CENTER;
            case PULL -> DirectionSource.FROM_CASTER;
            case VORTEX -> DirectionSource.FROM_CENTER;
            case LAUNCH, BLINK_BEHIND, SWAP -> DirectionSource.STAGE_AIM;
        };
    }
}
