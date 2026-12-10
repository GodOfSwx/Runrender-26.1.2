package dev.runrender.engine.rules;

import dev.runrender.engine.model.RecastSpec;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Pure JVM tracker for recastable active abilities ({@code PRESS} once to cast, {@code PRESS} again
 * while armed to detonate/shatter/yank).
 */
public final class RecastTracker {
    private record Key(UUID caster, String skillId) {}

    public enum Status {
        NOT_ARMED,
        TOO_EARLY,
        READY
    }

    public record ConsumeResult(Status status, long activeId, RecastSpec spec) {
        public static final ConsumeResult NONE = new ConsumeResult(Status.NOT_ARMED, 0L, RecastSpec.NONE);
    }

    private record Entry(long activeId, long minReadyTick, long expiresTick, RecastSpec spec) {}

    private final Map<Key, Entry> armed = new HashMap<>();

    public void arm(UUID caster, String skillId, long activeId, long minReadyTick, long expiresTick, RecastSpec spec) {
        if (caster == null || skillId == null || spec == null || !spec.enabled() || expiresTick <= minReadyTick) {
            return;
        }
        armed.put(new Key(caster, skillId), new Entry(activeId, minReadyTick, expiresTick, spec));
    }

    public boolean isArmed(UUID caster, String skillId, long nowTick) {
        if (caster == null || skillId == null) return false;
        Key key = new Key(caster, skillId);
        Entry entry = armed.get(key);
        if (entry == null) return false;
        if (nowTick > entry.expiresTick) {
            armed.remove(key);
            return false;
        }
        return true;
    }

    public int remainingTicks(UUID caster, String skillId, long nowTick) {
        if (!isArmed(caster, skillId, nowTick)) return 0;
        Entry entry = armed.get(new Key(caster, skillId));
        return entry == null ? 0 : (int) Math.max(0L, entry.expiresTick - nowTick);
    }

    public long minDelayRemainingTicks(UUID caster, String skillId, long nowTick) {
        if (!isArmed(caster, skillId, nowTick)) return 0L;
        Entry entry = armed.get(new Key(caster, skillId));
        return entry == null ? 0L : Math.max(0L, entry.minReadyTick - nowTick);
    }

    public ConsumeResult peek(UUID caster, String skillId, long nowTick) {
        if (caster == null || skillId == null) return ConsumeResult.NONE;
        Key key = new Key(caster, skillId);
        Entry entry = armed.get(key);
        if (entry == null) return ConsumeResult.NONE;
        if (nowTick > entry.expiresTick) {
            armed.remove(key);
            return ConsumeResult.NONE;
        }
        if (nowTick < entry.minReadyTick) {
            return new ConsumeResult(Status.TOO_EARLY, entry.activeId, entry.spec);
        }
        return new ConsumeResult(Status.READY, entry.activeId, entry.spec);
    }

    public ConsumeResult tryConsume(UUID caster, String skillId, long nowTick) {
        if (caster == null || skillId == null) return ConsumeResult.NONE;
        Key key = new Key(caster, skillId);
        Entry entry = armed.get(key);
        if (entry == null) return ConsumeResult.NONE;
        if (nowTick > entry.expiresTick) {
            armed.remove(key);
            return ConsumeResult.NONE;
        }
        if (nowTick < entry.minReadyTick) {
            return new ConsumeResult(Status.TOO_EARLY, entry.activeId, entry.spec);
        }
        if (entry.spec.endOnRecast()) {
            armed.remove(key);
        }
        return new ConsumeResult(Status.READY, entry.activeId, entry.spec);
    }

    public void disarm(UUID caster, String skillId) {
        if (caster == null || skillId == null) return;
        armed.remove(new Key(caster, skillId));
    }

    public void disarmIfId(UUID caster, String skillId, long activeId) {
        if (caster == null || skillId == null) return;
        Key key = new Key(caster, skillId);
        Entry entry = armed.get(key);
        if (entry != null && entry.activeId == activeId) {
            armed.remove(key);
        }
    }

    public void clearCaster(UUID caster) {
        if (caster == null) return;
        Iterator<Key> it = armed.keySet().iterator();
        while (it.hasNext()) {
            if (caster.equals(it.next().caster())) {
                it.remove();
            }
        }
    }

    public void clearAll() {
        armed.clear();
    }
}
