package dev.runrender.engine.rules;

import dev.runrender.engine.model.StageInteractionSpec;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;

/**
 * Pure priority resolution and duplicate-interaction tracking for stage-to-stage collisions.
 */
public final class StageInteractionResolver {
    public record MatchedInteraction(
            StageInteractionSpec rule,
            long ruleOwnerStageId,
            long otherStageId
    ) {}

    public static final class PairTracker {
        private record PairKey(long minStageId, long maxStageId) {}

        private final Map<PairKey, Long> blockedUntilTick = new HashMap<>();

        public boolean canInteract(long stageAId, long stageBId, long nowTick) {
            if (stageAId == stageBId) return false;
            PairKey key = new PairKey(Math.min(stageAId, stageBId), Math.max(stageAId, stageBId));
            Long readyAt = blockedUntilTick.get(key);
            if (readyAt == null) return true;
            if (readyAt == Long.MAX_VALUE) return false;
            if (nowTick >= readyAt) {
                blockedUntilTick.remove(key);
                return true;
            }
            return false;
        }

        public void recordInteraction(long stageAId, long stageBId, int retriggerTicks, long nowTick) {
            if (stageAId == stageBId) return;
            PairKey key = new PairKey(Math.min(stageAId, stageBId), Math.max(stageAId, stageBId));
            long until = retriggerTicks <= 0 ? Long.MAX_VALUE : nowTick + retriggerTicks;
            blockedUntilTick.put(key, until);
        }

        public void clearStage(long stageId) {
            if (blockedUntilTick.isEmpty()) return;
            Iterator<PairKey> it = blockedUntilTick.keySet().iterator();
            while (it.hasNext()) {
                PairKey key = it.next();
                if (key.minStageId == stageId || key.maxStageId == stageId) {
                    it.remove();
                }
            }
        }

        public boolean isEmpty() {
            return blockedUntilTick.isEmpty();
        }

        /** Remove every pair incident to a departed ID, without a full scan per departure. */
        public void clearStages(LongPredicate removed) {
            if (blockedUntilTick.isEmpty()) return;
            Iterator<PairKey> it = blockedUntilTick.keySet().iterator();
            while (it.hasNext()) {
                PairKey key = it.next();
                if (removed.test(key.minStageId) || removed.test(key.maxStageId)) {
                    it.remove();
                }
            }
        }

        public void clearAll() {
            blockedUntilTick.clear();
        }
    }

    private StageInteractionResolver() {}

    public static int resolvePairWinners(
            long stageAId,
            UUID casterA,
            Set<String> tagsA,
            List<StageInteractionSpec> rulesA,
            long stageBId,
            UUID casterB,
            Set<String> tagsB,
            List<StageInteractionSpec> rulesB,
            boolean isAllyPair,
            List<MatchedInteraction> outWinners
    ) {
        outWinners.clear();
        if (stageAId == stageBId) return 0;

        boolean sameCaster = casterA != null && casterA.equals(casterB);
        int bestPriority = Integer.MIN_VALUE;

        bestPriority = collectSideMatches(stageAId, stageBId, sameCaster, isAllyPair, tagsB, rulesA, bestPriority, outWinners);
        bestPriority = collectSideMatches(stageBId, stageAId, sameCaster, isAllyPair, tagsA, rulesB, bestPriority, outWinners);
        return bestPriority;
    }

    private static int collectSideMatches(
            long ownerStageId,
            long otherStageId,
            boolean sameCaster,
            boolean isAllyPair,
            Set<String> otherTags,
            List<StageInteractionSpec> ownerRules,
            int bestPriority,
            List<MatchedInteraction> outWinners
    ) {
        if (ownerRules == null || ownerRules.isEmpty()) return bestPriority;
        for (int i = 0; i < ownerRules.size(); i++) {
            StageInteractionSpec rule = ownerRules.get(i);
            if (!rule.relation().matches(sameCaster, isAllyPair)) continue;
            if (!rule.matchesTags(otherTags)) continue;
            int prio = rule.priority();
            if (prio > bestPriority) {
                bestPriority = prio;
                outWinners.clear();
                outWinners.add(new MatchedInteraction(rule, ownerStageId, otherStageId));
            } else if (prio == bestPriority) {
                outWinners.add(new MatchedInteraction(rule, ownerStageId, otherStageId));
            }
        }
        return bestPriority;
    }
}
