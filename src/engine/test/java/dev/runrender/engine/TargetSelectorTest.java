package dev.runrender.engine;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.model.TargetConditionSpec.Priority;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.engine.rules.TargetSelector.Candidate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class TargetSelectorTest {
    private static Candidate cand(int id, double distX, double hpRatio, boolean hasReq, int prioStacks, boolean locked) {
        return new Candidate(id, distX - 0.3, 0.0, -0.3, distX + 0.3, 1.8, 0.3,
                hpRatio, hasReq, prioStacks, locked);
    }

    @Test
    void filtersByRequiredStatusHealthThresholdAndForwardConeAndSortsByPriority() {
        List<Candidate> pool = List.of(
                cand(1, 2.0, 0.90, false, 0, false),
                cand(2, 4.0, 0.25, true, 1, false),
                cand(3, 5.0, 0.60, true, 3, true),
                cand(4, -3.0, 0.15, true, 0, false) // behind +X forward cone
        );

        // Require status + HP <= 0.65 + forward cone cos >= 0.5 -> picks ID 2 or 3 depending on priority.
        var lowestHp = new TargetConditionSpec(true, "runrender:mark", "", 0.65, Priority.LOWEST_HP);
        int idxLowest = TargetSelector.pickBestIndex(0, 0.9, 0, 1, 0, 0, 0.5, 10.0,
                lowestHp, pool, (x0, y0, z0, x1, y1, z1) -> true);
        assertEquals(2, pool.get(idxLowest).id());

        var mostStacks = new TargetConditionSpec(true, "runrender:mark", "runrender:mark", 0.65, Priority.MOST_STATUS_STACKS);
        int idxStacks = TargetSelector.pickBestIndex(0, 0.9, 0, 1, 0, 0, 0.5, 10.0,
                mostStacks, pool, (x0, y0, z0, x1, y1, z1) -> true);
        assertEquals(3, pool.get(idxStacks).id());

        int[] ordered = new int[4];
        int count = TargetSelector.collectOrdered(0, 0.9, 0, 10.0, lowestHp, pool,
                (x0, y0, z0, x1, y1, z1) -> true, 2, ordered);
        assertEquals(2, count);
        assertEquals(4, pool.get(ordered[0]).id());
        assertEquals(2, pool.get(ordered[1]).id());
    }

    @Test
    void almostFullConeStillRejectsTheRearUntilExplicitlyDisabled() {
        var pool = List.of(cand(1, -2, 1, true, 0, false), cand(2, 4, 1, true, 0, false));
        assertEquals(1, TargetSelector.pickBestIndex(0, 0.9, 0, 1, 0, 0, Math.cos(Math.toRadians(179.5)),
                10, null, pool, null));
        assertEquals(0, TargetSelector.pickBestIndex(0, 0.9, 0, 1, 0, 0, -1, 10, null, pool, null));
    }

    @Test
    void topKSeesTheBestBeyondScratchCapacityAndKeepsStableOrder() {
        var pool = new ArrayList<Candidate>();
        for (int i = 0; i < 257; i++) pool.add(cand(256 - i, 256 - i, 1, true, 0, false));
        int[] scratch = new int[256];
        for (int k : new int[]{1, 8, 0, 300}) {
            int count = TargetSelector.collectOrdered(0, 0, 0, 300, null, pool, null, k, scratch);
            assertEquals(k == 1 || k == 8 ? k : 256, count);
            for (int j = 0; j < count; j++) assertEquals(j, pool.get(scratch[j]).id());
        }
        assertEquals(0, TargetSelector.collectOrdered(0, 0, 0, 300, null, pool, null, 0, new int[0]));
        var same = cand(7, 1, .25, true, 1, false);
        int[] ties = new int[2];
        assertEquals(2, TargetSelector.collectOrdered(0, 0, 0, 10, null,
                List.of(same, same, same), null, 2, ties));
        assertArrayEquals(new int[]{0, 1}, ties);
    }

    @Test
    void matchedPrefixRanksSparseOriginalIndicesInPlaceWithoutAnImplicitLimit() {
        var pool = new ArrayList<Candidate>();
        var matches = new ArrayList<Integer>();
        for (int i = 0; i < 520; i++) {
            pool.add(cand(i, i, (i + 1) / 520.0, i != 519, i == 1 ? 1 : 0, false));
            if (i % 2 != 0) matches.add(i);
        }
        var condition = new TargetConditionSpec(false, "test:required", "test:marked", 1, Priority.HIGHEST_HP);
        int[] indices = new int[pool.size()];
        for (int seed = 0; seed < 5; seed++) {
            Collections.shuffle(matches, new Random(seed));
            for (int cap : new int[]{1, 2, 256, 0}) {
                Arrays.fill(indices, 518); // High-HP non-contact outside the input prefix.
                for (int i = 0; i < matches.size(); i++) indices[i] = matches.get(i);
                int n = TargetSelector.collectMatchedOrdered(0, 0, 0, condition, pool, cap, indices, matches.size());
                assertEquals(cap == 0 ? 259 : cap, n); // 519 fails the required status.
                assertEquals(1, indices[0], "Prioritized mark precedes HP ranking");
                for (int i = 1; i < n; i++) assertEquals(519 - 2 * i, indices[i]);
            }
        }
        assertEquals(0, TargetSelector.collectMatchedOrdered(0, 0, 0, condition, pool, 1, indices, 0));
    }

    @Test
    void cylinderRejectsOutOfShapePrioritiesBeforeLosAndTopK() {
        var corner = new Candidate(1, 1.3, 0, 1.3, 1.9, 1.8, 1.9, .05, true, 0, false);
        var edge = cand(2, 2.0, .8, true, 0, false);
        var condition = new TargetConditionSpec(true, "", "", 1, Priority.LOWEST_HP);
        int[] selected = new int[1];
        for (var pool : List.of(List.of(corner, edge), List.of(edge, corner))) {
            int[] probes = {0};
            int count = TargetSelector.collectCylinderOrdered(0, 0, 0, 2, condition, pool,
                    (x, y, z, tx, ty, tz) -> { probes[0]++; return true; }, 1, selected);
            assertEquals(1, count);
            assertEquals(edge, pool.get(selected[0]));
            assertEquals(1, probes[0], "outside corner must not trigger LOS work");
        }
    }

    @Test
    void cylinderKeepsVerticalOverlapHorizontalToleranceAndThreeDimensionalOrdering() {
        var pool = List.of(
                new Candidate(1, 0, 1.9, 0, .2, 3.7, .2, 1, true, 0, false),
                new Candidate(2, 0, 2, 0, .2, 3.8, .2, 1, true, 0, false),
                new Candidate(3, 0, -3.8, 0, .2, -2, .2, 1, true, 0, false),
                cand(4, 1, 1, true, 0, false),
                cand(5, 2 + 0.5e-9, 1, true, 0, false),
                cand(6, 2 + 2e-9, 1, true, 0, false));
        int[] selected = new int[pool.size()];
        int count = TargetSelector.collectCylinderOrdered(0, 0, 0, 2, null, pool, null, 0, selected);
        assertEquals(3, count);
        assertArrayEquals(new int[]{3, 4, 0}, Arrays.copyOf(selected, count));
    }

    @Test
    void shuffledTopKMatchesFullReferenceIncludingFiltersAndVisibility() {
        var pool = new ArrayList<Candidate>();
        for (int i = 0; i < 1024; i++) {
            pool.add(cand(i, i % 23, (i % 8) / 8.0, (i % 11) != 0, i % 4, (i % 7) == 0));
        }
        Collections.shuffle(pool, new Random(734181));
        for (Priority p : Priority.values()) {
            var condition = new TargetConditionSpec(true, "test:required", "test:marked", 0.75, p);
            var expected = new ArrayList<Integer>();
            for (int i = 0; i < pool.size(); i++) {
                Candidate c = pool.get(i);
                if (c.hasRequiredStatus() && c.healthRatio() <= 0.75
                        && c.centerX() >= 2 && c.distanceSqToPoint(0, 0, 0) <= 225) expected.add(i);
            }
            Comparator<Candidate> primary = switch (p) {
                case LOWEST_HP -> Comparator.comparingDouble(Candidate::healthRatio);
                case HIGHEST_HP -> Comparator.comparingDouble(Candidate::healthRatio).reversed();
                case LOCKED_TARGET -> Comparator.comparing(Candidate::isLockedTarget).reversed();
                case MOST_STATUS_STACKS -> Comparator.comparingInt(Candidate::prioritizedStatusStacks).reversed();
                case NEAREST -> Comparator.comparingDouble(c -> c.distanceSqToPoint(0, 0, 0));
            };
            Comparator<Candidate> order = Comparator.<Candidate, Boolean>comparing(c -> c.prioritizedStatusStacks() == 0)
                    .thenComparing(primary).thenComparingDouble(c -> c.distanceSqToPoint(0, 0, 0))
                    .thenComparingInt(Candidate::id);
            expected.sort((a, b) -> order.compare(pool.get(a), pool.get(b)));
            for (int k : new int[]{1, 8, 37, 0}) {
                int[] indices = new int[37];
                int n = TargetSelector.collectOrdered(0, 0, 0, 15, condition, pool,
                        (x0, y0, z0, x1, y1, z1) -> x1 >= 2, k, indices);
                assertEquals(Math.min(expected.size(), k == 0 ? 37 : k), n);
                assertArrayEquals(expected.stream().limit(n).mapToInt(Integer::intValue).toArray(),
                        Arrays.copyOf(indices, n), p + ", k=" + k);
            }
        }
    }

    @Test
    void nearEqualSecondaryDistancesHavePermutationIndependentTies() {
        var pool = new ArrayList<Candidate>();
        for (int i = 0; i < 3; i++) {
            double x = Math.sqrt(1.0 + i * 0.70e-9);
            pool.add(new Candidate(3 - i, x, 0, 0, x, 0, 0, 1, true, 0, false));
        }
        var cond = new TargetConditionSpec(false, "", "", 1, Priority.LOWEST_HP);
        for (int seed = 0; seed < 12; seed++) {
            Collections.shuffle(pool, new Random(seed));
            int[] indices = new int[2];
            assertEquals(2, TargetSelector.collectOrdered(0, 0, 0, 2, cond, pool, null, 2, indices));
            assertEquals(3, pool.get(indices[0]).id());
            assertEquals(1, pool.get(indices[1]).id());
        }
    }

    @Test
    void chainFromSeedFiltersChainTargetsByRequiredStatus() {
        List<Candidate> pool = List.of(
                cand(10, 1.0, 1.0, true, 1, false),
                cand(11, 2.2, 1.0, false, 0, false), // closer, lacks required mark
                cand(12, 2.5, 1.0, true, 1, false)   // has required mark
        );
        var chain = new DetectorSpec.ChainSpec(3.0, 0.5, 1, "", "");
        var cond = new TargetConditionSpec(false, "runrender:mark", "", 1.0, Priority.NEAREST);
        List<ChainResolver.StrikeEvent> out = new ArrayList<>();
        ChainResolver.resolveChainFromSeed(0, 8.0, chain, cond, pool, null, out);

        assertEquals(1, out.size());
        assertEquals(12, out.getFirst().targetId());
        assertEquals(10, out.getFirst().sourceTargetId());
        assertEquals(4.0, out.getFirst().damage(), 1.0e-9);
    }

    @Test
    void collectOrderedScansAllCandidatesEvenWhenOutputBufferIsSmallerThanPool() {
        List<Candidate> pool = List.of(
                cand(1, 9.0, 1.0, true, 0, false),
                cand(2, 8.0, 1.0, true, 0, false),
                cand(3, 7.0, 1.0, true, 0, false),
                cand(4, 2.0, 1.0, true, 0, false),
                cand(5, 1.0, 1.0, true, 0, false)
        );
        int[] ordered = new int[2];
        int count = TargetSelector.collectOrdered(0, 0.9, 0, 10.0, TargetConditionSpec.DEFAULT, pool, null, 2, ordered);
        assertEquals(2, count);
        assertEquals(5, pool.get(ordered[0]).id());
        assertEquals(4, pool.get(ordered[1]).id());
    }
}
