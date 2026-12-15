package dev.runrender.runtime.client;

import java.util.Arrays;

/** Reusable two-budget selector. Candidates are contiguous by playback and selection does not reorder them. */
final class ParticleMeshAllocator {
    private final int[] start, minimum, coverage, heapSize, heap;
    private final boolean[] covered, selected;

    ParticleMeshAllocator(int groups, int candidates) {
        start = new int[groups + 1];
        minimum = new int[groups];
        coverage = new int[groups];
        heapSize = new int[groups];
        heap = new int[candidates];
        covered = new boolean[groups];
        selected = new boolean[candidates];
    }

    /** Cost is measured in whole quads (four vertices). Grants are valid until the next select. */
    boolean[] select(int[] demand, int groups, int[] quads, long[] rank, int draws, int availableQuads) {
        start[0] = 0;
        for (int g = 0; g < groups; g++) start[g + 1] = start[g] + demand[g];
        int count = start[groups];
        long sum = 0;
        if (count <= draws) {
            for (int i = 0; i < count; i++) sum += quads[i];
            if (sum <= availableQuads) {
                Arrays.fill(selected, 0, count, true);
                return selected;
            }
        }
        Arrays.fill(selected, 0, count, false);
        Arrays.fill(covered, 0, groups, false);
        if (draws <= 0 || availableQuads <= 0) return selected;

        // Reserve the cheapest way to cover as many playbacks as the budgets permit.
        // With enough room for every group, choosing candidates by rank may spend
        // headroom but cannot take away another group's reserved minimum.
        int eligible = 0;
        for (int g = 0; g < groups; g++) {
            int low = Integer.MAX_VALUE;
            for (int i = start[g]; i < start[g + 1]; i++) low = Math.min(low, quads[i]);
            minimum[g] = low;
            if (low > availableQuads) continue;
            int i = eligible;
            while (i > 0 && minimum[coverage[i - 1]] > low) {
                coverage[i] = coverage[i - 1];
                i--;
            }
            coverage[i] = g;
            eligible++;
        }
        int reserved = 0;
        for (int i = 0; i < eligible && i < draws; i++) {
            int g = coverage[i];
            if (minimum[g] > availableQuads - reserved) break;
            covered[g] = true;
            reserved += minimum[g];
        }
        for (int g = 0; g < groups; g++) {
            if (!covered[g]) continue;
            reserved -= minimum[g];
            int best = -1;
            int fits = availableQuads - reserved;
            for (int i = start[g]; i < start[g + 1]; i++) {
                if (quads[i] <= fits && (best < 0 || before(i, best, rank))) best = i;
            }
            // The reserved minimum for this group always fits.
            selected[best] = true;
            availableQuads -= quads[best];
            draws--;
        }
        if (draws <= 0 || availableQuads <= 0) return selected;

        // Heapify each surviving group in its own scratch segment. Candidates that
        // cannot fit can be forgotten: remaining quads never increase this pass.
        for (int g = 0; g < groups; g++) {
            int lo = start[g], len = 0;
            for (int i = lo; i < start[g + 1]; i++) {
                if (!selected[i] && quads[i] <= availableQuads) heap[lo + len++] = i;
            }
            heapSize[g] = len;
            for (int i = len / 2 - 1; i >= 0; i--) sift(lo, len, i, rank);
        }
        boolean progress;
        do {
            progress = false;
            for (int g = 0; g < groups && draws > 0 && availableQuads > 0; g++) {
                int lo = start[g];
                while (heapSize[g] > 0) {
                    int id = heap[lo];
                    int len = --heapSize[g];
                    if (len > 0) {
                        heap[lo] = heap[lo + len];
                        sift(lo, len, 0, rank);
                    }
                    if (quads[id] > availableQuads) continue;
                    selected[id] = true;
                    availableQuads -= quads[id];
                    draws--;
                    progress = true;
                    break; // At most one additional mesh per group per round.
                }
            }
        } while (progress && draws > 0 && availableQuads > 0);
        return selected;
    }

    private void sift(int lo, int len, int i, long[] rank) {
        int item = heap[lo + i];
        for (int child = 2 * i + 1; child < len; child = 2 * i + 1) {
            if (child + 1 < len && before(heap[lo + child + 1], heap[lo + child], rank)) child++;
            if (!before(heap[lo + child], item, rank)) break;
            heap[lo + i] = heap[lo + child];
            i = child;
        }
        heap[lo + i] = item;
    }

    private static boolean before(int a, int b, long[] rank) {
        return rank[a] < rank[b] || (rank[a] == rank[b] && a < b);
    }
}
