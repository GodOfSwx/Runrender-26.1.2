package dev.runrender.engine;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.EnergyPool;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EnergyReloadTest {
    private static SkillSpec.EngineResourceConfig config(double max, double regen) {
        return new SkillSpec.EngineResourceConfig(max, regen, "");
    }

    @Test
    void enablingRegenerationDoesNotApplyItToEarlierTicks() {
        var pool = new EnergyPool(config(100, 0));
        var actor = new UUID(0, 1);
        assertTrue(pool.trySpend(actor, 80, 0));
        assertTrue(pool.tick(100).isEmpty());
        pool.reconfigure(config(100, 1), 100);
        assertEquals(20, pool.current(actor, 100));
        assertEquals(21, pool.current(actor, 101));
    }

    @Test
    void reloadSettlesActiveBalanceButDoesNotRegenerateFrozenBalance() {
        var pool = new EnergyPool(config(100, 1));
        var active = new UUID(0, 1);
        var frozen = new UUID(0, 2);
        assertTrue(pool.trySpend(active, 80, 0));
        assertTrue(pool.trySpend(frozen, 80, 0));
        pool.freeze(frozen, 5);
        pool.reconfigure(config(35, 0), 20);
        assertEquals(35, pool.current(active, 20));
        assertEquals(25, pool.current(frozen, 20));
        pool.reconfigure(config(100, 2), 40);
        pool.unfreeze(frozen, 45);
        assertEquals(25, pool.current(frozen, 45));
        assertEquals(27, pool.current(frozen, 46));
    }
}
