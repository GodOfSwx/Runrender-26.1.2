package dev.runrender.runtime.server;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.network.EnginePayloads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class HudResourceSettlementTest {
    private final EngineServerState state = new EngineServerState();
    private final UUID id = UUID.randomUUID();

    private List<UUID> recipients(long now) {
        var ids = new ArrayList<UUID>();
        // Resolve no live players: count requests before packet equality can mask redundant work.
        EngineHudSync.settleResources(null, state, now, (server, uid) -> {
            ids.add(uid);
            return null;
        });
        return ids;
    }

    private void dynamicPreview(UUID uid) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:zone",
                 "stage":{"motion":{"mode":"STATIONARY"},
                          "detector":{"shape":"POINT_SPHERE","radius":"1 + caster.hp / 4"}},
                 "vfx":{"asset":"test:zone"}}
                """);
        EngineHudSync.previewUpdate(state, uid, null, skill, 0);
    }

    private static EnginePayloads.DockSync dock(boolean ticking) {
        return new EnginePayloads.DockSync(List.of(), 0, 0, 0, List.of(),
                ticking ? EnginePayloads.STATUS_ROOT_BIT : 0);
    }

    @Test
    void simultaneousRechargeEnergyAndDockRequestOneSnapshotPerPlayer() {
        state.energy.reconfigure(new SkillSpec.EngineResourceConfig(10, 1, ""));
        assertTrue(state.energy.trySpend(id, 7, 0));
        assertTrue(state.skillCharges.tryConsumeCharge(id, "test:a", 1, 4, 0));
        assertTrue(state.skillCharges.tryConsumeCharge(id, "test:b", 1, 6, 0));
        state.sentDocks.put(id, dock(true));
        assertEquals(List.of(id), recipients(4));
        assertEquals(7, state.energy.current(id, 4));
        assertEquals(1, state.skillCharges.availableCharges(id, "test:a", 1, 4, 4));
        assertEquals(0, state.skillCharges.availableCharges(id, "test:b", 1, 6, 4));
        assertEquals(List.of(id), recipients(5), "Ongoing recharge on a throttled energy tick");
        assertEquals(List.of(id), recipients(6), "Final recharge overlaps energy progression");
        assertEquals(List.of(id), recipients(7), "Odd-tick final energy snapshot");
        assertEquals(10, state.energy.current(id, 7));
        assertEquals(List.of(id), recipients(8), "Dock only");
        assertEquals(List.of(), recipients(9), "No request leaked into the next tick");
    }

    @Test
    void fullUpdateSupersedesOnlyItsOwnDynamicPreview() {
        UUID previewOnly = UUID.randomUUID();
        UUID idle = UUID.randomUUID();
        dynamicPreview(id);
        dynamicPreview(previewOnly);
        state.sentDocks.put(id, dock(false));
        state.sentDocks.put(previewOnly, dock(false));
        state.sentDocks.put(idle, dock(false));
        assertTrue(state.skillCharges.tryConsumeCharge(id, "test:a", 1, 4, 0));
        assertEquals(List.of(id, previewOnly), recipients(4));
        assertEquals(List.of(), recipients(5));
        var next = recipients(8);
        assertEquals(2, next.size());
        assertTrue(next.containsAll(List.of(id, previewOnly)));
        state.resetAll();
        assertTrue(recipients(12).isEmpty());
    }

    @Test
    void oddTickCapAndLastChargeSettleEvenWithoutPublishedDock() {
        UUID progressing = UUID.randomUUID();
        state.energy.reconfigure(new SkillSpec.EngineResourceConfig(10, 1, ""));
        assertTrue(state.energy.trySpend(id, 1, 4));
        assertTrue(state.energy.trySpend(progressing, 2, 4));
        assertTrue(state.skillCharges.tryConsumeCharge(id, "test:a", 1, 1, 4));
        assertEquals(List.of(id), recipients(5));
        assertEquals(10, state.energy.current(id, 5));
        assertEquals(List.of(progressing), recipients(6));
        assertTrue(recipients(7).isEmpty());
    }

    @Test
    void idleQuotesIgnoreOffDockSkillsAndLaterComboPricesUntilVisible() {
        var fixed = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:combo","energy_cost":"caster.hp",
                 "stages":[{"id":"a","motion":{"mode":"STRAIGHT"}},{"id":"b","motion":{"mode":"STRAIGHT"}}],
                 "combo_chain":{"steps":[{"stage":"a","energy_cost":7},{"stage":"b","energy_cost":"caster.hp"}]},
                 "vfx":{"asset":"test:sample"}}
                """);
        var variable = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:other","energy_cost":2,
                 "stages":[{"id":"a","motion":{"mode":"STRAIGHT"}},{"id":"b","motion":{"mode":"STRAIGHT"}}],
                 "combo_chain":{"steps":[{"stage":"a","energy_cost":"caster.hp"},{"stage":"b","energy_cost":2}]},
                 "vfx":{"asset":"test:sample"}}
                """);
        var catalog = Map.of(fixed.id(), fixed, variable.id(), variable);
        assertTrue(EngineHudSync.catalogOption(fixed).dynamicEnergyCost(), "Catalog considers later steps too");
        assertFalse(EngineHudSync.idleQuotesNeedPoll(visible(fixed), catalog, false));
        assertTrue(EngineHudSync.idleQuotesNeedPoll(visible(variable), catalog, false));
        assertFalse(EngineHudSync.idleQuotesNeedPoll(visible(variable), Map.of(), false), "Removed on reload");
    }

    @Test
    void idleCooldownExpressionAloneNeedsPolling() {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:cooldown","energy_cost":2,"cooldown_ticks":"caster.hp",
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"test:sample"}}
                """);
        assertTrue(EngineHudSync.idleQuotesNeedPoll(visible(skill), Map.of(skill.id(), skill), false));
    }

    private EnginePayloads.DockSync visible(SkillSpec skill) {
        var slot = EngineHudSync.activeSlot(state, id, null, skill, null, null, 0);
        return new EnginePayloads.DockSync(List.of(slot), 0, 0, 2, List.of(), 0);
    }
}
