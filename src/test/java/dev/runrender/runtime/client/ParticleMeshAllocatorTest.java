package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleMeshAllocatorTest {
    @Test void reservesCoverageBeforeSpendingOnHeavyNearMeshes() {
        var a = new ParticleMeshAllocator(2, 6);
        // With 150 quads, a near-first allocation could draw two near meshes
        // and leave the farther group invisible, even though both can fit.
        var s = a.select(new int[]{3, 3}, 2, new int[]{75, 75, 75, 5, 5, 5},
                new long[]{0, 1, 2, 0, 1, 2}, 4, 150);
        assertArrayEquals(new boolean[]{true, false, false, true, true, true}, s);
    }

    @Test void preservesAnAffordableCandidateWhenThePreferredMeshWouldStarveAnotherGroup() {
        var a = new ParticleMeshAllocator(2, 3);
        assertArrayEquals(new boolean[]{false, true, true}, a.select(new int[]{2, 1}, 2,
                new int[]{100, 20, 50}, new long[]{0, 1, 0}, 2, 100));
    }

    @Test void grantsFullAndRestoresSharesWhenGroupsLeaveOrReenter() {
        var a = new ParticleMeshAllocator(3, 8);
        int[] costs = {1,1,1,1,1,1,1,1};
        long[] rank = {0,1,2,3,0,1,2,3};
        var s = a.select(new int[]{1, 3, 4}, 3, costs, rank, 5, 20);
        assertArrayEquals(new int[]{1, 2, 2}, grants(s, new int[]{1, 3, 4}));
        s = a.select(new int[]{1, 0, 4}, 3, costs, rank, 5, 20);
        assertArrayEquals(new int[]{1, 0, 4}, grants(s, new int[]{1, 0, 4}));
        s = a.select(new int[]{1, 3, 4}, 3, costs, rank, 5, 20);
        assertArrayEquals(new int[]{1, 2, 2}, grants(s, new int[]{1, 3, 4}));
        s = a.select(new int[]{1, 3, 4}, 3, costs, rank, 0, 20);
        assertArrayEquals(new int[]{0, 0, 0}, grants(s, new int[]{1, 3, 4}));
    }

    @Test void sixGroupsShare512AndReturnUnusedSlotsAfterOrdinaryDraws() {
        var a = new ParticleMeshAllocator(6, 1800);
        int[] demand = {300,300,300,300,300,300};
        int[] costs = new int[1800];
        Arrays.fill(costs, 1);
        long[] rank = new long[1800];
        for (int i = 0; i < rank.length; i++) rank[i] = 1800 - i;
        var s = a.select(demand, 6, costs, rank, 512, 72_000);
        assertArrayEquals(new int[]{86,86,85,85,85,85}, grants(s, demand));
        s = a.select(demand, 6, costs, rank, 512 - 150, 72_000);
        assertArrayEquals(new int[]{61,61,60,60,60,60}, grants(s, demand));
        assertFalse(s[0]);
        assertTrue(s[299]);
    }

    @Test void stableLifetimePrioritiesSurviveCompaction() {
        var a = new ParticleMeshAllocator(2, 6);
        assertArrayEquals(new boolean[]{false,true,false,false,true,false}, a.select(new int[]{3,3}, 2,
                new int[]{2,2,2,2,2,2}, new long[]{9,1,3,9,1,3}, 2, 10));
        assertArrayEquals(new boolean[]{true,false,false,true,false,false}, a.select(new int[]{3,3}, 2,
                new int[]{2,2,2,2,2,2}, new long[]{1,3,9,1,3,9}, 2, 10));
    }

    @Test void fuzzNeverOverflowsAndMaximizesInitialCoverage() {
        var rng = new Random(346113L);
        var a = new ParticleMeshAllocator(14, 420);
        for (int pass = 0; pass < 12_000; pass++) {
            int[] demand = rng.ints(rng.nextInt(15), 0, 30).toArray();
            int n = Arrays.stream(demand).sum();
            int[] cost = rng.ints(n, 1, 175).toArray();
            long[] rank = rng.longs(n).toArray();
            int draws = rng.nextInt(70), quads = rng.nextInt(3500);
            var s = a.select(demand, demand.length, cost, rank, draws, quads);
            int used = 0, meshCount = 0, i = 0, actualCoverage = 0;
            int[] minimums = new int[demand.length];
            for (int g = 0; g < demand.length; g++) {
                minimums[g] = Integer.MAX_VALUE;
                int covered = 0;
                for (int end = i + demand[g]; i < end; i++) {
                    minimums[g] = Math.min(minimums[g], cost[i]);
                    if (s[i]) {
                        used += cost[i];
                        meshCount++;
                        covered++;
                    }
                }
                if (covered > 0) actualCoverage++;
            }
            assertTrue(used <= quads && meshCount <= draws);
            Arrays.sort(minimums);
            int idealCoverage = 0, headroom = quads;
            for (int low : minimums) {
                if (idealCoverage == draws || low > headroom) break;
                headroom -= low;
                idealCoverage++;
            }
            assertEquals(idealCoverage, actualCoverage);
            if (meshCount < draws) {
                for (int j = 0; j < n; j++) assertTrue(s[j] || cost[j] > quads - used);
            }
        }
    }

    private static int[] grants(boolean[] selection, int[] demand) {
        int[] result = new int[demand.length];
        int at = 0;
        for (int i = 0; i < demand.length; i++) {
            for (int end = at + demand[i]; at < end; at++) if (selection[at]) result[i]++;
        }
        return result;
    }
}
