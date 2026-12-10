package dev.runrender.runtime.server;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/**
 * Next higher stage index in this level, either any stage or a rule owner.
 * Keeps the original (i, j) pair order. Only level and rule ownership are indexed:
 * positions, envelopes and cancellation are still evaluated live during the sweep.
 */
final class StagePairIndex {
    private static final class Heads {
        int any;
        int owner;
    }

    private final IdentityHashMap<Object, Heads> levels = new IdentityHashMap<>();
    private final ArrayList<Heads> pool = new ArrayList<>();
    private int[] nextAny = new int[16];
    private int[] nextOwner = new int[16];

    void begin(int size) {
        levels.clear();
        if (size > nextAny.length) {
            int capacity = Math.max(size, nextAny.length * 2);
            nextAny = new int[capacity];
            nextOwner = new int[capacity];
        }
    }

    /** Called once per stage, in descending index order. */
    void add(int i, Object level, boolean ownsRule) {
        Heads heads = levels.get(level);
        if (heads == null) {
            int slot = levels.size();
            if (slot == pool.size()) pool.add(new Heads());
            heads = pool.get(slot);
            heads.any = heads.owner = -1;
            levels.put(level, heads);
        }
        nextAny[i] = heads.any;
        nextOwner[i] = heads.owner;
        heads.any = i;
        if (ownsRule) heads.owner = i;
    }

    void finish() {
        levels.clear(); // Keep only scratch arrays, never a reference to an unloaded world.
    }

    int next(int i, boolean eitherPartner) {
        return eitherPartner ? nextAny[i] : nextOwner[i];
    }
}
