package dev.runrender.runtime.server;

import dev.runrender.contract.SkillVdfContracts;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.StatusTracker;
import dev.runrender.runtime.TerrainColumnSearch;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.client.ObjMesh;
import dev.runrender.runtime.client.ObjMeshCache;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ServerServicesTest {
    private static SkillSpec pullSpec(String id, int cooldown, double energyCost) {
        return SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "cooldown_ticks": %d,
                  "energy_cost": %.1f,
                  "stage": {
                    "max_active_per_server": 32,
                    "motion": { "mode": "STATIONARY", "cast_range": 12.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 4.0 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 4 },
                    "effects": { "pull_strength": 0.4 }
                  },
                  "vfx": { "asset": "runrender:void_singularity" }
                }
                """.formatted(cooldown, energyCost), id);
    }

    @Test
    void castCoordinatorPreflightOrdersStunCooldownEnergyAndCapacity() {
        EngineServerState st = new EngineServerState();
        EngineServerState other = new EngineServerState();
        UUID caster = UUID.randomUUID();
        SkillSpec spec = pullSpec("test:pull", 20, 25.0);

        assertNull(CastCoordinator.preflightRejection(st, caster, spec, 100L));

        // 1. Capacity cap (32 active stages)
        for (int i = 0; i < 32; i++) {
            st.activeStages.add(new StageInstance(i + 1L, null, null, spec, 0.0, 100L, i + 1L));
        }
        assertEquals("skill.runrender.feedback.limit",
                CastCoordinator.preflightRejection(st, caster, spec, 100L));
        assertNull(CastCoordinator.preflightRejection(other, caster, spec, 100L));
        st.activeStages.clear();

        // 2. Energy exhausted beats free cast
        assertTrue(st.energy.trySpend(caster, st.energy.maxEnergy(), 100L));
        assertEquals("skill.runrender.feedback.no_energy",
                CastCoordinator.preflightRejection(st, caster, spec, 100L));
        st.energy.refill(caster);

        // 3. Cooldown beats energy check
        assertTrue(st.skillCharges.tryConsumeCharge(caster, spec.id(), spec.maxCharges(), spec.cooldownTicks(), 100L));
        assertEquals("skill.runrender.feedback.cooldown",
                CastCoordinator.preflightRejection(st, caster, spec, 105L));
        assertNull(CastCoordinator.preflightRejection(st, caster, spec, 120L));

        // 4. Stun and silence take highest priority
        var stun = new StatusSpec.Entry("test:stun", StatusSpec.EffectKind.STUN,
                10, 20, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        st.status.apply(caster, caster, stun, 105L);
        assertEquals("skill.runrender.feedback.stunned",
                CastCoordinator.preflightRejection(st, caster, spec, 106L));
    }

    @Test
    void engineHudSyncSelectSkillHandlesNullAndAssetResolutionCachesGracefully() {
        EngineServerState st = new EngineServerState();
        var log = LoggerFactory.getLogger(ServerServicesTest.class);
        assertFalse(EngineHudSync.selectSkill(st, null, "runrender:void_beam"));
        assertFalse(EngineHudSync.cycleSkill(st, null, 1));
        assertNull(EngineHudSync.resolveAssetId(st, log, "not valid asset"));
        assertTrue(st.invalidAssets.contains("runrender:not valid asset"));
        assertNotNull(EngineHudSync.resolveAssetId(st, log, "runrender:void_beam"));
        assertNotNull(EngineHudSync.getSelectedSkillId(st, UUID.randomUUID()));
    }

    @Test
    void bareVdfReferencesResolveToPackLintAssetWithoutChangingRegistryIds() {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:bolt",
                 "stage":{"motion":{"mode":"STRAIGHT","speed_per_tick":1.2,"max_range":14.0},
                          "effects":{"damage":2.0}},
                 "vfx":{"asset":"bolt"}}
                """);
        var vdf = VdfJsonReader.load("""
                {"vdf_version":2,"id":"runrender:bolt","phases":{"p":{"duration":1,"elements":[
                 {"id":"marker","duration":1,"billboard":{"width":1,"height":1}}]}}}
                """);
        assertTrue(SkillVdfContracts.check(List.of(skill), Map.of("runrender:bolt", vdf)).isEmpty());

        var st = new EngineServerState();
        var vanilla = EngineHudSync.resolveRegistryId(st, null, "bolt");
        var runtime = EngineHudSync.resolveAssetId(st, null, skill.vfx().asset());
        assertEquals(Identifier.parse("runrender:bolt"), runtime);
        assertSame(runtime, EngineHudSync.resolveAssetId(st, null, " runrender:bolt "));
        assertEquals(vanilla, EngineHudSync.resolveAssetId(st, null, "minecraft:bolt"));
        assertEquals(Identifier.parse("minecraft:bolt"), vanilla);
        assertEquals(Identifier.parse("test:bolt"), EngineHudSync.resolveAssetId(st, null, "test:bolt"));
        assertNull(EngineHudSync.resolveAssetId(st, null, "  "));
    }

    @Test
    void sharedTerrainColumnSearchHandlesCaveFloorVsCeilingAndBounds() {
        TerrainColumnSearch.ColumnProbe probe = new TerrainColumnSearch.ColumnProbe() {
            @Override public int minY() { return 0; }
            @Override public int maxY() { return 32; }
            @Override public boolean isLoaded(int blockX, int blockZ) { return blockX >= 0; }
            @Override public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
                if (by >= 14 && by <= 18) return 1.0; // cave ceiling
                if (by <= 9) return 1.0;               // bedrock floor top = 10.0
                if (by == 10 && bx == 2) return 0.5;   // slab step at 10.5
                return Double.NaN;
            }
        };

        int[] hitY = new int[1];
        assertEquals(10.0, TerrainColumnSearch.probeSurfaceY(probe, 0.5, 11.8, 0.5, 3.0, 12.0, hitY), 1.0e-6);
        assertEquals(9, hitY[0]);
        assertEquals(10.5, TerrainColumnSearch.probeSurfaceY(probe, 2.5, 10.1, 0.5, 2.0, 8.0, hitY), 1.0e-6);
        assertEquals(10, hitY[0]);
        assertTrue(Double.isNaN(TerrainColumnSearch.probeSurfaceY(probe, -1.5, 10.0, 0.5, 2.0, 8.0, null)));
        assertTrue(Double.isNaN(TerrainColumnSearch.probeSurfaceY(null, 0.0, 10.0, 0.0, 2.0, 8.0, null)));
    }

    @Test
    void objMeshCacheResolvesProceduralAndHandlesMissingResourcesWithoutResourceManager() {
        ObjMeshCache.clear();
        Identifier procId = Identifier.fromNamespaceAndPath("runrender", "procedural/cube");
        ObjMesh mesh = ObjMeshCache.resolve(null, procId, false);
        assertNotNull(mesh);
        assertTrue(mesh.triangleCount() > 0);

        Identifier missing = Identifier.fromNamespaceAndPath("runrender", "does_not_exist");
        assertSame(ObjMesh.EMPTY, ObjMeshCache.resolve(null, missing, false));
        ObjMeshCache.clear();
    }

    @Test
    void detonationScratchPoolIsolatesNestedReentrancyAndResetsCleanly() {
        EngineServerState st = new EngineServerState();
        String outerTrigger = "detonate:test:mark_outer";
        String innerTrigger = "detonate:test:mark_inner";
        var outerRes = new StatusTracker.DetonateResult(
                "test:mark_outer", 1, 5.0, 0.0, 0.0, "", -1L, java.util.List.of());

        EngineServerState.DetonationScratchFrame outer = st.acquireDetonationScratch();
        try {
            outer.triggerIds.add(outerTrigger);
            outer.results.add(outerRes);

            EngineServerState.DetonationScratchFrame inner = st.acquireDetonationScratch();
            try {
                assertNotSame(outer, inner);
                assertTrue(inner.triggerIds.isEmpty());
                assertTrue(inner.results.isEmpty());
                inner.triggerIds.add(innerTrigger);
            } finally {
                st.releaseDetonationScratch();
            }

            assertEquals(1, outer.triggerIds.size());
            assertEquals(outerTrigger, outer.triggerIds.getFirst());
            assertEquals(1, outer.results.size());
            assertSame(outerRes, outer.results.getFirst());
        } finally {
            st.releaseDetonationScratch();
        }
        assertEquals(0, st.detonationDepth);

        st.acquireDetonationScratch();
        st.resetAll();
        assertEquals(0, st.detonationDepth);
    }

    @Test
    void hudSyncDedupSkipsIdenticalIdlePacketsAndResendsOnFeedbackOrChanges() {
        EngineServerState st = new EngineServerState();
        UUID playerId = UUID.randomUUID();
        var idle1 = new EnginePayloads.HudSync(
                "runrender:electric_orb", "Electric Orb", 0, 40, 0, 0, 0,
                false, 100.0, 100.0, "", 1, 6, 1, 1, 0);
        var idleCopy = new EnginePayloads.HudSync(
                "runrender:electric_orb", "Electric Orb", 0, 40, 0, 0, 0,
                false, 100.0, 100.0, "", 1, 6, 1, 1, 0);
        var withFeedback = new EnginePayloads.HudSync(
                "runrender:electric_orb", "Electric Orb", 0, 40, 0, 0, 0,
                false, 100.0, 100.0, "skill.runrender.feedback.no_energy", 1, 6, 1, 1, 0);
        var changedEnergy = new EnginePayloads.HudSync(
                "runrender:electric_orb", "Electric Orb", 10, 40, 0, 0, 0,
                false, 80.0, 100.0, "", 1, 6, 0, 1, 0);

        assertTrue(EngineHudSync.shouldSendHud(st, playerId, idle1));
        assertFalse(EngineHudSync.shouldSendHud(st, playerId, idleCopy));

        assertTrue(EngineHudSync.shouldSendHud(st, playerId, withFeedback));
        assertTrue(EngineHudSync.shouldSendHud(st, playerId, withFeedback));

        // Transition back to empty feedback sends once so the client clears stale feedback, then dedups.
        assertTrue(EngineHudSync.shouldSendHud(st, playerId, idleCopy));
        assertFalse(EngineHudSync.shouldSendHud(st, playerId, idleCopy));

        assertTrue(EngineHudSync.shouldSendHud(st, playerId, changedEnergy));

        // Clearing per-player cache on reload/respawn forces next packet to send.
        st.sentHuds.remove(playerId);
        assertTrue(EngineHudSync.shouldSendHud(st, playerId, changedEnergy));
    }
}
