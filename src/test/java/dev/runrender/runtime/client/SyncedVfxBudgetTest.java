package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class SyncedVfxBudgetTest {
    @Test
    void nearbyAndReplacementStartsCanUseReservedSlotsButNeverExceedHardLimits() {
        var budget = new SyncedVfxBudget(4, 1, 3, 1);
        assertTrue(budget.tryStart(2, false, false));
        assertFalse(budget.tryStart(3, false, false));
        assertTrue(budget.tryStart(3, false, true));
        assertFalse(budget.tryStart(4, false, true));
        assertTrue(budget.tryStart(4, true, false));
        assertFalse(budget.tryStart(4, true, true));
        budget.nextTick();
        assertFalse(budget.tryStart(4, false, true));
        assertTrue(budget.tryStart(4, true, false));
    }

    @Test
    void rejectedNewStartsDoNotConsumeReservedAttemptsOrReplenishThem() {
        var budget = new SyncedVfxBudget(8, 2, 3, 1);
        assertTrue(budget.tryStart(0, false, false));
        assertTrue(budget.tryStart(0, false, false));
        assertFalse(budget.tryStart(0, false, false));
        assertTrue(budget.tryStart(0, false, true));
        assertFalse(budget.tryStart(0, false, true));
        budget.nextTick();
        assertTrue(budget.tryStart(0, false, false));
    }
}
