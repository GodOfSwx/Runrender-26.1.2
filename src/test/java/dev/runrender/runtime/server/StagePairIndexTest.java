package dev.runrender.runtime.server;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class StagePairIndexTest {
    @Test
    void candidatesMatchBruteForceInOriginalOrderAcrossSuccessiveLayouts() {
        var index = new StagePairIndex();
        var random = new Random(12345);
        for (int n : new int[]{3, 0, 64, 2, 31, 128}) {
            Object[] levels = new Object[n];
            Object[] worlds = {new Object(), new Object(), new Object()};
            boolean[] owns = new boolean[n];
            index.begin(n);
            for (int i = n - 1; i >= 0; i--) {
                levels[i] = worlds[random.nextInt(worlds.length)];
                owns[i] = random.nextInt(4) == 0;
                index.add(i, levels[i], owns[i]);
            }
            index.finish();
            for (int i = 0; i < n; i++) {
                int j = index.next(i, owns[i]);
                for (int expected = i + 1; expected < n; expected++) {
                    if (levels[expected] == levels[i] && (owns[i] || owns[expected])) {
                        assertEquals(expected, j);
                        j = index.next(j, owns[i]);
                    }
                }
                assertEquals(-1, j);
            }
        }
    }
}
