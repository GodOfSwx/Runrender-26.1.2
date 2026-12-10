package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.SpawnPatternSpec;
import dev.runrender.engine.rules.SpawnPatternCalculator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class DynamicSpawnCountTest {
    private static SpawnPatternSpec parse(String mode, String count) {
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:dynamic","stage":{"motion":{"mode":"STATIONARY"},
                "spawn_pattern":{"mode":"%s","count":%s,"nearby_radius":6}},
                "vfx":{"asset":"test:fx"}}
                """.formatted(mode, count)).entryStage().spawnPattern();
    }

    @Test
    void resolvedContextDrivesActualSpawnSlotsAndStaggerTiming() {
        var p = parse("STAGGERED_SALVO", "\"1 + floor(charge_ratio * 4) + min(caster.stacks('test:focus'), nearby_targets)\"");
        assertEquals(6.0, p.nearbyRadius());
        var ctx = new ExprContext();
        ctx.setStageParams(0.75, 1, 1, 1, 0);
        ctx.setNearbyTargets(2);
        ctx.setStackValue(0, 5);
        assertEquals("test:focus", p.countExpr().compiled().stackPrimaryId(0));
        assertTrue(p.countExpr().compiled().usesNearbyTargets());
        var slots = SpawnPatternCalculator.generate(p.resolved(p.countExpr().eval(ctx)), 0, 0, 1, 457L);
        assertEquals(6, slots.size());
        assertEquals(15, slots.getLast().delayTicks());
        assertEquals(6, slots.getLast().total());
    }

    @Test
    void roundingBoundsAndFixedCountCompatibility() {
        var dynamic = parse("RING", "\"charge_ratio * 5\"");
        assertFalse(dynamic.countExpr().compiled().usesNearbyTargets());
        assertEquals(3, dynamic.resolved(2.5).count());
        assertEquals(32, dynamic.resolved(1e60).count());
        assertEquals(1, dynamic.resolved(-4).count());
        assertEquals(1, dynamic.resolved(Double.NaN).count());
        var legacy = parse("RING", "4");
        assertSame(legacy, legacy.resolved(9));
        assertEquals(4, SpawnPatternCalculator.generate(legacy, 0, 0, 1, 0).size());
        assertEquals(1, parse("SINGLE", "\"nearby_targets\"").effectiveCount());
    }

    @Test
    void invalidInputIsRejectedAtPackLoadAndVariableScopeDoesNotLeak() {
        assertThrows(IllegalArgumentException.class, () -> parse("RING", "1.5"));
        assertThrows(IllegalArgumentException.class, () -> parse("RING", "33"));
        assertThrows(IllegalArgumentException.class, () -> parse("RING", "\"bogus\""));
        assertThrows(IllegalArgumentException.class, () -> parse("RING", "\"" + " ".repeat(129) + "1\""));
        assertThrows(IllegalArgumentException.class, () -> ExprValue.parse("nearby_targets"));
        var ctx = new ExprContext();
        ctx.setNearbyTargets(5);
        ctx.setStageParams(0, 1, 1, 1, 0);
        assertEquals(0, ExprValue.parseSpawnCount("nearby_targets").eval(ctx));
    }
}
