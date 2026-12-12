package dev.runrender.engine.model;

import java.util.List;
import java.util.Objects;

/**
 * Pure datapack passive specification loaded from {@code data/<namespace>/skill_passives/*.json}.
 * Binds combat lifecycle hooks with reusable {@link ConditionSpec} predicates and {@link EffectSpec} actions.
 */
public record PassiveSpec(
        String id,
        String displayName,
        boolean enabled,
        List<Rule> rules
) {
    public enum Hook {
        ON_CAST(false),
        ON_HIT(true),
        ON_KILL(true),
        ON_OVERKILL(true),
        ON_DAMAGED(true),
        ON_SHIELD_BREAK(false),
        ON_REACTION(true),
        ON_PARRY(true);

        private final boolean hasTarget;

        Hook(boolean hasTarget) {
            this.hasTarget = hasTarget;
        }

        public boolean hasTarget() {
            return hasTarget;
        }
    }

    public record Rule(
            Hook hook,
            ConditionSpec when,
            int icdTicks,
            List<EffectSpec> effects
    ) {
        public Rule {
            Objects.requireNonNull(hook, "passive.rule.hook");
            when = Objects.requireNonNullElse(when, ConditionSpec.TRUE);
            if (icdTicks < 0 || icdTicks > 20 * 300) {
                throw new IllegalArgumentException("Invalid passive rule icd_ticks: " + icdTicks);
            }
            effects = effects == null ? List.of() : List.copyOf(effects);
            if (effects.isEmpty()) {
                throw new IllegalArgumentException("Passive rule must declare at least one effect");
            }
        }
    }

    public PassiveSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("passive.id is required");
        }
        id = CatalogIds.qualify(id);
        displayName = (displayName == null || displayName.isBlank()) ? id : displayName.trim();
        rules = rules == null ? List.of() : List.copyOf(rules);
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("Passive '" + id + "' must declare at least one rule");
        }
    }
}
