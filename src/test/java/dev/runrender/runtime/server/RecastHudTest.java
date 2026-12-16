package dev.runrender.runtime.server;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.ComboChainTracker;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.runtime.network.EnginePayloads;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class RecastHudTest {
    private final EngineServerState state = new EngineServerState();
    private final UUID id = UUID.randomUUID();
    private static final String ZONE = """
            {"schema_version":2,"id":"test:zone","energy_cost":10,
             "stage":{"motion":{"mode":"STATIONARY"},"effects":{"recast_damage":1}},
             "recast":{"enabled":true,"min_delay_ticks":2,"energy_cost":7},
             "vfx":{"asset":"test:sample"}}
            """;
    private final SkillSpec zone = SkillJsonReader.parseSkill(ZONE);

    private EnginePayloads.ActiveSlotHud slot(long now) {
        return EngineHudSync.activeSlot(state, id, null, zone, null, null, now);
    }

    @Test
    void armedCostUsesCapturedExpressionAndIncludesFinalCastableTick() {
        assertEquals(10, slot(1).energyCost());
        var captured = SkillJsonReader.parseSkill(ZONE.replace(":7}", ":\"4 + caster.hp\"}")).recast();
        state.recasts.arm(id, zone.id(), 23, 12, 17, captured);
        assertEquals(RecastTracker.Status.TOO_EARLY, state.recasts.peek(id, zone.id(), 10).status());
        for (int now : new int[]{10, 12, 17}) {
            var quoted = slot(now);
            assertEquals(4, quoted.energyCost());
            assertEquals(18, quoted.recastExpiresServerTick());
        }
        assertEquals(RecastTracker.Status.READY, state.recasts.peek(id, zone.id(), 17).status());
        assertEquals(10, slot(18).energyCost());
        assertEquals(0, slot(18).recastExpiresServerTick());
    }

    @Test
    void disarmRestoresBasePriceAndExpiredPublishedSlotStillNeedsRefresh() {
        state.recasts.arm(id, zone.id(), 23, 11, 16, zone.recast());
        var dock = new EnginePayloads.DockSync(List.of(slot(12)), 0, 0, 1, List.of(), 0);
        assertTrue(EngineHudSync.dockNeedsPeriodicTick(dock, 20));
        assertEquals(7, slot(12).energyCost());
        state.recasts.disarmIfId(id, zone.id(), 23);
        assertEquals(10, slot(12).energyCost());
        assertEquals(0, slot(12).recastExpiresServerTick());
    }

    @Test
    void offDockRecastPriceVariesButUnrelatedComboKeepsItsNextStep() {
        assertTrue(EngineHudSync.catalogOption(zone).dynamicEnergyCost());
        var combo = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:combo","energy_cost":15,
                 "stages":[{"id":"a","motion":{"mode":"STRAIGHT"}},{"id":"b","motion":{"mode":"STRAIGHT"}}],
                 "combo_chain":{"steps":[{"stage":"a","energy_cost":7},{"stage":"b","energy_cost":2}]},
                 "vfx":{"asset":"test:sample"}}
                """);
        var active = new ComboChainTracker.ActiveCombo(id, combo.id(), 1, 1, 30);
        assertEquals(2, EngineHudSync.activeSlot(state, id, null, combo, active, null, 12).energyCost());
    }

    @Test
    void singleTickRecastKeepsItsQuoteThroughTheOnlyReadyTick() {
        state.recasts.arm(id, zone.id(), 23, 12, 12, zone.recast());
        assertEquals(RecastTracker.Status.TOO_EARLY, state.recasts.peek(id, zone.id(), 11).status());
        assertEquals(RecastTracker.Status.READY, state.recasts.peek(id, zone.id(), 12).status());
        assertEquals(7, slot(12).energyCost());
        assertEquals(13, slot(12).recastExpiresServerTick());
        assertEquals(10, slot(13).energyCost());
        assertEquals(0, slot(13).recastExpiresServerTick());
    }
}
