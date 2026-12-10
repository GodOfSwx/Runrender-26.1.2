package dev.runrender.engine.model;

import java.util.Objects;

/** Opt-in, bounded companion actions; deliberately no skill IDs, item data or commands. */
public record CasterEchoSpec(Mode mode, int durationTicks, int intervalTicks, int maxActions,
                             double amount, double range) {
    public enum Mode { REPEAT_STRIKE, SUPPORT_HEAL }

    public CasterEchoSpec {
        Objects.requireNonNull(mode, "caster_echo.mode");
        if (durationTicks < 1 || durationTicks > 300) throw new IllegalArgumentException("duration_ticks must be in [1,300]");
        if (intervalTicks < 4 || intervalTicks > 100) throw new IllegalArgumentException("interval_ticks must be in [4,100]");
        if (maxActions < 1 || maxActions > 8) throw new IllegalArgumentException("max_actions must be in [1,8]");
        if (!Double.isFinite(amount) || amount <= 0 || amount > 8) throw new IllegalArgumentException("amount must be in (0,8]");
        if (!Double.isFinite(range) || range < 1 || range > 12) throw new IllegalArgumentException("range must be in [1,12]");
    }
}
