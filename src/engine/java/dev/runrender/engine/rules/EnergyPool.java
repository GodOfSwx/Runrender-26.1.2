package dev.runrender.engine.rules;

import dev.runrender.engine.model.SkillSpec;

import java.util.*;

/**
 * Deterministic server energy pool with lazy regeneration, bounded storage, and disconnect freeze.
 */
public final class EnergyPool {
    private static final double EPSILON = 1.0e-6;
    private static final int MAX_FROZEN = 4096;

    private static final class Entry {
        double current;
        long lastTick;
        boolean frozen;

        Entry(double current, long lastTick) {
            this.current = current;
            this.lastTick = lastTick;
        }
    }

    private double maxEnergy;
    private double regenPerTick;
    private final Map<UUID, Entry> actors = new LinkedHashMap<>();

    public EnergyPool(SkillSpec.EngineResourceConfig config) {
        Objects.requireNonNull(config, "config");
        this.maxEnergy = config.maxEnergy();
        this.regenPerTick = config.regenPerTick();
    }

    public double maxEnergy() { return maxEnergy; }
    public double regenPerTick() { return regenPerTick; }

    /** Applies configuration to balances already settled at the current clock. */
    public void reconfigure(SkillSpec.EngineResourceConfig config) {
        Objects.requireNonNull(config, "config");
        this.maxEnergy = config.maxEnergy();
        this.regenPerTick = config.regenPerTick();
        actors.values().removeIf(e -> {
            if (e.current > maxEnergy) e.current = maxEnergy;
            return !e.frozen && e.current >= maxEnergy - EPSILON;
        });
    }

    /** Settles the old rate up to the reload tick, even if that rate was zero. */
    public void reconfigure(SkillSpec.EngineResourceConfig config, long nowTick) {
        Objects.requireNonNull(config, "config");
        for (Entry entry : actors.values()) settle(entry, nowTick);
        reconfigure(config);
    }

    /** Pure read-only query; never mutates actor entries or advances {@code lastTick}. */
    public double current(UUID actor, long nowTick) {
        if (actor == null) return maxEnergy;
        Entry entry = actors.get(actor);
        return entry == null ? maxEnergy : computeCurrent(entry, nowTick);
    }

    public boolean trySpend(UUID actor, double cost, long nowTick) {
        if (actor == null || nowTick < 0L || !Double.isFinite(cost)) return false;
        if (cost <= 0.0) return true;
        Entry entry = actors.get(actor);
        double available = entry == null ? maxEnergy : computeCurrent(entry, nowTick);
        if (available + EPSILON < cost) return false;
        double next = Math.max(0.0, available - cost);
        if (entry != null && !entry.frozen && next >= maxEnergy - EPSILON) {
            actors.remove(actor);
        } else if (next >= maxEnergy - EPSILON) {
            actors.remove(actor);
        } else if (entry != null) {
            entry.current = next;
            if (!entry.frozen && nowTick > entry.lastTick) {
                entry.lastTick = nowTick;
            }
        } else {
            actors.put(actor, new Entry(next, nowTick));
        }
        return true;
    }

    public void refund(UUID actor, double amount, long nowTick) {
        if (actor == null || nowTick < 0L || !Double.isFinite(amount) || amount <= 0.0) return;
        Entry entry = actors.get(actor);
        if (entry == null) return;
        settle(entry, nowTick);
        double next = Math.min(maxEnergy, entry.current + amount);
        if (!entry.frozen && next >= maxEnergy - EPSILON) {
            actors.remove(actor);
        } else {
            entry.current = next;
        }
    }

    /** Adjusts {@code actor}'s energy by {@code delta} (clamped within {@code [0, maxEnergy]}). */
    public void adjust(UUID actor, double delta, long nowTick) {
        if (actor == null || nowTick < 0L || !Double.isFinite(delta) || Math.abs(delta) <= EPSILON) return;
        if (delta > 0.0) {
            refund(actor, delta, nowTick);
            return;
        }
        double cost = -delta;
        Entry entry = actors.get(actor);
        double available = entry == null ? maxEnergy : computeCurrent(entry, nowTick);
        double next = Math.max(0.0, available - cost);
        if (entry != null && !entry.frozen && next >= maxEnergy - EPSILON) {
            actors.remove(actor);
        } else if (next >= maxEnergy - EPSILON) {
            actors.remove(actor);
        } else if (entry != null) {
            entry.current = next;
            if (!entry.frozen && nowTick > entry.lastTick) {
                entry.lastTick = nowTick;
            }
        } else {
            actors.put(actor, new Entry(next, nowTick));
        }
    }

    public void refill(UUID actor) {
        if (actor != null) actors.remove(actor);
    }

    public void freeze(UUID actor, long nowTick) {
        if (actor == null) return;
        Entry entry = actors.get(actor);
        if (entry == null) return;
        settle(entry, nowTick);
        entry.frozen = true;
        pruneFrozenOverflow();
    }

    public void unfreeze(UUID actor, long nowTick) {
        if (actor == null) return;
        Entry entry = actors.get(actor);
        if (entry == null) return;
        entry.frozen = false;
        entry.lastTick = Math.max(0L, nowTick);
        if (entry.current >= maxEnergy - EPSILON) {
            actors.remove(actor);
        }
    }

    /** Advances non-frozen regenerating entries and returns actor UUIDs needing HUD sync. */
    public List<UUID> tick(long nowTick) {
        return tick(nowTick, true);
    }

    /** Throttled ticks still report actors reaching full energy before dropping their entries. */
    public List<UUID> tick(long nowTick, boolean includeProgress) {
        if (actors.isEmpty() || nowTick < 0L || regenPerTick <= 0.0) return List.of();
        List<UUID> changed = null;
        var it = actors.entrySet().iterator();
        while (it.hasNext()) {
            var pair = it.next();
            Entry entry = pair.getValue();
            if (entry.frozen) continue;
            double before = entry.current;
            settle(entry, nowTick);
            boolean capped = entry.current >= maxEnergy - EPSILON;
            if (capped || (includeProgress && Math.abs(entry.current - before) > EPSILON)) {
                if (changed == null) changed = new ArrayList<>(4);
                changed.add(pair.getKey());
            }
            if (capped) it.remove();
        }
        return changed == null ? List.of() : changed;
    }

    public void clear() {
        actors.clear();
    }

    private double computeCurrent(Entry entry, long nowTick) {
        if (entry.frozen || nowTick <= entry.lastTick) return entry.current;
        long dt = nowTick - entry.lastTick;
        return Math.min(maxEnergy, entry.current + dt * regenPerTick);
    }

    private void settle(Entry entry, long nowTick) {
        if (entry.frozen || nowTick <= entry.lastTick) return;
        entry.current = computeCurrent(entry, nowTick);
        entry.lastTick = nowTick;
    }

    private void pruneFrozenOverflow() {
        int frozenCount = 0;
        for (Entry e : actors.values()) {
            if (e.frozen) frozenCount++;
        }
        if (frozenCount <= MAX_FROZEN) return;
        var it = actors.values().iterator();
        while (frozenCount > MAX_FROZEN && it.hasNext()) {
            if (it.next().frozen) {
                it.remove();
                frozenCount--;
            }
        }
    }
}
