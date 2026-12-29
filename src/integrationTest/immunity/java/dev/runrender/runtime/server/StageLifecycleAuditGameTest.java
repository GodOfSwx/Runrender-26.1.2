package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.VfxPayloads;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class StageLifecycleAuditGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_lifecycle_audit"),
                () -> (Consumer<GameTestHelper>) StageLifecycleAuditGameTest::run);
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "StageAuditGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 155, 0))));
        player.setYRot(0);
        player.yRotO = 0;
        player.setYHeadRot(0);
        player.setXRot(0);
        for (int count : new int[]{2, 3, 4, 6}) {
            assertRing(test, player, count, 360, false);
            assertRing(test, player, count, 120, true);
        }
        assertMotionEntry(test, player);
        assertLockedSibling(test, player);
        assertBeam(test, player, 0);
        assertBeam(test, player, 4);
        assertStaggeredSalvoAim(test, player);
        assertStaggeredSalvoRevalidatesPinnedTarget(test, player);
        test.succeed();
    }

    private static void assertStaggeredSalvoAim(GameTestHelper test, FakePlayer player) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:live_salvo_aim","stage":{
                   "motion":{"mode":"STRAIGHT","speed_per_tick":0.7,"max_range":15,"launch_forward_offset":0},
                   "detector":{"shape":"NONE"},
                   "spawn_pattern":{"mode":"STAGGERED_SALVO","count":3,"stagger_interval_ticks":2}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var level = test.getLevel();
        long now = level.getGameTime();
        var st = new EngineServerState();
        player.setYRot(0);
        player.setXRot(0);
        Vec3 firstAim = player.getViewVector(1.0F);
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now)
                            && st.activeStages.size() == 1 && st.pendingSalvos.size() == 2,
                    "Launch one shot now and queue two more");
            player.setXRot(-60);
            StageRunner.stepAll(level.getServer(), st, now + 2);
            test.assertTrue(st.activeStages.size() == 2 && st.pendingSalvos.size() == 1,
                    "The rising shot releases at its scheduled tick");
            assertStageAim(test, st.activeStages.getLast(), player.getViewVector(1.0F), "rising shot");

            player.setYRot(130);
            player.setXRot(45);
            StageRunner.stepAll(level.getServer(), st, now + 4);
            test.assertTrue(st.activeStages.size() == 3 && st.pendingSalvos.isEmpty(),
                    "The descending shot releases at its scheduled tick");
            assertStageAim(test, st.activeStages.getLast(), player.getViewVector(1.0F), "descending shot after turning");
            assertStageAim(test, st.activeStages.getFirst(), firstAim, "first shot keeps its launch aim");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
    }

    private static void assertStaggeredSalvoRevalidatesPinnedTarget(GameTestHelper test, FakePlayer player) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:salvo_pinned_aim","stage":{
                   "motion":{"mode":"STRAIGHT","speed_per_tick":0.7,"max_range":15,"launch_forward_offset":0},
                   "detector":{"shape":"NONE"},
                   "spawn_pattern":{"mode":"STAGGERED_SALVO","count":4,"stagger_interval_ticks":2}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var level = test.getLevel();
        long now = level.getGameTime();
        var st = new EngineServerState();
        var pinned = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 155, 10);
        var other = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 155, 11);
        pinned.setPos(player.position().add(0, 0, 10));
        other.setPos(player.position().add(-6, 0, 4));
        st.lockedTargets.put(player.getUUID(), new EngineServerRuntime.LockedTarget(pinned));
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now)
                            && st.activeStages.size() == 1 && st.pendingSalvos.size() == 3,
                    "Launch a tracked salvo with a pinned target");
            test.assertTrue(pinned.getUUID().equals(st.activeStages.getFirst().castLockedTargetUuid),
                    "The cast captured the intended lock");

            player.setYRot(130);
            player.setXRot(-45);
            pinned.setPos(player.position().add(3, 1, 8));
            st.lockedTargets.put(player.getUUID(), new EngineServerRuntime.LockedTarget(other));
            StageRunner.stepAll(level.getServer(), st, now + 2);
            test.assertTrue(st.activeStages.size() == 2 && st.pendingSalvos.size() == 2
                            && pinned.getUUID().equals(st.activeStages.getLast().castLockedTargetUuid),
                    "The delayed shot keeps the original lock instead of the player's replacement lock");
            assertStageAim(test, st.activeStages.getLast(),
                    pinned.getBoundingBox().getCenter().subtract(player.getEyePosition()), "valid pinned target");

            pinned.setPos(player.position().add(0, 0, 20));
            StageRunner.stepAll(level.getServer(), st, now + 4);
            test.assertTrue(st.activeStages.size() == 3 && st.pendingSalvos.size() == 1
                            && st.activeStages.getLast().castLockedTargetUuid == null,
                    "An out-of-range target is not carried into the next shot");
            assertStageAim(test, st.activeStages.getLast(), player.getViewVector(1.0F), "out-of-range lock");

            pinned.setPos(player.position().add(0, 0, 10));
            Vec3 eye = player.getEyePosition();
            Vec3 center = pinned.getBoundingBox().getCenter();
            BlockPos obstruction = BlockPos.containing(eye.lerp(center, 0.45));
            var previous = level.getBlockState(obstruction);
            level.setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
            try {
                test.assertTrue(!SkillAimQueries.hasLineOfSight(level, eye, center), "Fixture occludes the original target");
                StageRunner.stepAll(level.getServer(), st, now + 6);
                test.assertTrue(st.activeStages.size() == 4 && st.pendingSalvos.isEmpty()
                                && st.activeStages.getLast().castLockedTargetUuid == null,
                        "No lock survives occlusion");
                assertStageAim(test, st.activeStages.getLast(), player.getViewVector(1.0F), "occluded lock");
            } finally {
                level.setBlockAndUpdate(obstruction, previous);
            }
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            pinned.discard();
            other.discard();
        }
    }

    private static void assertStageAim(GameTestHelper test, StageInstance stage, Vec3 expected, String shot) {
        Vec3 actual = new Vec3(stage.dirX, stage.dirY, stage.dirZ);
        // Minecraft's lookup-table view vector is not necessarily unit length.
        Vec3 expectedDirection = expected.normalize();
        test.assertTrue(actual.distanceToSqr(expectedDirection) < 1e-12, shot + ": expected " + expectedDirection + ", got " + actual);
    }

    private static void assertMotionEntry(GameTestHelper test, FakePlayer player) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:motion_audit","stages":[
                  {"id":"idle","motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "detector":{"shape":"NONE"},"transitions":{"on_expire":"spin"}},
                  {"id":"spin","on_enter_vfx_signal":"go","spawn_pattern":{"mode":"RING","count":2},
                   "motion":{"mode":"ORBIT","anchor":"FIXED_POINT","start_radius":3,"end_radius":3,"hit_radius":0.8},
                   "detector":{"shape":"NONE"},"cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":4},
                   "transitions":{"on_expire":"land"}},
                  {"id":"land","motion":{"mode":"STATIONARY","cast_range":0},"detector":{"shape":"NONE"}}
                 ],"vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var st = new EngineServerState();
        long now = test.getLevel().getGameTime();
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now), "Launch stationary source");
            var first = st.activeStages.getFirst();
            long id = first.vfxInstanceId;
            double elevated = first.posY;
            test.assertTrue(StageRunner.switchToStage(st, first, player, first.stage().transitions().onExpire(), now),
                    "Transition to fixed orbit");
            test.assertTrue(id == first.vfxInstanceId && st.activeStages.size() == 2
                            && elevated == first.orbitCenterY && elevated == st.activeStages.getLast().orbitCenterY,
                    "Elevated fixed-point center is shared by reused and spawned slots");
            assertFreshOrbitSignal(test, st.activeStages.getLast());
            var start = ChargeVfxGameTest.snapshot(id);
            var events = start.history();
            var motion = events.getLast();
            test.assertTrue(events.size() == 4 && events.get(0).numericArg() == 0.8 && events.get(1).numericArg() == 1.6
                            && events.get(2).action() == VfxPayloads.ControlAction.SIGNAL
                            && events.get(2).targetPoint().equals(new Vec3(first.posX, first.posY, first.posZ))
                            && motion.action() == VfxPayloads.ControlAction.MOTION && motion.motion().epoch() == now
                            && motion.motion().orbit().baseAngleDeg() == first.orbitBaseAngleDeg
                            && motion.targetPoint().y == elevated && motion.motion().entityId() == -1,
                    "The ordered entry snapshot matches actual stage t=0: " + events);
            test.assertTrue(StageRunner.switchToStage(st, first, player, first.stage().transitions().onExpire(), now),
                    "Return to stationary without requiring a signal");
            var detach = ChargeVfxGameTest.snapshot(id).history().getLast();
            test.assertTrue(first.vfxInstanceId == id && detach.action() == VfxPayloads.ControlAction.MOTION
                            && detach.motion().orbit() == null && detach.targetPoint().equals(new Vec3(first.posX, first.posY, first.posZ)),
                    "Detach keeps ID and exact point");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
    }

    private static void assertFreshOrbitSignal(GameTestHelper test, StageInstance sibling) {
        var start = ChargeVfxGameTest.snapshot(sibling.vfxInstanceId);
        var events = start.history();
        test.assertTrue(start.orbit() != null && events.size() == 1
                        && events.getFirst().action() == VfxPayloads.ControlAction.SIGNAL
                        && events.getFirst().textArg().equals("go") && events.getFirst().targetPoint() == null,
                "Fresh sibling enters the same phase without replacing its own orbit");
    }

    private static void assertLockedSibling(GameTestHelper test, FakePlayer player) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:locked_sibling_audit","stages":[
                  {"id":"idle","motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "detector":{"shape":"NONE"},"transitions":{"on_expire":"split"}},
                  {"id":"split","motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "spawn_pattern":{"mode":"STAGGERED_SALVO","count":2,"stagger_interval_ticks":1},
                   "detector":{"shape":"NONE"},"cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":4},
                   "transitions":{"on_expire":"spin"}},
                  {"id":"spin","on_enter_vfx_signal":"go",
                   "spawn_pattern":{"mode":"STAGGERED_SALVO","count":2,"stagger_interval_ticks":1},
                   "motion":{"mode":"ORBIT","anchor":"LOCKED_TARGET","start_radius":3,"end_radius":3,"on_anchor_lost":"EXPIRE"},
                   "detector":{"shape":"NONE"},"cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":4}}
                 ],"vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var st = new EngineServerState();
        var target = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 155, 4);
        var level = test.getLevel();
        long now = level.getGameTime();
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 0, 1, -1, 0, now,
                    player.getEyePosition(), player.getViewVector(1), null, target), "Launch with a cast lock");
            var first = st.activeStages.getFirst();
            test.assertTrue(StageRunner.switchToStage(st, first, player, first.stage().transitions().onExpire(), now),
                    "Split stationary stage");
            StageRunner.stepAll(level.getServer(), st, now + 1);
            var sibling = st.activeStages.getLast();
            test.assertTrue(st.activeStages.size() == 2 && target.getUUID().equals(sibling.castLockedTargetUuid),
                    "Delayed stationary sibling retains original cast lock");
            test.assertTrue(StageRunner.switchToStage(st, sibling, player, sibling.stage().transitions().onExpire(), now + 1)
                            && target.getUUID().equals(sibling.orbitAnchorUuid), "Locked orbit uses the retained target");
            StageRunner.stepAll(level.getServer(), st, now + 2);
            test.assertTrue(st.activeStages.size() == 3 && target.getUUID().equals(st.activeStages.getLast().orbitAnchorUuid),
                    "Delayed orbit keeps the same live target");
            assertFreshOrbitSignal(test, st.activeStages.getLast());
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            target.discard();
        }
    }

    private static void assertRing(GameTestHelper test, FakePlayer player, int count, int spread, boolean transition) {
        String orbit = """
                {"id":"orbit","spawn_pattern":{"mode":"RING","count":%d,"spread_angle_deg":%d},
                 "motion":{"mode":"ORBIT","anchor":"CASTER","initial_angle_deg":30,"start_radius":2,"end_radius":2},
                 "detector":{"shape":"NONE"},"cadence":{"mode":"PERIODIC","duration_ticks":20,"interval_ticks":4}}
                """.formatted(count, spread);
        String entry = transition ? """
                {"id":"entry","motion":{"mode":"STATIONARY","cast_range":0},
                 "detector":{"shape":"NONE"},"transitions":{"on_expire":"orbit"}},
                """ : "";
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:orbit_audit","stages":[%s%s],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(entry, orbit));
        var st = new EngineServerState();
        long now = test.getLevel().getGameTime();
        try {
            Vec3 view = player.getViewVector(1.0f);
            double baseYaw = OrbitMotionMath.baseYawDegFromDir(view.x, view.z);
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now), "Orbit fixture admitted");
            if (transition) {
                var first = st.activeStages.getFirst();
                baseYaw = OrbitMotionMath.baseYawDegFromDir(first.dirX, first.dirZ);
                test.assertTrue(StageRunner.switchToStage(st, first, player, first.stage().transitions().onExpire(), now + 1),
                        "Orbit stage transition admitted all siblings");
            }
            test.assertValueEqual(count, st.activeStages.size(), "Orbit slot count");
            for (int i = 0; i < count; i++) {
                var inst = st.activeStages.get(i);
                double phase = spread == 360 ? 360.0 * i / count : -spread / 2.0 + spread * i / (double) (count - 1);
                double angle = Math.toRadians(baseYaw + 30 + phase);
                double dx = inst.posX - player.getX();
                double dz = inst.posZ - player.getZ();
                test.assertTrue(Math.abs(dx + 2 * Math.sin(angle)) < 1e-5
                                && Math.abs(dz - 2 * Math.cos(angle)) < 1e-5,
                        "Orbit must apply the slot angle once: count=" + count + " slot=" + i + " transition=" + transition
                                + " yaw=" + baseYaw + " actual=(" + dx + "," + dz + ")");
            }
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
    }

    private static void assertBeam(GameTestHelper test, FakePlayer player, int delay) {
        String cadence = delay == 0 ? "" : """
                "cadence":{"mode":"DELAYED_CONTACT","delay_ticks":%d},
                """.formatted(delay);
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:beam_audit","stage":{"max_active_per_caster":1,
                 "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":1},
                 "detector":{"shape":"RAY_CAPSULE"},%s"effects":{"damage":3}},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """.formatted(cadence));
        var st = new EngineServerState();
        var level = test.getLevel();
        long now = level.getGameTime();
        var victim = test.spawn(EntityType.HUSK, 0, 155, 4);
        victim.setNoAi(true);
        float before = victim.getHealth();
        long originalVfx = -1L;
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now), "Beam fixture admitted");
            originalVfx = st.activeStages.getFirst().vfxInstanceId;
            if (delay > 0) {
                StageRunner.stepAll(level.getServer(), st, now + delay - 1);
                test.assertTrue(st.activeStages.size() == 1 && victim.getHealth() == before, "No early delayed beam hit");
            }
            StageRunner.stepAll(level.getServer(), st, now + delay);
            test.assertTrue(st.activeStages.isEmpty() && victim.getHealth() < before, "Contact beam hits and releases stage slot");
            float after = victim.getHealth();
            StageRunner.stepAll(level.getServer(), st, now + delay + 1);
            test.assertValueEqual(after, victim.getHealth(), "No second pulse");
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now + delay + 2), "Released slot admits another cast");
        } finally {
            VfxServerRuntime.stop(originalVfx);
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            victim.discard();
        }
    }
}
