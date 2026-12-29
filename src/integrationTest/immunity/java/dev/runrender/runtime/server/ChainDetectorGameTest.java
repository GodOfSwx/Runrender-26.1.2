package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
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
public final class ChainDetectorGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:chain_detector_audit"),
                () -> (Consumer<GameTestHelper>) ChainDetectorGameTest::run);
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "ChainDetectorGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 155, 0))));
        player.setYRot(0);
        player.setXRot(0);
        beamHopsUseOwnReachAndLos(test, player);
        cylinderUsesRankedDirectSeeds(test, player);
        cylinderPullRespectsVerticalSpan(test, player);
        test.succeed();
    }

    private static void beamHopsUseOwnReachAndLos(GameTestHelper test, FakePlayer player) {
        var beam = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:beam_chains","stage":{
                   "motion":{"mode":"CASTER_ATTACHED","range":12,"hit_radius":0.3},
                   "detector":{"shape":"RAY_CAPSULE","selector":{"require_los":true},
                               "chain":{"range":4,"max_hops":1,"damage_multiplier":0.5}},
                   "cadence":{"mode":"PERIODIC","initial_pulse_delay_ticks":1,"duration_ticks":5,"interval_ticks":4},
                   "effects":{"damage":6,"bypass_vanilla_iframes":true}},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """);
        var st = new EngineServerState();
        var level = test.getLevel();
        Vec3 origin = player.position();
        var seed = spawnHusk(test, origin.add(0, 0, 4));
        var visibleHop = spawnHusk(test, origin.add(3, 0, 4));
        var hiddenHop = spawnHusk(test, origin.add(-3, 0, 4));
        var behindBeamWall = spawnHusk(test, origin.add(0, 0, 10));
        BlockPos hopWall = BlockPos.containing(seed.getBoundingBox().getCenter()
                .lerp(hiddenHop.getBoundingBox().getCenter(), 0.5));
        BlockPos beamWall = BlockPos.containing(player.getEyePosition().add(0, 0, 7));
        var oldHop = level.getBlockState(hopWall);
        var oldBeam = level.getBlockState(beamWall);
        try {
            level.setBlockAndUpdate(hopWall, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(beamWall, Blocks.STONE.defaultBlockState());
            test.assertTrue(!SkillAimQueries.hasLineOfSight(level, seed.getBoundingBox().getCenter(),
                    hiddenHop.getBoundingBox().getCenter()), "The hop wall really blocks the path");
            float seedBefore = seed.getHealth();
            float visibleBefore = visibleHop.getHealth();
            float blockedBefore = hiddenHop.getHealth();
            float farBefore = behindBeamWall.getHealth();
            long now = level.getGameTime();
            test.assertTrue(StageRunner.launch(st, player, beam, 1, -1, now), "Chain beam launched");
            StageRunner.stepAll(level.getServer(), st, now + 1);
            test.assertTrue(seed.getHealth() < seedBefore, "The direct beam contact seeds the chain");
            test.assertTrue(visibleHop.getHealth() < visibleBefore, "A visible neighbor outside the beam is reached");
            test.assertValueEqual(blockedBefore, hiddenHop.getHealth(), "An in-range hop does not cross a wall");
            test.assertValueEqual(farBefore, behindBeamWall.getHealth(), "An entity past the beam wall is not a direct seed");
        } finally {
            level.setBlockAndUpdate(hopWall, oldHop);
            level.setBlockAndUpdate(beamWall, oldBeam);
            cleanup(st, seed, visibleHop, hiddenHop, behindBeamWall);
        }
    }

    private static void cylinderUsesRankedDirectSeeds(GameTestHelper test, FakePlayer player) {
        var cylinder = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:cylinder_chains","stage":{
                   "motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "detector":{"shape":"CYLINDER","radius":2,"max_targets":1,"selector":{"priority":"LOWEST_HP"},
                               "chain":{"range":0.45,"max_hops":1,"damage_multiplier":0.5}},
                   "cadence":{"mode":"PERIODIC","initial_pulse_delay_ticks":1,"duration_ticks":5,"interval_ticks":4},
                   "effects":{"damage":6,"bypass_vanilla_iframes":true}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var level = test.getLevel();
        long now = level.getGameTime();
        var st = new EngineServerState();
        test.assertTrue(StageRunner.launch(st, player, cylinder, 1, -1, now), "Chain cylinder launched");
        var stage = st.activeStages.getFirst();
        var center = new Vec3(stage.posX, stage.posY, stage.posZ);
        var nearerFull = spawnHusk(test, center.add(-1.2, -0.7, 0));
        var cylinderCorner = spawnHusk(test, center.add(1.9, 1.7, 0));
        var hopOnly = spawnHusk(test, center.add(2.65, 1.7, 0));
        try {
            cylinderCorner.setHealth(10);
            float nearbyBefore = nearerFull.getHealth();
            float hopBefore = hopOnly.getHealth();
            test.assertTrue(cylinderCorner.getBoundingBox().distanceToSqr(center) > 4.0,
                    "The low-HP target sits in the cylinder's corner, outside the sphere");
            StageRunner.stepAll(level.getServer(), st, now + 1);
            test.assertTrue(cylinderCorner.getHealth() < 10, "The highest-priority cylinder contact is the only direct seed");
            test.assertValueEqual(nearbyBefore, nearerFull.getHealth(), "A lower-priority contact does not bypass the cap");
            test.assertTrue(hopOnly.getHealth() < hopBefore, "A hop outside the cylinder still works after a capped seed");
        } finally {
            cleanup(st, nearerFull, cylinderCorner, hopOnly);
        }
    }

    private static void cylinderPullRespectsVerticalSpan(GameTestHelper test, FakePlayer player) {
        var cylinder = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:cylinder_pull","stage":{
                   "motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "detector":{"shape":"CYLINDER","radius":2,
                               "chain":{"range":0.65,"max_hops":1,"damage_multiplier":0.5}},
                   "cadence":{"mode":"PERIODIC","initial_pulse_delay_ticks":2,"duration_ticks":6,"interval_ticks":3},
                   "effects":{"damage":6,"pull_strength":0.4,"bypass_vanilla_iframes":true}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var level = test.getLevel();
        long now = level.getGameTime();
        var st = new EngineServerState();
        test.assertTrue(StageRunner.launch(st, player, cylinder, 1, -1, now), "Pull cylinder launched");
        var stage = st.activeStages.getFirst();
        var center = new Vec3(stage.posX, stage.posY, stage.posZ);
        var overlapping = spawnHusk(test, center.add(1.0, -2.25, 0));
        var above = spawnHusk(test, center.add(1.0, 2.3, 0));
        var below = spawnHusk(test, center.add(1.0, -5.5, 0));
        var hopOnly = spawnHusk(test, center.add(2.15, -2.25, 0));
        try {
            float seedHealth = overlapping.getHealth();
            float hopHealth = hopOnly.getHealth();
            Vec3 falling = new Vec3(0.2, -0.75, 0.1);
            for (var entity : new LivingEntity[] {overlapping, above, below, hopOnly}) {
                entity.setDeltaMovement(falling);
                entity.fallDistance = 9.0F;
                entity.hurtMarked = false;
            }
            test.assertTrue(overlapping.getY() < center.y - 2.0
                    && overlapping.getBoundingBox().maxY > center.y - 2.0,
                    "The in-zone hitbox overlaps the cylinder even though its feet are below it");
            test.assertTrue(above.getBoundingBox().minY > center.y + 2.0
                    && below.getBoundingBox().maxY < center.y - 2.0,
                    "The high and low controls are entirely outside the cylinder's vertical span");
            StageRunner.stepAll(level.getServer(), st, now + 1);
            test.assertTrue(overlapping.getDeltaMovement().x < falling.x * 0.6 && overlapping.fallDistance == 0.0,
                    "Force-only ticks still pull and reset fall distance for an overlapping hitbox");
            test.assertValueEqual(seedHealth, overlapping.getHealth(), "The first tick does not pulse");
            test.assertValueEqual(hopHealth, hopOnly.getHealth(), "No chain hit before the pulse");
            assertUnaffectedFall(test, above, falling, "Above on a force-only tick");
            assertUnaffectedFall(test, below, falling, "Below on a force-only tick");
            assertUnaffectedFall(test, hopOnly, falling, "Beyond the horizontal radius on a force-only tick");

            overlapping.fallDistance = 9.0F;
            StageRunner.stepAll(level.getServer(), st, now + 2);
            test.assertTrue(overlapping.getHealth() < seedHealth && overlapping.fallDistance == 0.0,
                    "The pulse still hits and applies force to the overlapping target");
            test.assertTrue(hopOnly.getHealth() < hopHealth, "The pulse still chains beyond the horizontal radius");
            assertUnaffectedFall(test, above, falling, "Above on a pulse tick");
            assertUnaffectedFall(test, below, falling, "Below on a pulse tick");
        } finally {
            cleanup(st, overlapping, above, below, hopOnly);
        }
    }

    private static void assertUnaffectedFall(GameTestHelper test, LivingEntity target, Vec3 falling, String context) {
        test.assertValueEqual(falling, target.getDeltaMovement(), context + ": velocity is unchanged");
        test.assertTrue(target.fallDistance == 9.0 && !target.hurtMarked,
                context + ": fall distance and motion notification are unchanged");
    }

    private static LivingEntity spawnHusk(GameTestHelper test, Vec3 pos) {
        var husk = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 155, 0);
        husk.setPos(pos);
        return husk;
    }

    private static void cleanup(EngineServerState st, LivingEntity... targets) {
        for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        for (var target : targets) target.discard();
    }
}
