package dev.runrender.engine.model;

/**
 * Normalized factual outcome of applying a skill hit against one target.
 *
 * <p>Distinguishes three distinct combat events so hit reactions, marks, and future triggers can
 * bind to the exact truth of the contact:
 * <ul>
 *   <li>{@code touched} — hit detection reached the valid target (even if 0 damage or blocked).</li>
 *   <li>{@code dealtDamage} — target actually lost health or absorption ({@code actualDamageDealt > 0}).</li>
 *   <li>{@code killed} — target transitioned from alive to dead/removed by this hit.</li>
 * </ul>
 */
public record HitOutcome(
        boolean touched,
        boolean dealtDamage,
        double actualDamageDealt,
        boolean killed
) {
    public static final HitOutcome NONE = new HitOutcome(false, false, 0.0, false);

    public enum Condition {
        ON_TOUCH,
        ON_DAMAGE,
        ON_KILL;

        public boolean matches(HitOutcome outcome) {
            if (outcome == null) return false;
            return switch (this) {
                case ON_TOUCH -> outcome.touched();
                case ON_DAMAGE -> outcome.dealtDamage();
                case ON_KILL -> outcome.killed();
            };
        }
    }

    public HitOutcome {
        if (!Double.isFinite(actualDamageDealt) || actualDamageDealt < 0.0) {
            throw new IllegalArgumentException("actualDamageDealt must be finite and non-negative: " + actualDamageDealt);
        }
        if (!touched) {
            dealtDamage = false;
            actualDamageDealt = 0.0;
            killed = false;
        } else {
            dealtDamage = actualDamageDealt > 0.0;
        }
    }

    public static HitOutcome of(boolean touched, double actualDamageDealt, boolean killed) {
        if (!touched) return NONE;
        return new HitOutcome(true, actualDamageDealt > 0.0, actualDamageDealt, killed);
    }
}
