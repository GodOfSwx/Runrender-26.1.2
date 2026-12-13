package dev.runrender.engine.rules;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks multi-charge ammo stacks and per-charge cooldown recovery without platform imports.
 */
public final class SkillChargeTracker {
    private record Key(UUID caster, String skillId) {}

    private static final class State {
        int available;
        long nextRechargeAtTick;
        int maxCharges;
        int cooldownTicks;

        State(int available, int maxCharges, int cooldownTicks) {
            this.available = available;
            this.maxCharges = maxCharges;
            this.cooldownTicks = cooldownTicks;
        }
    }

    private record ResolvedState(int available, long nextRechargeAtTick) {}

    private final Map<Key, State> states = new HashMap<>();

    /** Pure read-only evaluation of charge recovery without mutating stored state. */
    private ResolvedState evaluate(State state, int cap, int cooldownTicks, long nowTick) {
        if (state == null) {
            return new ResolvedState(cap, 0L);
        }
        int available = Math.min(state.available, cap);
        long nextAt = state.nextRechargeAtTick;
        if (available < cap) {
            if (cooldownTicks <= 0) {
                available = cap;
                nextAt = 0L;
            } else if (nowTick >= nextAt) {
                long elapsed = nowTick - nextAt;
                int restored = 1 + (int) Math.min(cap, elapsed / cooldownTicks);
                available = Math.min(cap, available + restored);
                if (available >= cap) {
                    nextAt = 0L;
                } else {
                    nextAt += (long) restored * cooldownTicks;
                }
            }
        }
        return new ResolvedState(available, nextAt);
    }

    private State syncState(UUID caster, String skillId, int maxCharges, int cooldownTicks, long nowTick) {
        int cap = Math.max(1, maxCharges);
        Key key = new Key(caster, skillId);
        State state = states.get(key);
        if (state == null) {
            return null;
        }
        ResolvedState resolved = evaluate(state, cap, cooldownTicks, nowTick);
        state.available = resolved.available();
        state.nextRechargeAtTick = resolved.nextRechargeAtTick();
        if (state.available >= cap) {
            states.remove(key);
            return null;
        }
        return state;
    }

    /** Pure read-only query; never mutates internal charge timers. */
    public int availableCharges(UUID caster, String skillId, int maxCharges, int cooldownTicks, long nowTick) {
        int cap = Math.max(1, maxCharges);
        if (caster == null || skillId == null) return cap;
        State state = states.get(new Key(caster, skillId));
        return evaluate(state, cap, cooldownTicks, nowTick).available();
    }

    /** Pure read-only remaining ticks until the next charge completes; returns 0 when at full charges. */
    public long rechargeRemainingTicks(UUID caster, String skillId, int maxCharges, int cooldownTicks, long nowTick) {
        if (caster == null || skillId == null || cooldownTicks <= 0) return 0L;
        int cap = Math.max(1, maxCharges);
        State state = states.get(new Key(caster, skillId));
        ResolvedState resolved = evaluate(state, cap, cooldownTicks, nowTick);
        if (resolved.available() >= cap) return 0L;
        return Math.max(0L, resolved.nextRechargeAtTick() - nowTick);
    }

    /** Pure read-only remaining cooldown before at least 1 charge can be cast (0 if {@code available >= 1}). */
    public long castCooldownRemainingTicks(UUID caster, String skillId, int maxCharges, int cooldownTicks, long nowTick) {
        if (caster == null || skillId == null || cooldownTicks <= 0) return 0L;
        int cap = Math.max(1, maxCharges);
        State state = states.get(new Key(caster, skillId));
        ResolvedState resolved = evaluate(state, cap, cooldownTicks, nowTick);
        if (resolved.available() > 0) return 0L;
        return Math.max(0L, resolved.nextRechargeAtTick() - nowTick);
    }

    /** Consumes 1 charge if available and starts/preserves the recharge timer. */
    public boolean tryConsumeCharge(UUID caster, String skillId, int maxCharges, int cooldownTicks, long nowTick) {
        int cap = Math.max(1, maxCharges);
        State state = syncState(caster, skillId, cap, cooldownTicks, nowTick);
        int current = state == null ? cap : state.available;
        if (current <= 0) {
            return false;
        }
        if (cooldownTicks <= 0) {
            return true;
        }
        int nextAvailable = current - 1;
        if (state == null) {
            state = new State(nextAvailable, cap, cooldownTicks);
            state.nextRechargeAtTick = nowTick + cooldownTicks;
            states.put(new Key(caster, skillId), state);
        } else {
            state.available = nextAvailable;
            state.maxCharges = cap;
            state.cooldownTicks = cooldownTicks;
        }
        return true;
    }

    /** Advances the active recharge timer by {@code ticks} and restores charges if ready. */
    public void reduceCooldown(UUID caster, String skillId, int maxCharges, int cooldownTicks, int ticks, long nowTick) {
        if (caster == null || skillId == null || ticks <= 0) return;
        State state = syncState(caster, skillId, maxCharges, cooldownTicks, nowTick);
        if (state == null) return;
        state.maxCharges = Math.max(1, maxCharges);
        state.cooldownTicks = cooldownTicks;
        state.nextRechargeAtTick -= ticks;
        syncState(caster, skillId, maxCharges, cooldownTicks, nowTick);
    }

    /**
     * Adjusts recharge cooldown by {@code deltaTicks} (negative reduces cooldown / refunds faster;
     * positive delays readiness or starts a cooldown penalty).
     */
    public void adjustCooldown(
            UUID caster, String skillId, int maxCharges, int cooldownTicks, int deltaTicks, long nowTick
    ) {
        if (caster == null || skillId == null || deltaTicks == 0) return;
        if (deltaTicks < 0) {
            reduceCooldown(caster, skillId, maxCharges, cooldownTicks, -deltaTicks, nowTick);
            return;
        }
        int cap = Math.max(1, maxCharges);
        State state = syncState(caster, skillId, cap, cooldownTicks, nowTick);
        long maxEnd = nowTick + 20L * 300L;
        if (state != null) {
            // Negative haste may already have pushed the deadline beyond the penalty ceiling.
            if (state.nextRechargeAtTick < maxEnd) {
                state.nextRechargeAtTick = Math.min(maxEnd, state.nextRechargeAtTick + deltaTicks);
            }
        } else {
            State penalty = new State(cap - 1, cap, Math.max(cooldownTicks, deltaTicks));
            penalty.nextRechargeAtTick = Math.min(maxEnd, nowTick + deltaTicks);
            states.put(new Key(caster, skillId), penalty);
        }
    }

    /** Settles recharging timers at {@code nowTick}, prunes completed entries, and records affected casters. */
    public void tick(long nowTick, java.util.List<UUID> outChanged) {
        outChanged.clear();
        if (states.isEmpty()) return;
        Iterator<Map.Entry<Key, State>> it = states.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, State> entry = it.next();
            State state = entry.getValue();
            int cap = Math.max(1, state.maxCharges);
            ResolvedState resolved = evaluate(state, cap, state.cooldownTicks, nowTick);
            state.available = resolved.available();
            state.nextRechargeAtTick = resolved.nextRechargeAtTick();
            UUID caster = entry.getKey().caster();
            if (!outChanged.contains(caster)) {
                outChanged.add(caster);
            }
            if (state.available >= cap) {
                it.remove();
            }
        }
    }

    public void clearCaster(UUID caster) {
        if (caster == null) return;
        Iterator<Key> it = states.keySet().iterator();
        while (it.hasNext()) {
            if (caster.equals(it.next().caster())) {
                it.remove();
            }
        }
    }

    public void clearAll() {
        states.clear();
    }

    /** Records casters that still have recharging stacks so callers can refresh HUDs at cadence boundaries. */
    public void activeRechargingCasters(java.util.List<UUID> out) {
        out.clear();
        for (Key key : states.keySet()) {
            if (!out.contains(key.caster())) {
                out.add(key.caster());
            }
        }
    }
}
