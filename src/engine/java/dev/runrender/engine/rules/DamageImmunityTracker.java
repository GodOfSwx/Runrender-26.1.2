package dev.runrender.engine.rules;

import dev.runrender.engine.model.DamageImmunity;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetFilter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * Server-thread state for active immunity windows (time-based or hit-capped),
 * per-player/per-skill passive threshold shields, and optional energy-funded blocks.
 */
public final class DamageImmunityTracker {
    public record BlockOutcome(boolean blocked, double energySpent, DamageImmunity.BlockReaction reaction,
                               TargetFilter targetFilter, String skillId) {
        public BlockOutcome(boolean blocked, double energySpent, DamageImmunity.BlockReaction reaction,
                            TargetFilter targetFilter) {
            this(blocked, energySpent, reaction, targetFilter, "");
        }
        public BlockOutcome(boolean blocked, double energySpent, DamageImmunity.BlockReaction reaction) {
            this(blocked, energySpent, reaction, TargetFilter.DEFAULT, "");
        }
        public static final BlockOutcome NONE = new BlockOutcome(false, 0.0, DamageImmunity.BlockReaction.NONE);
    }

    @FunctionalInterface
    public interface EnergySpender {
        boolean trySpend(double cost);
    }

    private static final class ActiveWindow {
        long endTick;
        final String damageTag;
        int remainingHits; // 0 = unlimited hits during [now, endTick)
        final DamageImmunity.BlockReaction reaction;
        final TargetFilter targetFilter;
        final String skillId;

        ActiveWindow(long endTick, String damageTag, int remainingHits, DamageImmunity.BlockReaction reaction,
                     TargetFilter targetFilter, String skillId) {
            this.endTick = endTick;
            this.damageTag = damageTag;
            this.remainingHits = remainingHits;
            this.reaction = reaction;
            this.targetFilter = targetFilter;
            this.skillId = skillId == null ? "" : skillId;
        }
    }

    private static final class State {
        final List<ActiveWindow> windows = new ArrayList<>(4);
        final Map<String, Long> shields = new HashMap<>();
    }

    private final Map<UUID, State> players = new HashMap<>();
    private long nextExpiry = Long.MAX_VALUE;

    public void onCast(UUID actor, DamageImmunity.OnCast rule, long tick) {
        onCast(actor, rule, tick, TargetFilter.DEFAULT);
    }

    public void onCast(UUID actor, DamageImmunity.OnCast rule, long tick, TargetFilter targetFilter) {
        onCast(actor, rule, tick, targetFilter, "");
    }

    public void onCast(UUID actor, DamageImmunity.OnCast rule, long tick, TargetFilter targetFilter, String skillId) {
        if (actor == null || rule == null) return;
        activateWindow(actor, tick + rule.durationTicks(), rule.damageTag(), rule.maxHits(), rule.reaction(), targetFilter, skillId);
    }

    private void activateWindow(UUID actor, long endTick, String damageTag, int maxHits,
                                DamageImmunity.BlockReaction reaction, TargetFilter targetFilter, String skillId) {
        var state = players.computeIfAbsent(actor, ignored -> new State());
        String normalizedId = skillId == null ? "" : skillId;
        for (ActiveWindow existing : state.windows) {
            boolean sameTag = existing.damageTag == null ? damageTag == null : existing.damageTag.equals(damageTag);
            if (sameTag && existing.remainingHits == 0 && maxHits == 0 && existing.reaction.equals(reaction)
                    && existing.targetFilter.equals(targetFilter) && existing.skillId.equals(normalizedId)) {
                existing.endTick = Math.max(existing.endTick, endTick);
                nextExpiry = Math.min(nextExpiry, existing.endTick);
                return;
            }
        }
        state.windows.add(new ActiveWindow(endTick, damageTag, maxHits, reaction, targetFilter, normalizedId));
        nextExpiry = Math.min(nextExpiry, endTick);
    }

    /** Queries eligibility only. Spending energy and consuming hits require an actual incoming hit. */
    public <S> boolean withinWindow(UUID actor, long tick, S source, BiPredicate<S, String> hasTag) {
        State state = players.get(actor);
        if (state == null) return false;
        for (int i = 0; i < state.windows.size(); i++) {
            ActiveWindow w = state.windows.get(i);
            if (tick < w.endTick && (w.damageTag == null || hasTag.test(source, w.damageTag))) return true;
        }
        return false;
    }

    public <S> BlockOutcome tryBlockWindow(
            UUID actor,
            long tick,
            S source,
            double incomingDamage,
            BiPredicate<S, String> hasTag,
            EnergySpender spender
    ) {
        State state = players.get(actor);
        if (state == null || state.windows.isEmpty() || !(incomingDamage > 0)) return BlockOutcome.NONE;
        for (int i = 0; i < state.windows.size(); i++) {
            ActiveWindow w = state.windows.get(i);
            if (tick >= w.endTick) continue;
            if (w.damageTag != null && !hasTag.test(source, w.damageTag)) continue;

            double energyCost = w.reaction.computeEnergyCost(incomingDamage);
            if (energyCost > 0.0 && (spender == null || !spender.trySpend(energyCost))) {
                continue;
            }
            if (w.remainingHits > 0) {
                if (--w.remainingHits == 0) {
                    state.windows.remove(i);
                }
            }
            return new BlockOutcome(true, energyCost, w.reaction, w.targetFilter, w.skillId);
        }
        return BlockOutcome.NONE;
    }

    /** Only call for positive damage remaining after vanilla blocking/armor and before absorption or health loss. */
    public <S> boolean tryShield(UUID actor, SkillSpec selected, long tick, double health, double maxHealth,
                                 S source, BiPredicate<S, String> hasTag) {
        // Compatibility for rules that do not charge for the hit.
        return tryTriggerPassive(actor, selected, tick, health, maxHealth, source, 1.0, hasTag, null).blocked();
    }

    public <S> BlockOutcome tryTriggerPassive(
            UUID actor,
            SkillSpec skill,
            long tick,
            double health,
            double maxHealth,
            S source,
            double incomingDamage,
            BiPredicate<S, String> hasTag,
            EnergySpender spender
    ) {
        var rule = skill == null ? null : skill.damageImmunity().onIncomingHit();
        if (rule == null || !(incomingDamage > 0) || !(health > 0 && health < maxHealth * rule.healthBelow())) {
            return BlockOutcome.NONE;
        }
        State state = players.get(actor);
        if (state != null) {
            Long ready = state.shields.get(skill.id());
            if (ready != null && tick < ready) return BlockOutcome.NONE;
        }
        if (rule.damageTag() != null && !hasTag.test(source, rule.damageTag())) return BlockOutcome.NONE;

        double energyCost = rule.reaction().computeEnergyCost(incomingDamage);
        if (energyCost > 0.0 && (spender == null || !spender.trySpend(energyCost))) {
            return BlockOutcome.NONE;
        }

        if (rule.cooldownTicks() > 0) {
            long end = tick + rule.cooldownTicks();
            if (state == null) {
                state = new State();
                players.put(actor, state);
            }
            state.shields.put(skill.id(), end);
            nextExpiry = Math.min(nextExpiry, end);
        }
        if (rule.grantDurationTicks() > 0 && rule.grantMaxHits() != 1) {
            int followHits = rule.grantMaxHits() > 1 ? rule.grantMaxHits() - 1 : 0;
            activateWindow(actor, tick + rule.grantDurationTicks(), rule.damageTag(), followHits, rule.reaction(),
                    skill.targetFilter(), skill.id());
        }
        return new BlockOutcome(true, energyCost, rule.reaction(), skill.targetFilter(), skill.id());
    }

    public void endWindows(UUID actor) {
        State state = players.get(actor);
        if (state != null) state.windows.clear();
    }

    public void endAllWindows() {
        for (State state : players.values()) state.windows.clear();
    }

    public void resetCooldowns(UUID actor) {
        State state = players.get(actor);
        if (state != null) state.shields.clear();
    }

    public void expire(long tick) {
        if (tick < nextExpiry) return;
        nextExpiry = Long.MAX_VALUE;
        for (Iterator<State> it = players.values().iterator(); it.hasNext();) {
            State state = it.next();
            for (int i = state.windows.size() - 1; i >= 0; i--) {
                long end = state.windows.get(i).endTick;
                if (tick >= end) state.windows.remove(i);
                else nextExpiry = Math.min(nextExpiry, end);
            }
            prune(state.shields, tick);
            if (state.windows.isEmpty() && state.shields.isEmpty()) it.remove();
        }
    }

    private void prune(Map<String, Long> deadlines, long tick) {
        for (var it = deadlines.values().iterator(); it.hasNext();) {
            long end = it.next();
            if (tick >= end) it.remove();
            else nextExpiry = Math.min(nextExpiry, end);
        }
    }

    public void clear() {
        players.clear();
        nextExpiry = Long.MAX_VALUE;
    }
}
