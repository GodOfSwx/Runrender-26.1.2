package dev.runrender.engine.rules;

import dev.runrender.engine.model.CadenceSpec;

/**
 * Deterministic three-beat lifecycle envelope ({@code rise -> hold -> fall}) for barriers and
 * ground zones. Pure JVM math with zero allocations.
 */
public record ThreeBeatEnvelope(
        int riseTicks,
        int holdTicks,
        int fallTicks,
        double riseSpread,
        double fallSinkBlocks
) {
    public static final double TICKS_PER_SECOND = 20.0;
    public static final ThreeBeatEnvelope DEFAULT_WALL = new ThreeBeatEnvelope(10, 80, 20, 0.5, 0.55);
    public static final ThreeBeatEnvelope DEFAULT_ZONE = new ThreeBeatEnvelope(6, 60, 12, 0.25, 0.2);

    public static ThreeBeatEnvelope fromCadence(CadenceSpec cad) {
        return new ThreeBeatEnvelope(cad.riseTicks(), Math.max(1, cad.holdTicks()), cad.fallTicks(), 0.25, 0.2);
    }

    public enum Phase {
        IDLE,
        RISING,
        HOLDING,
        FALLING,
        FINISHED
    }

    public ThreeBeatEnvelope {
        if (riseTicks < 0 || riseTicks > 600) {
            throw new IllegalArgumentException("riseTicks out of bounds: " + riseTicks);
        }
        if (holdTicks < 1 || holdTicks > 6000) {
            throw new IllegalArgumentException("holdTicks out of bounds: " + holdTicks);
        }
        if (fallTicks < 0 || fallTicks > 600) {
            throw new IllegalArgumentException("fallTicks out of bounds: " + fallTicks);
        }
        if (!Double.isFinite(riseSpread) || riseSpread < 0.0 || riseSpread > 1.0) {
            throw new IllegalArgumentException("riseSpread must be within [0, 1]: " + riseSpread);
        }
        if (!Double.isFinite(fallSinkBlocks) || fallSinkBlocks < 0.0 || fallSinkBlocks > 16.0) {
            throw new IllegalArgumentException("fallSinkBlocks must be within [0, 16]: " + fallSinkBlocks);
        }
    }

    public int totalTicks() {
        return riseTicks + holdTicks + fallTicks;
    }

    public Phase phase(double ageTicks) {
        if (!Double.isFinite(ageTicks) || ageTicks < 0.0) {
            return Phase.IDLE;
        }
        if (ageTicks < riseTicks) {
            return Phase.RISING;
        }
        if (ageTicks < riseTicks + holdTicks) {
            return Phase.HOLDING;
        }
        if (ageTicks < totalTicks()) {
            return Phase.FALLING;
        }
        return Phase.FINISHED;
    }

    /**
     * Staggered normalized height {@code [0, 1]} for a panel or column at {@code rankPos01}
     * ({@code 0..1} across the span). Guaranteed to reach {@code 1.0} by {@code riseTicks}.
     */
    public double riseFraction(double ageTicks, double rankPos01) {
        if (!Double.isFinite(ageTicks) || ageTicks <= 0.0) {
            return 0.0;
        }
        double rank = Math.clamp(Double.isFinite(rankPos01) ? rankPos01 : 0.0, 0.0, 1.0);
        if (ageTicks < riseTicks) {
            if (riseTicks <= 0) {
                return 1.0;
            }
            double delay = rank * riseSpread * riseTicks * 0.7;
            double span = Math.max(1e-6, riseTicks - delay);
            double u = Math.clamp((ageTicks - delay) / span, 0.0, 1.0);
            double inv = 1.0 - u;
            return 1.0 - inv * inv;
        }
        int holdEnd = riseTicks + holdTicks;
        if (ageTicks <= holdEnd) {
            return 1.0;
        }
        if (fallTicks <= 0 || ageTicks >= totalTicks()) {
            return 0.0;
        }
        double fallU = Math.clamp((ageTicks - holdEnd) / (double) fallTicks, 0.0, 1.0);
        double remaining = 1.0 - fallU;
        return remaining * remaining;
    }

    /**
     * Vertical foot offset in blocks during {@link Phase#FALLING} and {@link Phase#FINISHED}.
     * Always {@code <= 0.0}, sinking the barrier foot below the ground plane as it drains.
     */
    public double sinkOffsetBlocks(double ageTicks) {
        if (!Double.isFinite(ageTicks) || ageTicks <= riseTicks + holdTicks) {
            return 0.0;
        }
        if (fallTicks <= 0 || ageTicks >= totalTicks()) {
            return -fallSinkBlocks;
        }
        double fallU = Math.clamp((ageTicks - (riseTicks + holdTicks)) / (double) fallTicks, 0.0, 1.0);
        return -fallSinkBlocks * fallU;
    }

    /** True while the barrier or zone has risen enough to enforce gameplay collision or field rules. */
    public boolean isGameplayActive(double ageTicks) {
        if (!Double.isFinite(ageTicks) || ageTicks < 0.0) {
            return false;
        }
        double activeStart = riseTicks * 0.5;
        return ageTicks >= activeStart && ageTicks <= riseTicks + holdTicks;
    }
}
