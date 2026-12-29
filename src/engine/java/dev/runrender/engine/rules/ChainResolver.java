package dev.runrender.engine.rules;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.TargetConditionSpec;

import java.util.List;

/**
 * Pure deterministic radial strike and BFS chain-jump resolver reusable across any detector stage,
 * supporting both living targets and tagged active-stage relays under one shared visited graph.
 */
public final class ChainResolver {
    public record StageRelayNode(
            long stageInstanceId,
            double x,
            double y,
            double z,
            double radius
    ) {}

    public record StrikeEvent(
            int targetId,
            int sourceTargetId,
            double damage,
            boolean isChain,
            int hop,
            long stageInstanceId,
            long sourceStageInstanceId,
            boolean isStageRelay
    ) {
        public StrikeEvent(int targetId, int sourceTargetId, double damage, boolean isChain, int hop) {
            this(targetId, sourceTargetId, damage, isChain, hop, 0L, 0L, false);
        }
    }

    private ChainResolver() {}

    public static void resolvePulseAndChain(
            double originX, double originY, double originZ,
            double directRadius, double baseDamage,
            DetectorSpec.ChainSpec chain,
            TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates,
            TargetSelector.LosProbe los,
            List<StrikeEvent> outEvents
    ) {
        resolvePulseAndChain(originX, originY, originZ, directRadius, baseDamage, chain,
                condition, candidates, List.of(), los, outEvents);
    }

    public static void resolvePulseAndChain(
            double originX, double originY, double originZ,
            double directRadius, double baseDamage,
            DetectorSpec.ChainSpec chain,
            TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates,
            List<StageRelayNode> stageRelays,
            TargetSelector.LosProbe los,
            List<StrikeEvent> outEvents
    ) {
        resolvePulseAndChain(originX, originY, originZ, directRadius, baseDamage, chain,
                condition, candidates, stageRelays, los, null, 0, outEvents);
    }

    /** Uses the caller's already filtered, ordered direct targets; the full graph remains available for hops. */
    public static void resolvePulseAndChainFromSeeds(
            double originX, double originY, double originZ,
            double directRadius, double baseDamage,
            DetectorSpec.ChainSpec chain,
            TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates,
            List<StageRelayNode> stageRelays,
            TargetSelector.LosProbe los,
            int[] seeds, int seedCount,
            List<StrikeEvent> outEvents
    ) {
        resolvePulseAndChain(originX, originY, originZ, directRadius, baseDamage, chain,
                condition, candidates, stageRelays, los, seeds, seedCount, outEvents);
    }

    private static void resolvePulseAndChain(
            double originX, double originY, double originZ, double directRadius, double baseDamage,
            DetectorSpec.ChainSpec chain, TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates, List<StageRelayNode> stageRelays,
            TargetSelector.LosProbe los, int[] seeds, int seedCount, List<StrikeEvent> outEvents
    ) {
        outEvents.clear();
        int entityCount = candidates.size();
        int stageCount = stageRelays == null ? 0 : stageRelays.size();
        int totalNodes = entityCount + stageCount;
        if (totalNodes == 0 || directRadius <= 0.0) return;

        TargetConditionSpec cond = condition == null ? TargetConditionSpec.DEFAULT : condition;
        DetectorSpec.ChainSpec chainSpec = chain == null ? DetectorSpec.ChainSpec.NONE : chain;
        boolean[] hit = new boolean[totalNodes];
        int[] frontier = new int[totalNodes];
        int[] nextFrontier = new int[totalNodes];
        int frontierSize = 0;

        int directCount = seeds == null ? entityCount : seedCount;
        for (int j = 0; j < directCount; j++) {
            int i = seeds == null ? j : seeds[j];
            if (hit[i]) continue;
            TargetSelector.Candidate cand = candidates.get(i);
            if (seeds == null) {
                if (!TargetSelector.matchesCondition(cand, cond)) continue;
                if (cand.distanceToPoint(originX, originY, originZ) > directRadius + 1.0e-9) continue;
                if (cond.requireLos() && los != null
                        && !los.hasLineOfSight(originX, originY, originZ, cand.centerX(), cand.centerY(), cand.centerZ())) {
                    continue;
                }
            }
            hit[i] = true;
            frontier[frontierSize++] = i;
            outEvents.add(new StrikeEvent(cand.id(), -1, baseDamage, false, 0));
        }

        // If no living entity was inside the direct pulse radius, a tagged relay stage inside directRadius can seed the chain.
        if (frontierSize == 0 && stageCount > 0 && chainSpec.allowsStageRelays()) {
            for (int s = 0; s < stageCount; s++) {
                StageRelayNode relay = stageRelays.get(s);
                double dx = relay.x() - originX;
                double dy = relay.y() - originY;
                double dz = relay.z() - originZ;
                if (Math.hypot(Math.hypot(dx, dy), dz) > directRadius + relay.radius() + 1.0e-9) continue;
                if (cond.requireLos() && los != null && !los.hasLineOfSight(originX, originY, originZ, relay.x(), relay.y(), relay.z())) {
                    continue;
                }
                int nodeIdx = entityCount + s;
                hit[nodeIdx] = true;
                frontier[frontierSize++] = nodeIdx;
                outEvents.add(new StrikeEvent(-1, -1, 0.0, false, 0, relay.stageInstanceId(), 0L, true));
            }
        }

        expandChainFromFrontier(frontier, frontierSize, nextFrontier, hit, baseDamage,
                chainSpec, cond, candidates, stageRelays, los, outEvents);
    }

    /**
     * Expands chain jumps starting from a single already-struck seed target (used by projectiles/beams/single-target hits).
     */
    public static void resolveChainFromSeed(
            int seedCandidateIndex, double seedDamage,
            DetectorSpec.ChainSpec chain,
            TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates,
            TargetSelector.LosProbe los,
            List<StrikeEvent> outEvents
    ) {
        resolveChainFromSeed(seedCandidateIndex, seedDamage, chain, condition, candidates, List.of(), los, outEvents);
    }

    public static void resolveChainFromSeed(
            int seedCandidateIndex, double seedDamage,
            DetectorSpec.ChainSpec chain,
            TargetConditionSpec condition,
            List<TargetSelector.Candidate> candidates,
            List<StageRelayNode> stageRelays,
            TargetSelector.LosProbe los,
            List<StrikeEvent> outEvents
    ) {
        outEvents.clear();
        int entityCount = candidates.size();
        int stageCount = stageRelays == null ? 0 : stageRelays.size();
        int totalNodes = entityCount + stageCount;
        if (seedCandidateIndex < 0 || seedCandidateIndex >= entityCount || chain == null || !chain.active()) return;
        TargetConditionSpec cond = condition == null ? TargetConditionSpec.DEFAULT : condition;
        boolean[] hit = new boolean[totalNodes];
        hit[seedCandidateIndex] = true;
        int[] frontier = new int[totalNodes];
        int[] nextFrontier = new int[totalNodes];
        frontier[0] = seedCandidateIndex;
        expandChainFromFrontier(frontier, 1, nextFrontier, hit, seedDamage,
                chain, cond, candidates, stageRelays, los, outEvents);
    }

    private static void expandChainFromFrontier(
            int[] frontier, int frontierSize, int[] nextFrontier, boolean[] hit,
            double startDamage, DetectorSpec.ChainSpec chainSpec, TargetConditionSpec cond,
            List<TargetSelector.Candidate> candidates, List<StageRelayNode> stageRelays,
            TargetSelector.LosProbe los, List<StrikeEvent> outEvents
    ) {
        if (frontierSize == 0 || !chainSpec.active() || startDamage <= 0.0) return;

        int entityCount = candidates.size();
        int stageCount = stageRelays == null ? 0 : stageRelays.size();
        int totalNodes = entityCount + stageCount;
        double chainMax = chainSpec.range() + 1.0e-9;
        double hopDamage = startDamage;

        for (int hop = 1; hop <= chainSpec.maxHops() && frontierSize > 0; hop++) {
            hopDamage *= chainSpec.damageMultiplier();
            if (hopDamage <= 1.0e-6) break;
            int nextSize = 0;

            for (int nodeIdx = 0; nodeIdx < totalNodes; nodeIdx++) {
                if (hit[nodeIdx]) continue;
                boolean isStageNode = nodeIdx >= entityCount;
                if (isStageNode) {
                    StageRelayNode dstStage = stageRelays.get(nodeIdx - entityCount);
                    if (alreadyVisitedStage(hit, stageRelays, entityCount, dstStage.stageInstanceId())) continue;
                } else {
                    TargetSelector.Candidate cand = candidates.get(nodeIdx);
                    if (!TargetSelector.matchesCondition(cand, cond)) continue;
                }

                double dstX = nodeCenterX(nodeIdx, entityCount, candidates, stageRelays);
                double dstY = nodeCenterY(nodeIdx, entityCount, candidates, stageRelays);
                double dstZ = nodeCenterZ(nodeIdx, entityCount, candidates, stageRelays);

                int bestSrcIdx = -1;
                double bestDist = Double.POSITIVE_INFINITY;
                for (int f = 0; f < frontierSize; f++) {
                    int srcIdx = frontier[f];
                    double dist = nodeDistance(srcIdx, nodeIdx, entityCount, candidates, stageRelays);
                    if (dist > chainMax) continue;
                    boolean better = dist < bestDist - 1.0e-9
                            || (Math.abs(dist - bestDist) <= 1.0e-9
                            && (bestSrcIdx < 0 || nodeTieId(srcIdx, entityCount, candidates, stageRelays)
                            < nodeTieId(bestSrcIdx, entityCount, candidates, stageRelays)));
                    if (!better) continue;

                    double srcX = nodeCenterX(srcIdx, entityCount, candidates, stageRelays);
                    double srcY = nodeCenterY(srcIdx, entityCount, candidates, stageRelays);
                    double srcZ = nodeCenterZ(srcIdx, entityCount, candidates, stageRelays);
                    if (cond.requireLos() && los != null && !los.hasLineOfSight(srcX, srcY, srcZ, dstX, dstY, dstZ)) {
                        continue;
                    }
                    bestDist = dist;
                    bestSrcIdx = srcIdx;
                }

                if (bestSrcIdx >= 0) {
                    hit[nodeIdx] = true;
                    nextFrontier[nextSize++] = nodeIdx;
                    boolean srcIsStage = bestSrcIdx >= entityCount;
                    int srcEntityId = srcIsStage ? -1 : candidates.get(bestSrcIdx).id();
                    long srcStageId = srcIsStage ? stageRelays.get(bestSrcIdx - entityCount).stageInstanceId() : 0L;
                    if (isStageNode) {
                        long dstStageId = stageRelays.get(nodeIdx - entityCount).stageInstanceId();
                        outEvents.add(new StrikeEvent(-1, srcEntityId, 0.0, true, hop, dstStageId, srcStageId, true));
                    } else {
                        int dstEntityId = candidates.get(nodeIdx).id();
                        outEvents.add(new StrikeEvent(dstEntityId, srcEntityId, hopDamage, true, hop, 0L, srcStageId, false));
                    }
                }
            }
            System.arraycopy(nextFrontier, 0, frontier, 0, nextSize);
            frontierSize = nextSize;
        }
    }

    private static boolean alreadyVisitedStage(boolean[] hit, List<StageRelayNode> relays, int entityCount, long stageId) {
        for (int s = 0; s < relays.size(); s++) {
            if (hit[entityCount + s] && relays.get(s).stageInstanceId() == stageId) return true;
        }
        return false;
    }

    private static double nodeCenterX(int idx, int entityCount, List<TargetSelector.Candidate> cands, List<StageRelayNode> relays) {
        return idx < entityCount ? cands.get(idx).centerX() : relays.get(idx - entityCount).x();
    }

    private static double nodeCenterY(int idx, int entityCount, List<TargetSelector.Candidate> cands, List<StageRelayNode> relays) {
        return idx < entityCount ? cands.get(idx).centerY() : relays.get(idx - entityCount).y();
    }

    private static double nodeCenterZ(int idx, int entityCount, List<TargetSelector.Candidate> cands, List<StageRelayNode> relays) {
        return idx < entityCount ? cands.get(idx).centerZ() : relays.get(idx - entityCount).z();
    }

    private static long nodeTieId(int idx, int entityCount, List<TargetSelector.Candidate> cands, List<StageRelayNode> relays) {
        return idx < entityCount ? cands.get(idx).id() : relays.get(idx - entityCount).stageInstanceId();
    }

    private static double nodeDistance(
            int srcIdx, int dstIdx, int entityCount,
            List<TargetSelector.Candidate> cands, List<StageRelayNode> relays
    ) {
        boolean srcStage = srcIdx >= entityCount;
        boolean dstStage = dstIdx >= entityCount;
        if (!srcStage && !dstStage) {
            return cands.get(dstIdx).distanceToBox(cands.get(srcIdx));
        }
        if (srcStage && !dstStage) {
            StageRelayNode r = relays.get(srcIdx - entityCount);
            return Math.max(0.0, cands.get(dstIdx).distanceToPoint(r.x(), r.y(), r.z()) - r.radius());
        }
        if (!srcStage) {
            StageRelayNode r = relays.get(dstIdx - entityCount);
            return Math.max(0.0, cands.get(srcIdx).distanceToPoint(r.x(), r.y(), r.z()) - r.radius());
        }
        StageRelayNode a = relays.get(srcIdx - entityCount);
        StageRelayNode b = relays.get(dstIdx - entityCount);
        double d = Math.hypot(Math.hypot(a.x() - b.x(), a.y() - b.y()), a.z() - b.z());
        return Math.max(0.0, d - a.radius() - b.radius());
    }
}
