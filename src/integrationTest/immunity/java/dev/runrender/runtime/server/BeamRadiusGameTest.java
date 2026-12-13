package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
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

import java.util.Collections;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class BeamRadiusGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:beam_radius"),
                () -> (Consumer<GameTestHelper>) BeamRadiusGameTest::run);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:beam_crossing"),
                () -> (Consumer<GameTestHelper>) BeamRadiusGameTest::beamCrossing);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:beam_targets"),
                () -> (Consumer<GameTestHelper>) BeamRadiusGameTest::beamTargets);
    }

    private enum Crossing { BLOCK_OWNER, BLOCK_PARTNER, NEAR_MISS, CENTER, TANGENT, MOVED_AWAY }

    private static void beamCrossing(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        long now = level.getGameTime();
        var origin = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 158, 0)));
        var owner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "CrossOwnerGT"));
        var partner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "CrossPartnerGT"));
        owner.connection.markClientLoaded();
        partner.connection.markClientLoaded();
        owner.setPos(origin);
        owner.setYRot(0);
        owner.setXRot(0);
        partner.setYRot(-90);
        partner.setXRot(0);
        var amplifier = SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{
                 "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":0.3},
                 "detector":{"shape":"RAY_CAPSULE"},
                 "cadence":{"mode":"PERIODIC","duration_ticks":8,"interval_ticks":4},
                 "interactions":[{"relation":"ANY","target_tags":["partner"],"action":"AMPLIFY","damage_multiplier":2}]},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """, "test:amplifier");
        var beam = SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{"stage_tags":["partner"],
                 "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":0.5},
                 "detector":{"shape":"RAY_CAPSULE"},
                 "cadence":{"mode":"PERIODIC","duration_ticks":8,"interval_ticks":4}},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """, "test:partner");
        for (boolean reverse : new boolean[]{false, true}) {
            for (var scenario : Crossing.values()) {
                // +Z and +X cross four blocks from both muzzles. The combined radius is 0.8.
                double height = scenario == Crossing.TANGENT ? 0.8 : scenario == Crossing.NEAR_MISS ? 0.81 : 0;
                partner.setPos(origin.add(-4, height, 4));
                BlockPos wall = switch (scenario) {
                    case BLOCK_OWNER -> BlockPos.containing(owner.getEyePosition().add(0, 0, 2));
                    case BLOCK_PARTNER -> BlockPos.containing(partner.getEyePosition().add(2, 0, 0));
                    default -> null;
                };
                var previous = wall == null ? null : level.getBlockState(wall);
                var st = new EngineServerState();
                String label = scenario + " reverse=" + reverse;
                try {
                    test.assertTrue(StageRunner.launch(st, owner, amplifier, 1, -1, now)
                            && StageRunner.launch(st, partner, beam, 1, -1, now), "Launch " + label);
                    var a = st.activeStages.getFirst();
                    var b = st.activeStages.getLast();
                    if (reverse) Collections.reverse(st.activeStages);
                    if (wall != null) level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
                    if (scenario == Crossing.MOVED_AWAY) partner.setPos(origin.add(4, 0, 4));
                    StageRunner.stepAll(level.getServer(), st, now + 1);
                    test.assertTrue(st.activeStages.size() == 2
                                    && Math.abs(a.travelled - (scenario == Crossing.BLOCK_OWNER ? 1.5 : 8)) < 1e-5
                                    && Math.abs(b.travelled - (scenario == Crossing.BLOCK_PARTNER ? 1.5 : 8)) < 1e-5,
                            "Updated beam lengths " + label);
                    double expected = scenario == Crossing.CENTER || scenario == Crossing.TANGENT ? 2 : 1;
                    test.assertValueEqual(expected, b.context.damageMultiplier(), "Beam contact " + label);
                    test.assertValueEqual(1.0, a.context.damageMultiplier(), "Owner unchanged " + label);
                    StageRunner.stepAll(level.getServer(), st, now + 2);
                    test.assertValueEqual(expected, b.context.damageMultiplier(), "No duplicate trigger " + label);
                } finally {
                    if (wall != null) level.setBlockAndUpdate(wall, previous);
                    for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
                }
            }
        }
        test.succeed();
    }

    private static void beamTargets(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        var owner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "BeamTargetsGT"));
        owner.connection.markClientLoaded();
        owner.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 145, 0))));
        owner.setYRot(0);
        owner.setXRot(0);
        checkTargets(test, owner, false);
        checkTargets(test, owner, true);
        test.succeed();
    }

    private static void checkTargets(GameTestHelper test, FakePlayer owner, boolean chain) {
        var level = test.getLevel();
        var beam = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:beam_targets","stage":{
                  "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":1},
                  "detector":{"shape":"RAY_CAPSULE","max_targets":1,
                    "selector":{"priority":"HIGHEST_HP","health_ratio_below":0.95},
                    "chain":{"range":1.2,"max_hops":%d,"damage_multiplier":0.5}},
                  "cadence":{"mode":"PERIODIC","initial_pulse_delay_ticks":1,"duration_ticks":6,"interval_ticks":1},
                  "effects":{"damage":2,"hit_icd_ticks":4,"bypass_vanilla_iframes":true}},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """.formatted(chain ? 1 : 0));
        var near = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 145, 2);
        var excluded = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 145, 4);
        var far = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 145, 6);
        var padding = test.spawnWithNoFreeWill(EntityType.HUSK, 2, 145, 6);
        padding.setPos(owner.position().add(1.5, 0, 6));
        near.setHealth(8);
        far.setHealth(16);
        padding.setHealth(18);
        long now = level.getGameTime();
        var st = new EngineServerState();
        try {
            double gap = padding.getBoundingBox().minX - owner.getX();
            test.assertTrue(gap > 1 && gap < 1.35, "Off-axis target is only in the query padding");
            test.assertTrue(StageRunner.launch(st, owner, beam, 1, -1, now), "Capped beam launched");
            StageRunner.stepAll(level.getServer(), st, now + 1);
            test.assertTrue(far.getHealth() < 16 && near.getHealth() == 8 && excluded.getHealth() == 20,
                    "Only the highest-HP eligible beam contact gets the direct slot");
            if (chain) {
                test.assertTrue(padding.getHealth() < 18, "The selected original seed can chain outside the capsule");
            } else {
                test.assertValueEqual(18f, padding.getHealth(), "Padding cannot consume the direct slot");
                float afterHit = far.getHealth();
                StageRunner.stepAll(level.getServer(), st, now + 2);
                test.assertTrue(far.getHealth() == afterHit && near.getHealth() == 8,
                        "ICD suppresses the selected hit without backfilling the slot");
                near.setHealth(17);
                StageRunner.stepAll(level.getServer(), st, now + 3);
                test.assertTrue(near.getHealth() < 17, "Earlier non-selected contacts did not spend their ICD");
            }
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            near.discard();
            excluded.discard();
            far.discard();
            padding.discard();
        }
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        var owner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "BeamRadiusGT"));
        owner.connection.markClientLoaded();
        owner.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 135, 0))));
        owner.setYRot(0);
        owner.setXRot(0);
        var beam = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:beam","stage":{
                  "stage_tags":["beam"],
                  "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":1},
                  "detector":{"shape":"RAY_CAPSULE"},
                  "cadence":{"mode":"PERIODIC","initial_pulse_delay_ticks":1,"duration_ticks":6,"interval_ticks":1},
                  "effects":{"damage":2,"bypass_vanilla_iframes":true}},
                 "vfx":{"asset":"runrender:solaris_beam"}}
                """);
        var field = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:field","stage":{
                  "motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                  "interactions":[{"relation":"SELF","target_tags":["beam"],"action":"AMPLIFY","radius_multiplier":2}]},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var center = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 135, 2);
        var shoulder = test.spawnWithNoFreeWill(EntityType.HUSK, 2, 135, 4);
        var outside = test.spawnWithNoFreeWill(EntityType.HUSK, 2, 135, 6);
        outside.setPos(owner.position().add(2.5, 0, 6));
        double gap = shoulder.getBoundingBox().minX - owner.getX();
        double outerGap = outside.getBoundingBox().minX - owner.getX();
        test.assertTrue(gap > 1.35 && gap < 2 && outerGap > 2 && outerGap < 2.35,
                "Fixtures straddle the original search box, amplified radius, and query padding");
        float centerHp = center.getHealth(), shoulderHp = shoulder.getHealth(), outerHp = outside.getHealth();
        long now = level.getGameTime();
        var st = new EngineServerState();
        try {
            test.assertTrue(StageRunner.launch(st, owner, beam, 1, -1, now)
                    && StageRunner.launch(st, owner, field, 1, -1, now), "Beam and amplifier launched");
            // The first pulse precedes the interaction sweep; only the next pulse is amplified.
            StageRunner.stepAll(level.getServer(), st, now + 1);
            test.assertTrue(center.getHealth() < centerHp && shoulder.getHealth() == shoulderHp
                    && outside.getHealth() == outerHp, "Unmodified radius only hits the center");
            test.assertValueEqual(2.0, st.activeStages.getFirst().context.radiusMultiplier(), "Field doubled beam radius");
            StageRunner.stepAll(level.getServer(), st, now + 2);
            test.assertTrue(shoulder.getHealth() < shoulderHp, "Amplified beam reaches the off-axis hitbox");
            test.assertValueEqual(outerHp, outside.getHealth(), "Search padding is not part of the hit radius");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            center.discard();
            shoulder.discard();
            outside.discard();
        }
        test.succeed();
    }
}
