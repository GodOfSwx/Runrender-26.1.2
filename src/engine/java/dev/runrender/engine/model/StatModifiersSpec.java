package dev.runrender.engine.model;

/**
 * Optional linear per-stack combat and resource stat modifiers carried by a {@link StatusSpec.Entry}.
 */
public record StatModifiersSpec(
        double damageDealtDelta,
        double damageTakenDelta,
        double healReceivedDelta,
        double cooldownHasteDelta,
        double ccResistDelta
) {
    public static final StatModifiersSpec NONE = new StatModifiersSpec(0.0, 0.0, 0.0, 0.0, 0.0);

    public StatModifiersSpec {
        requireFiniteBounded(damageDealtDelta, -2.0, 3.0, "stat_modifiers.damage_dealt_delta");
        requireFiniteBounded(damageTakenDelta, -2.0, 3.0, "stat_modifiers.damage_taken_delta");
        requireFiniteBounded(healReceivedDelta, -2.0, 3.0, "stat_modifiers.heal_received_delta");
        requireFiniteBounded(cooldownHasteDelta, -1.0, 2.0, "stat_modifiers.cooldown_haste_delta");
        requireFiniteBounded(ccResistDelta, -1.0, 1.0, "stat_modifiers.cc_resist_delta");
    }

    public boolean active() {
        return damageDealtDelta != 0.0
                || damageTakenDelta != 0.0
                || healReceivedDelta != 0.0
                || cooldownHasteDelta != 0.0
                || ccResistDelta != 0.0;
    }

    private static void requireFiniteBounded(double v, double min, double max, String field) {
        if (!Double.isFinite(v) || v < min || v > max) {
            throw new IllegalArgumentException("Invalid " + field + ": " + v);
        }
    }
}
