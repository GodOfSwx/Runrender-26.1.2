package dev.runrender.engine.model;

import java.util.Objects;

/**
 * Pure server-authoritative target filtering rules controlling which entities a skill
 * can lock onto, collide with, pull, shock, or damage.
 */
public record TargetFilter(
        Mode mode,
        boolean excludeTamed,
        boolean excludeAllies,
        boolean excludeVillagers,
        boolean excludeArmorStands,
        boolean respectPvpRule
) {
    public enum Mode {
        /** Any living entity except excluded categories explicitly enabled on the filter. */
        ALL_LIVING,
        /** All valid targets except allies, owned/allied pets, villagers, armor stands, and non-PvP players. */
        NON_ALLY,
        /** Hostile mobs (or mobs targeting the caster) plus enemy players when PvP is allowed. */
        HOSTILE_ONLY,
        /** Other players only (respecting ally and PvP rules). */
        PLAYERS_ONLY,
        /** Only the caster themselves (never blocked by PvP rules). */
        SELF_ONLY,
        /** Allied entities excluding the caster themselves (never blocked by PvP rules). */
        ALLY_ONLY,
        /** The caster and allied entities (never blocked by PvP rules). */
        ALLY_AND_SELF
    }

    public static final TargetFilter DEFAULT =
            new TargetFilter(Mode.NON_ALLY, true, true, true, true, true);

    public TargetFilter {
        Objects.requireNonNull(mode, "target_filter.mode");
    }

    public boolean allowsSelf() {
        return mode == Mode.SELF_ONLY || mode == Mode.ALLY_AND_SELF;
    }

    public static TargetFilter defaultsFor(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        if (mode == Mode.ALL_LIVING) {
            return new TargetFilter(Mode.ALL_LIVING, false, false, false, false, true);
        }
        if (mode == Mode.SELF_ONLY || mode == Mode.ALLY_ONLY || mode == Mode.ALLY_AND_SELF) {
            return new TargetFilter(mode, false, false, false, true, false);
        }
        return new TargetFilter(mode, true, true, true, true, true);
    }

    /**
     * Platform-agnostic snapshot of candidate target attributes evaluated by {@link #allows(TargetFacts)}.
     */
    public record TargetFacts(
            boolean self,
            boolean aliveAttackable,
            boolean armorStand,
            boolean tamed,
            boolean ownedByCasterOrAlly,
            boolean allied,
            boolean villagerOrPlayerGolem,
            boolean hostile,
            boolean player,
            boolean canHarmPlayer
    ) {}

    /**
     * Evaluates whether a candidate target is eligible under this filter without any platform types.
     */
    public boolean allows(TargetFacts facts) {
        if (facts == null || !facts.aliveAttackable()) return false;
        return switch (mode) {
            case SELF_ONLY -> facts.self();
            case ALLY_ONLY -> !facts.self() && (!excludeArmorStands || !facts.armorStand()) && facts.allied();
            case ALLY_AND_SELF -> facts.self() || ((!excludeArmorStands || !facts.armorStand()) && facts.allied());
            case ALL_LIVING, NON_ALLY, HOSTILE_ONLY, PLAYERS_ONLY -> {
                if (facts.self()) yield false;
                if (excludeArmorStands && facts.armorStand()) yield false;
                if (excludeAllies && facts.allied()) yield false;
                if (excludeTamed && facts.tamed() && (facts.ownedByCasterOrAlly() || !facts.hostile())) yield false;
                if (excludeVillagers && facts.villagerOrPlayerGolem()) yield false;
                if (facts.player() && respectPvpRule && !facts.canHarmPlayer()) yield false;

                yield switch (mode) {
                    case ALL_LIVING, NON_ALLY -> true;
                    case HOSTILE_ONLY -> facts.hostile() || facts.player();
                    case PLAYERS_ONLY -> facts.player();
                    default -> false;
                };
            }
        };
    }
}
