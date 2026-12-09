package dev.runrender.engine.model;

import dev.runrender.engine.rules.ThreeBeatEnvelope;

import java.util.Objects;

/**
 * Lifecycle timing specification for a {@link SkillStageSpec}.
 */
public record CadenceSpec(
        Mode mode,
        int delayTicks,
        int initialPulseDelayTicks,
        int durationTicks,
        int intervalTicks,
        int riseTicks,
        int holdTicks,
        int fallTicks
) {
    public enum Mode {
        INSTANT_CONTACT,
        DELAYED_CONTACT,
        PERIODIC,
        THREE_BEAT
    }

    public static final CadenceSpec CONTACT =
            new CadenceSpec(Mode.INSTANT_CONTACT, 0, 0, 0, 1, 0, 1, 0);

    public CadenceSpec {
        Objects.requireNonNull(mode, "cadence.mode");
        if (delayTicks < 0 || delayTicks > 600) {
            throw new IllegalArgumentException("Invalid cadence.delay_ticks: " + delayTicks);
        }
        if (initialPulseDelayTicks < 0 || initialPulseDelayTicks > 600) {
            throw new IllegalArgumentException("Invalid cadence.initial_pulse_delay_ticks: " + initialPulseDelayTicks);
        }
        if (durationTicks < 0 || durationTicks > 6000) {
            throw new IllegalArgumentException("Invalid cadence.duration_ticks: " + durationTicks);
        }
        if (intervalTicks < 1 || intervalTicks > 6000) {
            throw new IllegalArgumentException("Invalid cadence.interval_ticks: " + intervalTicks);
        }
        if (riseTicks < 0 || riseTicks > 600) {
            throw new IllegalArgumentException("Invalid cadence.rise_ticks: " + riseTicks);
        }
        if (holdTicks < 0 || holdTicks > 6000) {
            throw new IllegalArgumentException("Invalid cadence.hold_ticks: " + holdTicks);
        }
        if (fallTicks < 0 || fallTicks > 600) {
            throw new IllegalArgumentException("Invalid cadence.fall_ticks: " + fallTicks);
        }
        if (mode == Mode.THREE_BEAT && holdTicks < 1) {
            throw new IllegalArgumentException("THREE_BEAT cadence requires hold_ticks >= 1");
        }
        if (mode == Mode.PERIODIC && durationTicks < 1) {
            throw new IllegalArgumentException("PERIODIC cadence requires duration_ticks >= 1");
        }
    }

    public int totalTicks() {
        return switch (mode) {
            case INSTANT_CONTACT -> 0;
            case DELAYED_CONTACT -> delayTicks;
            case PERIODIC -> durationTicks;
            case THREE_BEAT -> riseTicks + holdTicks + fallTicks;
        };
    }

    public ThreeBeatEnvelope envelope() {
        return new ThreeBeatEnvelope(riseTicks, Math.max(1, holdTicks), fallTicks, 0.25, 0.2);
    }

    public int defaultRecastWindowTicks() {
        return switch (mode) {
            case THREE_BEAT -> riseTicks + holdTicks;
            default -> Math.max(1, totalTicks());
        };
    }
}
