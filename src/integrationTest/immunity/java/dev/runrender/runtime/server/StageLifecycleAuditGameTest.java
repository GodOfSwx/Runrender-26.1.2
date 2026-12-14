package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.rules.OrbitMotionMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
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
        assertBeam(test, player, 0);
        assertBeam(test, player, 4);
        test.succeed();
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
