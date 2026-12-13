package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class GravityRangeGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:gravity_range"),
                () -> (Consumer<GameTestHelper>) GravityRangeGameTest::run);
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var caster = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "GravityGT"));
        caster.connection.markClientLoaded();
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 41, 0))));
        caster.setYRot(0); caster.yRotO = 0; caster.setYHeadRot(0); caster.setXRot(0); caster.xRotO = 0;
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 1, 42, 3);
        cow.setPos(caster.getEyePosition().add(0, -0.8, 3.45));
        try {
            // Contact at ~2.90 after inflating the cow's box: its center is outside both ranges.
            flight(test, caster, 2.75, false, cow);
            flight(test, caster, 3.15, true, cow);
        } finally {
            cow.discard();
        }
        var wall = new BlockPos(1, 42, 4); // 3.5 forward from the origin
        test.setBlock(wall, Blocks.STONE);
        try {
            flight(test, caster, 3.4, false, null);
            flight(test, caster, 3.8, true, null);
        } finally {
            test.setBlock(wall, Blocks.AIR);
        }
        flight(test, caster, 2.5, false, null);
        test.succeed();
    }

    private static void flight(GameTestHelper test, FakePlayer caster, double range, boolean hit, LivingEntity target) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"runrender:gravity_range","stage":{
                  "motion":{"mode":"GRAVITY","speed_per_tick":2,"gravity_per_tick":0.1,
                            "max_range":%s,"hit_radius":0.1,"launch_forward_offset":0},
                  "detector":{"shape":"POINT_SPHERE","radius":0},"effects":{"damage":3}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(range));
        var level = test.getLevel();
        long t = level.getGameTime();
        var st = new EngineServerState();
        test.assertTrue(StageRunner.launch(st, caster, skill, 1, -1, t), "Gravity launch");
        var stage = st.activeStages.getFirst();
        try {
            var origin = new Vec3(stage.posX, stage.posY, stage.posZ);
            var path = new SkillAimQueries.OrbPath();
            SkillAimQueries.previewGravityPath(level, caster, origin, new Vec3(stage.dirX, stage.dirY, stage.dirZ),
                    skill.toAimPreviewSpec(), new BlockPos.MutableBlockPos(), new ProjectileKinematics.ProbeHit(),
                    new BallisticMotionMath.StepResult(), path);
            float before = target == null ? 0 : target.getHealth();
            StageRunner.stepAll(level.getServer(), st, t + 1);
            double first = Math.hypot(2, 0.1);
            test.assertTrue(st.activeStages.size() == 1 && Math.abs(stage.travelled - first) < 1e-7,
                    "First tick uses full 3D displacement");
            StageRunner.stepAll(level.getServer(), st, t + 2);
            int last = path.count() - 1;
            var predicted = new Vec3(path.x(last), path.y(last), path.z(last));
            var actual = new Vec3(stage.posX, stage.posY, stage.posZ);
            double damage = target == null ? 0 : before - target.getHealth();
            test.assertTrue(st.activeStages.isEmpty() && path.blocked() == hit && actual.distanceTo(predicted) < 1e-7
                    && damage == (target != null && hit ? 3 : 0)
                    && (hit ? stage.travelled < range : Math.abs(stage.travelled - range) < 1e-7),
                    "range=" + range + ", travelled=" + stage.travelled + ", blocked=" + path.blocked()
                            + ", damage=" + damage + ", actual=" + actual + ", preview=" + predicted);
            if (!hit) {
                double fraction = (range - first) / Math.hypot(2, 0.2);
                test.assertTrue(actual.distanceTo(origin.add(0, -0.1 - 0.2 * fraction, 2 + 2 * fraction)) < 1e-6,
                        "Expiration uses the remaining path length, not horizontal distance");
            }
        } finally {
            VfxServerRuntime.stop(stage.vfxInstanceId);
        }
    }
}
