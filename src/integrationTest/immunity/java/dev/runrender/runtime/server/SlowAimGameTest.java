package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads.SkillPreviewSync;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class SlowAimGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:slow_gravity_aim"),
                () -> (Consumer<GameTestHelper>) SlowAimGameTest::gravity);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:slow_arc_aim"),
                () -> (Consumer<GameTestHelper>) SlowAimGameTest::arc);
    }

    private static void gravity(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        flight(test, "GRAVITY", 2, 0.0025, false);
        flight(test, "GRAVITY", 8, 0.00001, true);
        test.succeed();
    }

    private static void arc(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        flight(test, "ARC", 8, 0, true);
        flight(test, "ARC", 255.0 / 64, 0, false); // expires on the very last allowed sample
        flight(test, "ARC", 2, 0.5, false);
        test.succeed();
    }

    private static void flight(GameTestHelper test, String mode, double range, double bend, boolean partial) {
        boolean arc = mode.equals("ARC");
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"runrender:slow_aim","stage":{
                  "motion":{"mode":"%s","speed_per_tick":0.015625,"%s":%s,
                            "max_range":%s,"hit_radius":0.1,"launch_forward_offset":0},
                  "detector":{"shape":"POINT_SPHERE","radius":1}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(mode, arc ? "arc_height" : "gravity_per_tick", bend, range));
        var level = test.getLevel();
        var caster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "SlowAimGT"));
        caster.connection.markClientLoaded();
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 61, 0))));
        caster.setYRot(0); caster.yRotO = 0; caster.setYHeadRot(0); caster.setXRot(0); caster.xRotO = 0;
        var st = new EngineServerState();
        long now = level.getGameTime();
        AimPreviewSpec spec;
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), caster.registryAccess());
        try {
            SkillPreviewSync.STREAM_CODEC.encode(buf, EngineHudSync.previewUpdate(st, caster.getUUID(), caster, skill, now));
            spec = SkillPreviewSync.STREAM_CODEC.decode(buf).preview();
        } finally {
            buf.release();
        }
        test.assertTrue(spec.travelPerTick() == 1.0 / 64, "Wire preserves authored speed");
        test.assertTrue(StageRunner.launch(st, caster, skill, 1, -1, now), "Launched " + mode);
        var stage = st.activeStages.getFirst();
        try {
            var origin = new Vec3(stage.posX, stage.posY, stage.posZ);
            var aim = new Vec3(stage.dirX, stage.dirY, stage.dirZ);
            var path = new SkillAimQueries.OrbPath();
            var hit = new ProjectileKinematics.ProbeHit();
            var step = new BallisticMotionMath.StepResult();
            var ground = new BlockPos.MutableBlockPos();
            if (arc) {
                var target = SkillAimQueries.pullCenter(level, caster.getEyePosition(), aim, spec.range(), spec.snapDownRange(), null);
                SkillAimQueries.previewArcPath(level, caster, origin, target, spec, ground, hit, step, path);
            } else {
                SkillAimQueries.previewGravityPath(level, caster, origin, aim, spec, ground, hit, step, path);
            }
            // 256 samples include the origin. Even a compressed straight path gets only 255 ticks.
            int ticks = 0;
            while (ticks < 255 && !st.activeStages.isEmpty()) StageRunner.stepAll(level.getServer(), st, now + ++ticks);
            int last = path.count() - 1;
            var expected = new Vec3(stage.posX, stage.posY, stage.posZ);
            var preview = new Vec3(path.x(last), path.y(last), path.z(last));
            test.assertTrue(partial == !st.activeStages.isEmpty() && !path.blocked()
                    && expected.distanceTo(preview) < 1e-7 && partial == (step.outcome == BallisticMotionMath.Outcome.CONTINUE),
                    mode + " tick=" + ticks + " actual=" + expected.subtract(origin) + " preview=" + preview.subtract(origin)
                            + " terminal=" + step.outcome);
            if (bend > 0.0001) test.assertTrue(last == ticks, "Curved samples follow the server step size");
        } finally {
            VfxServerRuntime.stop(stage.vfxInstanceId);
        }
    }
}
