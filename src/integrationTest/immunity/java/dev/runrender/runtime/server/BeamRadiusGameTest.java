package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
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
public final class BeamRadiusGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:beam_radius"),
                () -> (Consumer<GameTestHelper>) BeamRadiusGameTest::run);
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
