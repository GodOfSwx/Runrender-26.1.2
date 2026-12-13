package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.DamageImmunity;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.ChargeSessionManager;
import dev.runrender.engine.rules.EnergyPool;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.SkillChargeTracker;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SkillEngineRulesTest {
    @Test
    void ricochetKeepsTangentialSpeedAndSpendsRemainingDistanceInTheSameTick() {
        var spec = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:bank",
                 "stage":{"motion":{"mode":"STRAIGHT","speed_per_tick":5,"max_range":5,"max_bounces":1}},
                 "vfx":{"asset":"test:bank"}}
                """);
        assertEquals(1, spec.toAimPreviewSpec().maxBounces());
        var straight = (SkillMotionSpec.Straight) spec.entryStage().motion();
        var flight = ProjectileKinematics.launch(0, 0, 0, 3, 0, 4, straight);
        var world = new Corridor(1.5);
        var end = flight.step(world, new ProjectileKinematics.ProbeHit());
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, end.kind());
        assertEquals(0, end.x(), 1e-10);
        assertEquals(4, end.z(), 1e-10);
        assertEquals(-0.6, flight.dirX(), 1e-10);
        assertEquals(0.8, flight.dirZ(), 1e-10);
        assertEquals(5, flight.travelled(), 1e-10);
        assertEquals(1, world.bounces);
    }

    @Test
    void reflectedPiercingShotCanReenterBeforeTheSecondWallEndsTheTick() {
        for (boolean rehit : new boolean[]{false, true}) {
            var spec = new SkillMotionSpec.Straight(10, 20, 0, 0, true, rehit, 1, null);
            var flight = ProjectileKinematics.launch(0, 0, 0, 1, 0, 0, spec);
            var world = new Corridor(2);
            var hit = new ProjectileKinematics.ProbeHit();
            var end = flight.step(world, hit);
            assertEquals(ProjectileKinematics.Terminal.BLOCK, end.kind());
            assertEquals(-2, end.x(), 1e-10);
            assertEquals(6, flight.travelled(), 1e-10);
            assertEquals(1, flight.steps());
            assertEquals(1, world.firstHits);
            assertEquals(rehit ? 1 : 0, world.reentries);
            assertSame(end, flight.step(world, hit));
            assertEquals(1, world.bounces);
        }
    }

    @Test
    void twoReflectionsCanFinishInOneTickWithoutExceedingRange() {
        var spec = new SkillMotionSpec.Straight(12, 8, 0, 0, false, false, 2, null);
        var world = new Corridor(2);
        var flight = ProjectileKinematics.launch(0, 0, 0, 1, 0, 0, spec);
        var hit = new ProjectileKinematics.ProbeHit();
        hit.hit = hit.isBlock = hit.insideBlock = true;
        hit.nx = -1;
        assertFalse(flight.tryBounce(hit));
        var end = flight.step(world, hit);
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, end.kind());
        assertEquals(2, world.bounces);
        assertEquals(0, end.x(), 1e-10);
        assertEquals(8, flight.travelled(), 1e-10);
    }

    private static final class Corridor implements ProjectileKinematics.HitProbe {
        final double wall;
        int bounces, firstHits, reentries;
        Corridor(double wall) { this.wall = wall; }
        @Override public boolean isLoaded(double x, double y, double z) { return true; }
        @Override public void onBounce(ProjectileKinematics flight) { bounces++; }
        @Override public void onPierce(int id, double x, double y, double z) { firstHits++; }
        @Override public void onReentry(int id, double x, double y, double z) { reentries++; }
        @Override public void sweepSegment(double x, double y, double z, double endX, double endY, double endZ,
                                           double radius, ProjectileKinematics.ProbeHit out) {
            double face = endX > x ? wall : -wall;
            if (Math.min(x, endX) <= face && Math.max(x, endX) >= face) {
                out.hit = out.isBlock = true;
                out.t = (face - x) / (endX - x);
                out.x = face;
                out.z = z + (endZ - z) * out.t;
                out.nx = -Math.signum(face);
                out.ny = 0;
            }
            double stop = out.hit ? face : endX;
            if (Math.min(x, stop) < 1 && Math.max(x, stop) > 1) {
                out.pierceEntity(7, 1, 0, 0, false, false);
            }
        }
    }

    @Test
    void piercingContactsSpanMuzzleAndFlightAndStopAtTheBlock() {
        var spec = new SkillMotionSpec.Straight(2, 8, 0.25, 1, true, false, 0, null);
        var flight = ProjectileKinematics.launch(1, 0, 0, 1, 0, 0, spec);
        var scratch = new ProjectileKinematics.ProbeHit();
        var hits = new java.util.ArrayList<Integer>();
        var world = new ProjectileKinematics.HitProbe() {
            @Override public boolean isLoaded(double x, double y, double z) { return true; }
            @Override public void onPierce(int id, double x, double y, double z) { hits.add(id); }
            @Override public void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                                               double radius, ProjectileKinematics.ProbeHit out) {
                if (x0 <= 1) assertTrue(out.pierceEntity(7, 1, 0, 0));
                if (x1 >= 3) assertTrue(out.pierceEntity(8, 3, 0, 0));
                if (x0 >= 3) {
                    out.hit = out.isBlock = true;
                    out.x = 4;
                    out.t = 0.5;
                }
            }
        };
        flight.sweep(world, scratch, 0, 0, 0, 1, 0, 0, 0.25);
        assertNull(flight.step(world, scratch));
        var end = flight.step(world, scratch);
        assertEquals(ProjectileKinematics.Terminal.BLOCK, end.kind());
        assertEquals(4, end.x());
        assertEquals(List.of(7, 8), hits);
        assertFalse(scratch.pierceEntity(9, 0, 0, 0));
    }

    @Test
    void piercingSingleContactProbeContinuesToRangeAndOnlyHitsOnce() {
        var spec = new SkillMotionSpec.Straight(1, 2, 0.25, 0, true, false, 0, null);
        var flight = ProjectileKinematics.launch(0, 0, 0, 1, 0, 0, spec);
        var hit = new ProjectileKinematics.ProbeHit();
        var world = new ProjectileKinematics.HitProbe() {
            int contacts;
            @Override public boolean isLoaded(double x, double y, double z) { return true; }
            @Override public void onPierce(int id, double x, double y, double z) { contacts++; }
            @Override public void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                                               double radius, ProjectileKinematics.ProbeHit out) {
                out.hit = true;
                out.entityId = 7;
                out.t = 0;
                out.x = x0;
            }
        };
        assertNull(flight.step(world, hit));
        assertEquals(1, flight.x());
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, flight.step(world, hit).kind());
        assertEquals(2, flight.x());
        assertEquals(1, world.contacts);
    }

    @Test
    void returnFlightMustLeaveTheTargetBeforeAnotherHit() {
        for (boolean rehit : new boolean[]{false, true}) {
            String option = rehit ? ", \"rehit_on_reentry\": true" : "";
            var parsed = SkillJsonReader.parseSkill("""
                    {"schema_version":2,"id":"test:return",
                     "stage":{"motion":{"mode":"STRAIGHT","speed_per_tick":1,"pierce_entities":true%s}},
                     "vfx":{"asset":"test:return"}}
                    """.formatted(option));
            var spec = (SkillMotionSpec.Straight) parsed.entryStage().motion();
            assertEquals(rehit, spec.rehitOnReentry());
            var flight = ProjectileKinematics.launch(-1, 0, 0, 1, 0, 0, spec);
            var hit = new ProjectileKinematics.ProbeHit();
            var world = new ProjectileKinematics.HitProbe() {
                int entries, returns;
                @Override public boolean isLoaded(double x, double y, double z) { return true; }
                @Override public void onPierce(int id, double x, double y, double z) { entries++; }
                @Override public void onReentry(int id, double x, double y, double z) { returns++; }
                @Override public void sweepSegment(double a, double y0, double z0, double b, double y1, double z1,
                                                   double radius, ProjectileKinematics.ProbeHit out) {
                    // The target occupies the closed interval [0, 2] along this path.
                    if (Math.max(a, b) < 0 || Math.min(a, b) > 2) return;
                    assertTrue(out.pierceEntity(7, Math.clamp(a, 0, 2), 0, 0,
                            a >= 0 && a <= 2, b >= 0 && b <= 2));
                }
                void move(double a, double b) { flight.sweep(this, hit, a, 0, 0, b, 0, 0, 0); }
            };
            world.move(-1, 1);
            world.move(1, 2);
            world.move(2, 0.5); // Turns at the far face.
            world.move(0.5, 1);
            world.move(1, 1);   // Stationary inside the target.
            world.move(1, 3);
            assertEquals(1, world.entries);
            assertEquals(0, world.returns);
            world.move(3, -1);  // Full crossing on the very next sweep.
            assertEquals(rehit ? 1 : 0, world.returns);
            world.move(-1, -2);
            world.move(-2, 3);
            assertEquals(rehit ? 2 : 0, world.returns);
            assertEquals(1, world.entries);
        }
    }

    @Test
    void allFourSkillArchetypesAndEngineConfigParseCleanly() throws Exception {
        String engineJson = readResource("/data/runrender/skill_engine.json");
        SkillSpec.EngineResourceConfig cfg = SkillJsonReader.parseEngineConfig(engineJson);
        assertEquals("", cfg.defaultSkill());
        assertEquals(100.0, cfg.maxEnergy(), 1e-9);
        assertEquals(0.65, cfg.regenPerTick(), 1e-9);

        List<String> fixtures = List.of(
                """
                {
                  "schema_version": 2,
                  "id": "test:charged_orb",
                  "cooldown_ticks": 30,
                  "energy_cost": 25.0,
                  "charge": { "min_ticks": 6, "max_ticks": 30 },
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.0, "max_range": 24.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 4.0 },
                    "effects": { "min_damage": 4.0, "max_damage": 14.0 }
                  },
                  "vfx": { "asset": "test:skill/charged_orb" }
                }
                """,
                """
                {
                  "schema_version": 2,
                  "id": "test:plasma_beam",
                  "cooldown_ticks": 40,
                  "energy_cost": 30.0,
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 24.0 },
                    "detector": { "shape": "RAY_CAPSULE" },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 24, "interval_ticks": 4 }
                  },
                  "mobility": { "kind": "LEAP", "strength": 0.42, "lift": 0.14 },
                  "vfx": { "asset": "test:skill/plasma_beam", "charge_param": "beamLength", "min_param_scale": 1.0, "max_param_scale": 24.0 }
                }
                """,
                """
                {
                  "schema_version": 2,
                  "id": "test:sword_sweep",
                  "cooldown_ticks": 22,
                  "energy_cost": 15.0,
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 5.2, "horizontal_only": true },
                    "detector": { "shape": "CONE_SWEEP", "half_angle_deg": 72.0 }
                  },
                  "mobility": { "kind": "DASH", "strength": 0.56, "lift": 0.12 },
                  "vfx": { "asset": "test:skill/sword_sweep" }
                }
                """,
                """
                {
                  "schema_version": 2,
                  "id": "test:area_pull",
                  "cooldown_ticks": 55,
                  "energy_cost": 35.0,
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 14.0 },
                    "detector": { "shape": "CYLINDER", "radius": 5.5 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 44, "interval_ticks": 5 },
                    "effects": { "pull_strength": 0.36 }
                  },
                  "vfx": { "asset": "test:skill/area_pull" }
                }
                """
        );
        for (String json : fixtures) {
            SkillSpec spec = SkillJsonReader.parseSkill(json);
            assertNotNull(spec.id());
            assertTrue(spec.vfx().asset().startsWith("test:skill/"));
        }
    }

    @Test
    void energyPoolRegeneratesFreezesAndRefundsDeterministically() {
        var cfg = new SkillSpec.EngineResourceConfig(100.0, 2.0, "runrender:charged_orb");
        EnergyPool pool = new EnergyPool(cfg);
        UUID player = UUID.randomUUID();

        assertEquals(100.0, pool.current(player, 10L), 1e-9);
        assertFalse(pool.trySpend(player, 120.0, 10L));
        assertTrue(pool.trySpend(player, 30.0, 10L));
        assertEquals(70.0, pool.current(player, 10L), 1e-9);
        assertEquals(80.0, pool.current(player, 15L), 1e-9);

        pool.freeze(player, 15L);
        assertEquals(80.0, pool.current(player, 50L), 1e-9);
        pool.unfreeze(player, 50L);
        assertEquals(84.0, pool.current(player, 52L), 1e-9);

        pool.refund(player, 10.0, 52L);
        assertEquals(94.0, pool.current(player, 52L), 1e-9);

        // E-H6: Read-only queries at future ticks must not mutate internal lastTick or skip regeneration cost checks.
        assertEquals(100.0, pool.current(player, 999L), 1e-9);
        assertEquals(94.0, pool.current(player, 52L), 1e-9);
        assertFalse(pool.trySpend(player, 95.0, 52L));
    }

    @Test
    void throttlingSkipsOnlyIntermediateEnergyUpdates() {
        var pool = new EnergyPool(new SkillSpec.EngineResourceConfig(10.0, 0.75, ""));
        UUID exact = UUID.randomUUID();
        UUID crossing = UUID.randomUUID();
        UUID partial = UUID.randomUUID();
        UUID frozen = UUID.randomUUID();
        assertTrue(pool.trySpend(exact, 0.75, 10));
        assertTrue(pool.trySpend(crossing, 0.50, 10));
        assertTrue(pool.trySpend(partial, 2.25, 10));
        assertTrue(pool.trySpend(frozen, 0.75, 10));
        pool.freeze(frozen, 10);
        assertEquals(List.of(exact, crossing), pool.tick(11, false));
        assertEquals(8.5, pool.current(partial, 11));
        assertTrue(pool.tick(11, false).isEmpty());
        assertEquals(List.of(partial), pool.tick(12));
        assertEquals(List.of(partial), pool.tick(13, false));
        assertTrue(pool.tick(14).isEmpty());
        assertEquals(9.25, pool.current(frozen, 14));
    }

    @Test
    void chargeSessionsEnforceCorrelationEarlyTapAndCooldownCommit() {
        var stage = new SkillStageSpec(
                "main", 16, 0, "",
                new SkillMotionSpec.Straight(1.0, 20.0, 0.5, 1.35, false, false, 0, null),
                new DetectorSpec(DetectorSpec.Shape.POINT_SPHERE, 4.0, 0, 0, 0, true, null, null),
                null,
                new StageEffectSpec(4.0, 14.0, 4.0, 1.0, 0.4, 0, 0, 0, 0, 0, 0, 0,
                        false, false, false, false, false, "", "", "", "", null),
                null);
        SkillSpec spec = new SkillSpec(
                "runrender:test", "Test", 20, 25.0, 4.0, 1,
                new SkillSpec.ChargeSpec(6, 26, false),
                List.of(stage),
                SkillSpec.MobilitySpec.NONE,
                new SkillSpec.VfxBinding("runrender:skill/charged_orb", "release", "hit", "impactWaveScale", 0.65, 1.35, 1.4),
                true, DamageImmunity.NONE, TargetFilter.DEFAULT, null, RecastSpec.NONE, List.of(), null);

        var mgr = new ChargeSessionManager();
        UUID p = UUID.randomUUID();

        assertTrue(mgr.press(p, spec.id(), spec, 101L, 100L, 1).accepted());
        assertFalse(mgr.press(p, spec.id(), spec, 102L, 101L, 2).accepted());
        assertEquals(ChargeSessionManager.ReleaseOutcome.DUPLICATE,
                mgr.release(p, spec.id(), spec, 120L, 999).outcome());

        var early = mgr.release(p, spec.id(), spec, 104L, 1);
        assertFalse(early.accepted());
        assertEquals(ChargeSessionManager.ReleaseOutcome.EARLY_TAP, early.outcome());
        assertEquals(101L, early.vfxInstanceId());

        assertTrue(mgr.press(p, spec.id(), spec, 103L, 105L, 3).accepted());
        var ready = mgr.release(p, spec.id(), spec, 145L, 3);
        assertTrue(ready.accepted());
        assertEquals(26, ready.heldTicks());
        assertEquals(1.0, ready.chargeRatio(), 1e-9);

        var tracker = new SkillChargeTracker();
        assertEquals(0L, tracker.castCooldownRemainingTicks(p, spec.id(), 1, spec.cooldownTicks(), 104L));
        assertTrue(tracker.tryConsumeCharge(p, spec.id(), 1, spec.cooldownTicks(), 145L));
        assertEquals(20L, tracker.castCooldownRemainingTicks(p, spec.id(), 1, spec.cooldownTicks(), 145L));
        assertFalse(tracker.tryConsumeCharge(p, spec.id(), 1, spec.cooldownTicks(), 155L));
        assertTrue(tracker.tryConsumeCharge(p, spec.id(), 1, spec.cooldownTicks(), 165L));
    }

    @Test
    void projectileKinematicsStopsOnEntityBlockExpiryAndUnloadedBoundary() {
        var projSpec = new SkillMotionSpec.Straight(1.5, 6.0, 0.5, 1.0, false, false, 0, null);
        var hit = new ProjectileKinematics.ProbeHit();

        ProjectileKinematics missFlight = ProjectileKinematics.launch(0, 0, 0, 0, 0, 2.0, projSpec);
        ProjectileKinematics.Event term = null;
        for (int i = 0; i < 10 && term == null; i++) {
            term = missFlight.step(new ProjectileKinematics.HitProbe() {
                @Override public boolean isLoaded(double x, double y, double z) { return true; }
                @Override public void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                                                   double radius, ProjectileKinematics.ProbeHit out) {}
            }, hit);
        }
        assertNotNull(term);
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, term.kind());
        assertEquals(6.0, term.z(), 1e-9);

        ProjectileKinematics entFlight = ProjectileKinematics.launch(0, 0, 0, 0, 0, 1.0, projSpec);
        term = null;
        for (int i = 0; i < 10 && term == null; i++) {
            term = entFlight.step(new ProjectileKinematics.HitProbe() {
                @Override public boolean isLoaded(double x, double y, double z) { return true; }
                @Override public void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                                                   double radius, ProjectileKinematics.ProbeHit out) {
                    if (z0 <= 2.2 && z1 >= 2.2) {
                        out.hit = true;
                        out.isBlock = false;
                        out.entityId = 77;
                        out.t = (2.2 - z0) / (z1 - z0);
                        out.x = 0; out.y = 0; out.z = 2.2;
                    }
                }
            }, hit);
        }
        assertNotNull(term);
        assertEquals(ProjectileKinematics.Terminal.ENTITY, term.kind());
        assertEquals(77, term.targetEntityId());
    }

    @Test
    void beamSweepPullAndMobilityMathBehaveDeterministically() {
        var cadence = new SkillArchetypeMath.PulseCadence(100L, 10, 4);
        assertTrue(cadence.tryPulse(100L));
        assertFalse(cadence.tryPulse(100L));
        assertFalse(cadence.tryPulse(103L));
        assertTrue(cadence.tryPulse(104L));
        assertTrue(cadence.tryPulse(108L));
        assertFalse(cadence.tryPulse(110L));
        assertTrue(cadence.isExpired(110L));

        assertTrue(SkillArchetypeMath.sweepScoreSq(0, 0, 0, 0, 1, 5.0, 60.0, 2.0, 0, 0, 3.0, 0.4) >= 0.0);
        assertTrue(SkillArchetypeMath.sweepScoreSq(0, 0, 0, 0, 1, 5.0, 60.0, 2.0, 0, 0, -3.0, 0.4) < 0.0);
        assertTrue(SkillArchetypeMath.sweepScoreSq(0, 0, 0, 0, 1, 5.0, 45.0, 2.0, 3.0, 0, 0, 0.2) < 0.0);

        double[] vec = new double[3];
        SkillArchetypeMath.pullVelocity(0, 0, 0, 3.0, 0, 0, 5.0, 0.4, 0.1, vec);
        assertTrue(vec[0] < 0.0, "Target at +X should be pulled toward 0 (-X)");
        assertTrue(vec[1] > 0.0);

        SkillArchetypeMath.mobilityImpulse(new SkillSpec.MobilitySpec(SkillSpec.MobilityKind.DASH, 0.8, 0.15), 0, 0, 1, vec);
        assertEquals(0.0, vec[0], 1e-9);
        assertEquals(0.15, vec[1], 1e-9);
        assertEquals(0.8, vec[2], 1e-9);

        SkillArchetypeMath.blendCasterVelocity(0.4, -0.5, -0.2, 0.0, 0.15, 0.8, vec);
        assertEquals(0.4, vec[0], 1e-9);
        assertEquals(0.15, vec[1], 1e-9);
        assertEquals(0.6, vec[2], 1e-9);

        SkillArchetypeMath.blendCasterVelocity(0.4, 0.3, -0.2, 0.0, 0.15, 0.8, vec);
        assertEquals(0.4, vec[0], 1e-9);
        assertEquals(0.45, vec[1], 1e-9);
        assertEquals(0.6, vec[2], 1e-9);

        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:removed_backstep",
                  "cooldown_ticks": 20,
                  "energy_cost": 10.0,
                  "stage": { "motion": { "mode": "CASTER_ATTACHED", "range": 12.0 } },
                  "mobility": { "kind": "BACKSTEP", "strength": 0.4, "lift": 0.1 },
                  "vfx": { "asset": "test:beam" }
                }
                """));
    }

    @Test
    void vfxAssetIdsAreValidatedAtParseAndBeamSummaryDamageUsesCeilPulses() {
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_vfx",
                  "stage": { "motion": { "mode": "STRAIGHT" } },
                  "vfx": { "asset": "BAD ID!" }
                }
                """));
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_orb_pulse_vfx",
                  "stage": {
                    "motion": { "mode": "TERRAIN_FOLLOW" },
                    "effects": { "pulse_vfx_asset": "BAD ID!" }
                  },
                  "vfx": { "asset": "test:orb" }
                }
                """));
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_orb_arc_vfx",
                  "stage": {
                    "motion": { "mode": "TERRAIN_FOLLOW" },
                    "detector": { "shape": "POINT_SPHERE", "radius": 2.5, "chain": { "arc_vfx_asset": "UPPERCASE:bad" } }
                  },
                  "vfx": { "asset": "test:orb" }
                }
                """));

        var beamSpec = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:ceil_beam",
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 16.0 },
                    "detector": { "shape": "RAY_CAPSULE" },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 10, "interval_ticks": 4 },
                    "effects": { "damage": 2.5 }
                  },
                  "vfx": { "asset": "test:beam" }
                }
                """);
        // PulseCadence fires at 0, 4, 8 -> 3 pulses = ceil(10 / 4)
        assertEquals(7.5, beamSpec.summaryDamageMax(), 1e-9);
    }

    @Test
    void skillJsonReaderRejectsUnknownRootAndBlockKeysAndWrongFieldTypes() {
        // Typo root key ("cooldwon_ticks") must fail loudly rather than falling back to default cooldown
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:typo_root",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "cooldwon_ticks": 200,
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // Unknown nested block key must also fail
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:typo_vfx",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "vfx": { "asset": "test:beam", "asst": "typo" }
                }
                """));
        // String where integer expected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:str_charges",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "max_charges": "3",
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // Fractional number where integer expected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:float_charges",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "max_charges": 2.9,
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // String where boolean expected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:str_bool",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "allow_lock_on": "false",
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // Non-object where optional block expected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_charge",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "charge": 123,
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // Non-array where status list expected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_status_arr",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "on_hit_statuses": {},
                  "vfx": { "asset": "test:beam" }
                }
                """));
        // Non-object element inside hit_triggers array throws IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_trigger_item",
                  "stage": { "motion": { "mode": "CASTER_ATTACHED" } },
                  "hit_triggers": [123],
                  "vfx": { "asset": "test:beam" }
                }
                """));
    }

    @Test
    void unifiedRadialLinearFalloffMatchesAoeDamageKnockbackAndPullCurves() {
        assertEquals(1.0, SkillArchetypeMath.radialLinearFalloff(0.0, 10.0, 0.25), 1e-9);
        assertEquals(0.25, SkillArchetypeMath.radialLinearFalloff(10.0, 10.0, 0.25), 1e-9);
        assertEquals(0.25, SkillArchetypeMath.radialLinearFalloff(15.0, 10.0, 0.25), 1e-9);
        assertEquals(1.0, SkillArchetypeMath.radialLinearFalloff(4.0, 0.0, 0.25), 1e-9);

        assertEquals(10.0, ProjectileKinematics.aoeDamageAtDistance(10.0, 0.0, 8.0), 1e-9);
        assertEquals(2.5, ProjectileKinematics.aoeDamageAtDistance(10.0, 8.0, 8.0), 1e-9);
        assertEquals(0.0, ProjectileKinematics.aoeDamageAtDistance(10.0, 8.1, 8.0), 1e-9);

        double[] kbCenter = new double[3];
        double[] kbEdge = new double[3];
        ProjectileKinematics.knockbackVector(0, 0, 1, 0, 1, 0, 2.0, 1.0, 0.0, 4.0, kbCenter);
        ProjectileKinematics.knockbackVector(0, 0, 4, 0, 1, 0, 2.0, 1.0, 4.0, 4.0, kbEdge);
        assertEquals(2.0, kbCenter[0], 1e-9);
        assertEquals(1.0, kbCenter[1], 1e-9);
        assertEquals(1.0, kbEdge[0], 1e-9);
        assertEquals(0.5, kbEdge[1], 1e-9);
    }

    private static String readResource(String path) throws Exception {
        try (var stream = SkillEngineRulesTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
