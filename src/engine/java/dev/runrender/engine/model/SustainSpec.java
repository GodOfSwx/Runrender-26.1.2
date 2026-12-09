package dev.runrender.engine.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Pure sustained casting specification supporting {@code TOGGLE} (background active state
 * toggled on/off) and {@code CHANNEL} (active while held, ended on release/cancel/expiry).
 */
public record SustainSpec(
        Mode mode,
        double energyPerTick,
        int tickIntervalTicks,
        int maxDurationTicks,
        int minDurationTicks,
        int repeatIntervalTicks,
        Set<InterruptCondition> interruptOn
) {
    public enum Mode {
        NONE,
        TOGGLE,
        CHANNEL
    }

    public enum InterruptCondition {
        STUN,
        SILENCE,
        DAMAGE
    }

    public static final Set<InterruptCondition> DEFAULT_INTERRUPTS =
            Collections.unmodifiableSet(EnumSet.of(InterruptCondition.STUN, InterruptCondition.SILENCE));

    public static final SustainSpec NONE =
            new SustainSpec(Mode.NONE, 0.0, 1, 0, 0, 0, DEFAULT_INTERRUPTS);

    public SustainSpec {
        mode = Objects.requireNonNullElse(mode, Mode.NONE);
        if (!Double.isFinite(energyPerTick) || energyPerTick < 0.0) {
            throw new IllegalArgumentException("Invalid sustain.energy_per_tick: " + energyPerTick);
        }
        if (tickIntervalTicks < 1 || tickIntervalTicks > 200) {
            throw new IllegalArgumentException("Invalid sustain.tick_interval_ticks: " + tickIntervalTicks);
        }
        if (maxDurationTicks < 0 || maxDurationTicks > 12000) {
            throw new IllegalArgumentException("Invalid sustain.max_duration_ticks: " + maxDurationTicks);
        }
        if (minDurationTicks < 0 || minDurationTicks > 600) {
            throw new IllegalArgumentException("Invalid sustain.min_duration_ticks: " + minDurationTicks);
        }
        if (maxDurationTicks > 0 && minDurationTicks > maxDurationTicks) {
            throw new IllegalArgumentException("sustain.min_duration_ticks cannot exceed max_duration_ticks");
        }
        if (repeatIntervalTicks < 0 || repeatIntervalTicks > 200) {
            throw new IllegalArgumentException("Invalid sustain.repeat_interval_ticks: " + repeatIntervalTicks);
        }
        interruptOn = (interruptOn == null || interruptOn.isEmpty())
                ? DEFAULT_INTERRUPTS
                : Collections.unmodifiableSet(EnumSet.copyOf(interruptOn));
    }

    public boolean enabled() {
        return mode != Mode.NONE;
    }

    public boolean isChannel() {
        return mode == Mode.CHANNEL;
    }

    public boolean isToggle() {
        return mode == Mode.TOGGLE;
    }
}
