package dev.runrender.engine.rules;

import dev.runrender.engine.model.HitOutcome;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure JVM guard for combat triggers and hit reactions enforcing:
 * <ol>
 *   <li>Condition matching against factual {@link HitOutcome} ({@code ON_TOUCH / ON_DAMAGE / ON_KILL}).</li>
 *   <li>Chain re-entry protection so a reaction causing secondary hits cannot recursively re-fire itself.</li>
 *   <li>Per-trigger internal cooldowns (ICD) scoped per {@code (actorUuid, triggerId)}, so unrelated
 *       triggers or multi-hit deliveries like bouncing projectiles are never blocked globally.</li>
 * </ol>
 */
public final class CombatTriggerGate {
    private static final UUID SYSTEM_ACTOR = new UUID(0L, 0L);

    private record Key(UUID actorUuid, String triggerId) {}

    private final Set<Key> activeChain = new HashSet<>();
    private final Map<Key, Long> icdReadyAt = new HashMap<>();

    public boolean canTrigger(
            UUID actorUuid,
            String triggerId,
            HitOutcome.Condition condition,
            int icdTicks,
            HitOutcome outcome,
            long nowTick
    ) {
        if (triggerId == null || triggerId.isBlank() || condition == null || outcome == null) {
            return false;
        }
        if (!condition.matches(outcome)) {
            return false;
        }
        Key key = new Key(scopeActor(actorUuid), triggerId);
        if (activeChain.contains(key)) {
            return false;
        }
        if (icdTicks > 0) {
            Long readyAt = icdReadyAt.get(key);
            if (readyAt != null && nowTick < readyAt) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks condition, re-entry lock, and per-trigger ICD; when admitted, enters the re-entry
     * guard and commits any positive ICD. Callers must invoke {@link #end(UUID, String)} in a
     * {@code finally} block whenever this returns {@code true}.
     */
    public boolean tryBegin(
            UUID actorUuid,
            String triggerId,
            HitOutcome.Condition condition,
            int icdTicks,
            HitOutcome outcome,
            long nowTick
    ) {
        if (!canTrigger(actorUuid, triggerId, condition, icdTicks, outcome, nowTick)) {
            return false;
        }
        Key key = new Key(scopeActor(actorUuid), triggerId);
        activeChain.add(key);
        if (icdTicks > 0) {
            icdReadyAt.put(key, saturatingAdd(nowTick, icdTicks));
        }
        return true;
    }

    public void end(UUID actorUuid, String triggerId) {
        if (triggerId == null || triggerId.isBlank()) return;
        activeChain.remove(new Key(scopeActor(actorUuid), triggerId));
    }

    public boolean isInActiveChain(UUID actorUuid, String triggerId) {
        if (triggerId == null || triggerId.isBlank()) return false;
        return activeChain.contains(new Key(scopeActor(actorUuid), triggerId));
    }

    public long icdRemaining(UUID actorUuid, String triggerId, long nowTick) {
        if (triggerId == null || triggerId.isBlank()) return 0L;
        Long readyAt = icdReadyAt.get(new Key(scopeActor(actorUuid), triggerId));
        if (readyAt == null) return 0L;
        long rem = readyAt - nowTick;
        if (rem <= 0L) {
            icdReadyAt.remove(new Key(scopeActor(actorUuid), triggerId));
            return 0L;
        }
        return rem;
    }

    public void pruneExpired(long nowTick) {
        if (icdReadyAt.isEmpty()) return;
        icdReadyAt.values().removeIf(readyAt -> readyAt == null || nowTick >= readyAt);
    }

    public int icdEntryCount() {
        return icdReadyAt.size();
    }

    public void clearActor(UUID actorUuid) {
        UUID scope = scopeActor(actorUuid);
        activeChain.removeIf(k -> k.actorUuid().equals(scope));
        icdReadyAt.keySet().removeIf(k -> k.actorUuid().equals(scope));
    }

    public void clearAll() {
        activeChain.clear();
        icdReadyAt.clear();
    }

    private static UUID scopeActor(UUID actorUuid) {
        return actorUuid != null ? actorUuid : SYSTEM_ACTOR;
    }

    private static long saturatingAdd(long nowTick, int delta) {
        long sum = nowTick + delta;
        return sum < nowTick ? Long.MAX_VALUE : sum;
    }
}
