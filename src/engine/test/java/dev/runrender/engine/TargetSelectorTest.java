package dev.runrender.engine;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.model.TargetConditionSpec.Priority;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.engine.rules.TargetSelector.Candidate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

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
