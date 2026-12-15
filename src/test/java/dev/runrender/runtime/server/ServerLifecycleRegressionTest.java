package dev.runrender.runtime.server;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.playback.SkillSession;
import dev.runrender.runtime.network.VfxPayloads;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class ServerLifecycleRegressionTest {
    @Test
    void sessionStoreClearsDetachedFallbackExplicitlyOnNullServerRemove() {
        var store = new ServerSessionStore<>(EngineServerState::new);
        EngineServerState first = store.get(null);
        assertNotNull(first);
        assertSame(first, store.peek(null));

        store.remove(null);
        assertNull(store.peek(null));
        EngineServerState second = store.get(null);
        assertNotSame(first, second);
        store.clear();
    }

    @Test
    void engineServerStateCachesValidAssetIdsAndRejectsMalformedOnesWithoutThrowing() {
        var state = new EngineServerState();

        Identifier valid1 = state.resolveAssetId("runrender:skill/aegis_parry");
        Identifier valid2 = state.resolveAssetId(" runrender:skill/aegis_parry ");
        assertNotNull(valid1);
        assertSame(valid1, valid2);

        assertNull(state.resolveAssetId("BAD ASSET ID!"));
        assertTrue(state.invalidAssets.contains("BAD ASSET ID!"));
        assertNull(state.resolveAssetId("BAD ASSET ID!"));
        assertNull(state.resolveAssetId("   "));

        state.resetAll();
        assertTrue(state.parsedAssets.isEmpty());
        assertTrue(state.invalidAssets.isEmpty());
    }

    @Test
    void runIsolatedSwallowsPhaseExceptionsSoLaterPhasesContinue() {
        var ranLater = new AtomicBoolean(false);
        assertDoesNotThrow(() -> EngineServerRuntime.runIsolated("faulty", () -> {
            throw new IllegalStateException("simulated tick failure");
        }));
        EngineServerRuntime.runIsolated("healthy", () -> ranLater.set(true));
        assertTrue(ranLater.get());
    }

    @Test
    void removeSameElementDoesNotDropNeighborsOrOverflowAfterPriorRemoval() {
        Object a = new Object();
        Object b = new Object();
        Object c = new Object();

        // Already removed from tail -> index equals list.size(), must not throw IndexOutOfBoundsException
        List<Object> tailRemoved = new ArrayList<>(List.of(a));
        assertFalse(EngineServerRuntime.removeSameElement(tailRemoved, 1, b));
        assertEquals(List.of(a), tailRemoved);

        // Already removed from middle -> neighbor c shifted to index 1 must NOT be deleted
        List<Object> midRemoved = new ArrayList<>(List.of(a, c));
        assertFalse(EngineServerRuntime.removeSameElement(midRemoved, 1, b));
        assertEquals(List.of(a, c), midRemoved);

        // Not yet removed -> removes exact failing instance even if shifted
        List<Object> stillPresent = new ArrayList<>(List.of(a, c, b));
        assertTrue(EngineServerRuntime.removeSameElement(stillPresent, 1, b));
        assertEquals(List.of(a, c), stillPresent);
    }

    @Test
    void stepActiveStagesIsolatesExceptionWithoutIndexOutOfBounds() {
        var st = new EngineServerState();
        st.activeStages.add(new StageInstance(1L, null, null, null, 0.0, 0L, 1L));
        st.activeStages.add(new StageInstance(2L, null, null, null, 0.0, 0L, 2L));

        st.stageInteractions.recordInteraction(1, 2, 0, 9);
        assertDoesNotThrow(() -> EngineServerRuntime.stepActiveStages(null, st, 10L));
        assertTrue(st.activeStages.isEmpty());
        assertTrue(st.stageInteractions.isEmpty());
    }

    @Test
    void nestedPairCleanupWaitsForOuterSweepButStandaloneRetirementDoesNot() {
        var st = new EngineServerState();
        var pairs = st.stageInteractions;
        pairs.recordInteraction(1, 2, 0, 10);
        pairs.recordInteraction(3, 4, 0, 10);
        st.beginStagePairBatch();
        try {
            st.retireStagePairs(1);
            st.beginStagePairBatch();
            try {
                st.retireStagePairs(2);
            } finally {
                st.endStagePairBatch();
            }
            assertFalse(pairs.canInteract(1, 2, 11));
        } finally {
            st.endStagePairBatch();
        }
        assertTrue(pairs.canInteract(1, 2, 11));
        assertFalse(pairs.canInteract(3, 4, 11));
        st.retireStagePairs(4);
        assertTrue(pairs.isEmpty());
    }

    @Test
    void stageTransitionBudgetCapsLoopsAtEightTransitionsPerTick() {
        SkillSpec loopSpec = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "cooldown_ticks": 0,
                  "stages": [
                    {
                      "id": "a",
                      "motion": { "mode": "STATIONARY", "cast_range": 4.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 5 },
                      "transitions": { "on_recast": "b" }
                    },
                    {
                      "id": "b",
                      "motion": { "mode": "STATIONARY", "cast_range": 4.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 5 },
                      "transitions": { "on_recast": "a" }
                    }
                  ],
                  "vfx": { "asset": "runrender:void_singularity" }
                }
                """, "test:recast_loop");
        var log = LoggerFactory.getLogger(ServerLifecycleRegressionTest.class);
        StageInstance inst = new StageInstance(10L, null, null, loopSpec, 0.0, 100L, 10L);

        for (int i = 0; i < StageInstance.MAX_STAGE_TRANSITIONS_PER_TICK; i++) {
            assertTrue(inst.tryConsumeTransitionBudget(100L, log),
                    "Transition " + (i + 1) + " within budget must succeed");
        }
        assertFalse(inst.tryConsumeTransitionBudget(100L, log),
                "Transition exceeding maxStageTransitionsPerTick=8 on same tick must be blocked");
        assertTrue(inst.tryConsumeTransitionBudget(101L, log),
                "Next tick must reset per-tick transition counter");
    }

    @Test
    void stageVfxForwardFlattensDownwardVelocityForGroundStages() {
        String json = """
                {
                  "schema_version": 2,
                  "id": "runrender:inline_drop_test",
                  "cooldown_ticks": 40,
                  "stages": [
                    {
                      "id": "flight",
                      "motion": { "mode": "GRAVITY", "speed_per_tick": 0.85, "gravity_per_tick": 0.045, "max_range": 16.0, "hit_radius": 0.45 },
                      "detector": { "shape": "NONE" },
                      "transitions": { "on_expire": { "to": "pull" } }
                    },
                    {
                      "id": "pull",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 20 }
                    }
                  ],
                  "vfx": { "asset": "runrender:nebula_vortex/galaxy" }
                }
                """;
        SkillSpec spec = SkillJsonReader.parseSkill(json, "runrender:inline_drop_test");
        var flightStage = spec.stages().get(0);
        var pullStage = spec.stages().get(1);

        var flightFwd = StageRunner.stageVfxForward(flightStage, 0.0, -0.8, 0.6);
        assertEquals(-0.8, flightFwd.y, 1e-9, "Ballistic flight stage preserves 3D dive pitch");

        var pullFwd = StageRunner.stageVfxForward(pullStage, 0.0, -0.8, 0.6);
        assertEquals(0.0, pullFwd.y, 1e-9, "Stationary ground/hover stage must flatten VFX forward onto horizontal XZ plane");
        assertEquals(1.0, pullFwd.z, 1e-9);

        var verticalFallbackFwd = StageRunner.stageVfxForward(pullStage, 0.0, -1.0, 0.0);
        assertEquals(0.0, verticalFallbackFwd.y, 1e-9, "Pure vertical dive must still yield horizontal fallback forward");
        assertEquals(1.0, verticalFallbackFwd.length(), 1e-9);
    }

    @Test
    void historyOnlyCoalescesAdjacentWritesWithinTheSameTick() {
        var history = new ArrayList<VfxPayloads.Control>();
        var prior = VfxPayloads.Control.setParam(1L, 9L, "power", 1.0);
        var redundant = VfxPayloads.Control.setParam(1L, 10L, "power", 2.0);
        var beforeSignal = VfxPayloads.Control.setParam(1L, 10L, "power", 3.0);
        var signal = VfxPayloads.Control.signal(1L, 10L, "hit", null);
        var afterSignal = VfxPayloads.Control.setParam(1L, 10L, "power", 4.0);
        var redirect = new VfxPayloads.Control(1L, VfxPayloads.ControlAction.REDIRECT,
                10L, "", 0.0, Vec3.ZERO, new Vec3(0, 0, 1));
        var afterRedirect = VfxPayloads.Control.setParam(1L, 10L, "power", 5.0);
        for (var control : List.of(prior, redundant, beforeSignal, signal, afterSignal, redirect, afterRedirect)) {
            VfxServerRuntime.appendHistoryCapped(history, control);
        }
        assertEquals(List.of(prior, beforeSignal, signal, afterSignal, redirect, afterRedirect), history);
    }

    @Test
    void lateWatcherReplaysEarlierParticleEmissionDespiteSameFinalParam() {
        var liveInputs = List.of(
                VfxPayloads.Control.setParam(1L, 2L, "rate", 120.0),
                VfxPayloads.Control.setParam(1L, 8L, "rate", 0.0));
        var watcherHistory = new ArrayList<VfxPayloads.Control>();
        liveInputs.forEach(control -> VfxServerRuntime.appendHistoryCapped(watcherHistory, control));

        assertEquals(36, particleCountAfterHalfSecond(liveInputs));
        assertEquals(36, particleCountAfterHalfSecond(watcherHistory));
    }

    @Test
    void lateWatcherKeepsTimedParameterAcrossHistoryLimit() {
        var live = new ArrayList<VfxPayloads.Control>();
        var history = new ArrayList<VfxPayloads.Control>();
        for (int i = 0; i <= VfxPayloads.MAX_HISTORY; i++) {
            var write = i == 0 ? VfxPayloads.Control.setParam(1, 2, "rate", 120)
                    : VfxPayloads.Control.setParam(1, 2 + i, "other", i);
            live.add(write);
            VfxServerRuntime.appendHistoryCapped(history, write);
            if (live.size() < VfxPayloads.MAX_HISTORY - 1) continue;
            if (live.size() <= VfxPayloads.MAX_HISTORY) {
                assertEquals(live, history);
            } else {
                assertEquals(VfxPayloads.MAX_HISTORY, history.size());
                assertEquals(live.getFirst(), history.getFirst());
                assertEquals(live.subList(2, live.size()), history.subList(1, history.size()));
            }
            assertEquals(particleCountAfterHalfSecond(live, 120), particleCountAfterHalfSecond(history, 120));
        }
    }

    @Test
    void overflowingMixedHistoryPreservesMotionAndTheNewestValueAtItsOwnTick() {
        var history = new ArrayList<VfxPayloads.Control>();
        var motion = VfxPayloads.Control.motion(1, 1, Vec3.ZERO, new Vec3(0, 0, 1), new VfxPayloads.Motion(1, -1, null));
        var power = VfxPayloads.Control.setParam(1, 2, "power", 4);
        VfxServerRuntime.appendHistoryCapped(history, motion);
        VfxServerRuntime.appendHistoryCapped(history, power);
        for (int i = 0; i < VfxPayloads.MAX_HISTORY; i++) {
            VfxServerRuntime.appendHistoryCapped(history, VfxPayloads.Control.signal(1, 3 + i, "pulse", null));
        }
        assertEquals(motion, history.getFirst());
        assertEquals(power, history.get(1));
        var replacement = VfxPayloads.Control.setParam(1, 101, "power", 7);
        VfxServerRuntime.appendHistoryCapped(history, replacement);
        assertEquals(VfxPayloads.MAX_HISTORY, history.size());
        assertFalse(history.contains(power));
        assertEquals(replacement, history.getLast());
        assertEquals(motion, history.getFirst());
    }

    private static int particleCountAfterHalfSecond(List<VfxPayloads.Control> controls) {
        return particleCountAfterHalfSecond(controls, 0);
    }

    private static int particleCountAfterHalfSecond(List<VfxPayloads.Control> controls, double expectedRate) {
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:history","params":{"rate":{"default":0,"max":120},"other":{"default":0,"max":100}},
                 "phases":{"p":{"duration":2,"elements":[{"id":"e","duration":2,
                 "emit":{"rate":{"param":"rate"},"particle":{"capacity":128,"lifetime":1}}}]}}}
                """);
        var session = SkillSession.create(definition);
        session.start();
        for (var c : controls) session.scheduleParam(c.gameTime() * 0.05, c.textArg(), c.numericArg());

        double substep = 0.05 / 6;
        for (int tick = 0; tick < 10; tick++) {
            for (int step = 0; step < 6; step++) session.tickBuffered(step == 5 ? 0.05 - 5 * substep : substep);
        }
        assertEquals(expectedRate, session.param("rate"));
        return session.currentSnapshot().particles().count();
    }

    @Test
    void overflowKeepsTheCurrentMotionButLetsASubsequentSourceSupersedeIt() {
        var history = new ArrayList<VfxPayloads.Control>();
        var orbit = new VfxPayloads.OrbitMotion(3, 3, 360, 0, 0, 2);
        var motion = VfxPayloads.Control.motion(1, 101, Vec3.ZERO, null, new VfxPayloads.Motion(101, 42, orbit));
        VfxServerRuntime.appendHistoryCapped(history, motion);
        for (int i = 0; i < VfxPayloads.MAX_HISTORY + 10; i++) {
            VfxServerRuntime.appendHistoryCapped(history, VfxPayloads.Control.setParam(1, 102 + i, "power", i));
        }
        assertEquals(VfxPayloads.MAX_HISTORY, history.size());
        assertEquals(motion, history.getFirst());
        var detach = VfxPayloads.Control.motion(1, 200, Vec3.ZERO, new Vec3(0, 0, 1), new VfxPayloads.Motion(200, -1, null));
        VfxServerRuntime.appendHistoryCapped(history, detach);
        assertEquals(VfxPayloads.MAX_HISTORY, history.size());
        assertFalse(history.contains(motion));
        assertEquals(detach, history.getLast());
    }

    @Test
    void historyDropsOldestControlWhenOverCapacity() {
        var history = new ArrayList<VfxPayloads.Control>();
        for (int i = 0; i < VfxPayloads.MAX_HISTORY; i++) {
            VfxServerRuntime.appendHistoryCapped(history, VfxPayloads.Control.setParam(1L, i, "power", i));
        }
        var signal = VfxPayloads.Control.signal(1L, 200L, "hit", null);
        VfxServerRuntime.appendHistoryCapped(history, signal);

        assertEquals(VfxPayloads.MAX_HISTORY, history.size());
        assertEquals(1L, history.getFirst().gameTime());
        assertEquals(signal, history.getLast());
    }
}
