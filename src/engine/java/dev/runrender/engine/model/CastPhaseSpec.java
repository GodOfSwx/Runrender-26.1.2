package dev.runrender.engine.model;

/**
 * Pure declarative cast commitment window specifying windup, active, and recovery ticks
 * alongside optional movement, aim, and cast control locks with server-authoritative TTL.
 */
public record CastPhaseSpec(
        int windupTicks,
        int activeTicks,
        int recoveryTicks,
        boolean lockMove,
        boolean lockAim,
        boolean lockCast,
        boolean cancelable
) {
    public static final int LOCK_MOVE_BIT = 1;
    public static final int LOCK_AIM_BIT = 1 << 1;
    public static final int LOCK_CAST_BIT = 1 << 2;

    public static final CastPhaseSpec NONE = new CastPhaseSpec(0, 0, 0, false, false, false, true);

    public CastPhaseSpec {
        if (windupTicks < 0 || windupTicks > 200) {
            throw new IllegalArgumentException("Invalid cast_phase.windup_ticks: " + windupTicks);
        }
        if (activeTicks < 0 || activeTicks > 200) {
            throw new IllegalArgumentException("Invalid cast_phase.active_ticks: " + activeTicks);
        }
        if (recoveryTicks < 0 || recoveryTicks > 200) {
            throw new IllegalArgumentException("Invalid cast_phase.recovery_ticks: " + recoveryTicks);
        }
    }

    public int totalLockTicks() {
        return windupTicks + activeTicks + recoveryTicks;
    }

    public int lockMask() {
        if (totalLockTicks() <= 0) return 0;
        int mask = 0;
        if (lockMove) mask |= LOCK_MOVE_BIT;
        if (lockAim) mask |= LOCK_AIM_BIT;
        if (lockCast) mask |= LOCK_CAST_BIT;
        return mask;
    }

    public boolean active() {
        return totalLockTicks() > 0 && (windupTicks > 0 || lockMask() != 0);
    }
}
