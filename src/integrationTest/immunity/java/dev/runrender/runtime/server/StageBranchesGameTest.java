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

import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class StageBranchesGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:conditional_stage_routes"),
                () -> (Consumer<GameTestHelper>) StageBranchesGameTest::run);
    }

    private static FakePlayer caster(GameTestHelper test, int x) {
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "Branch" + x));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(x, 71, 0))));
        player.setYRot(0); player.yRotO = 0; player.setYHeadRot(0); player.setXRot(0); player.xRotO = 0;
        return player;
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        for (int x = -1; x <= 6; x++) {
            for (int z = -1; z <= 8; z++) test.setBlock(new BlockPos(x, 70, z), Blocks.STONE);
        }
        test.setBlock(new BlockPos(5, 72, 4), Blocks.STONE);
        var entityCaster = caster(test, 1);
        var blockCaster = caster(test, 5);
        var hit = test.spawnWithNoFreeWill(EntityType.HUSK, 1, 71, 4);
        hit.setHealth(12.0F);
        String timed = """
                ,"motion":{"mode":"STATIONARY"},"cadence":{"mode":"PERIODIC","duration_ticks":20,"interval_ticks":10}
                """;
        var skill = SkillJsonReader.parseSkill("""
                {"id":"runrender:conditional_gt","stages":[{"id":"flight",
                  "motion":{"mode":"STRAIGHT","max_range":12,"speed_per_tick":2,"hit_radius":0.4},
                  "detector":{"shape":"POINT_SPHERE","radius":0},"effects":{"damage":4},
                  "transitions":{"on_entity_hit":[{"when":{"left":"target.hp","op":"==","right":12},
                  "to":"matched","exclude_trigger_target":true},{"to":"missed"}],
                  "on_block_hit":[{"when":{"left":"caster.hp","op":">","right":0},"to":"wall"},{"to":"missed"}]}},
                {"id":"matched","motion":{"mode":"STATIONARY"},
                  "cadence":{"mode":"PERIODIC","duration_ticks":6,"interval_ticks":4},
                  "transitions":{"on_expire":{"when":{"left":"caster.hp","op":">","right":0},"to":"expired"}}},
                {"id":"missed"%s},{"id":"wall"%s},{"id":"expired"%s}],"vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(timed, timed, timed));
        var st = EngineServerRuntime.state(test.getLevel().getServer());
        test.assertTrue(EngineServerRuntime.castDirect(entityCaster, skill, 0), "entity lane launches");
        test.assertTrue(EngineServerRuntime.castDirect(blockCaster, skill, 0), "block lane launches");
        test.runAfterDelay(4, () -> {
            var first = st.activeStages.stream().filter(s -> entityCaster.getUUID().equals(s.casterUuid) && s.spec == skill)
                    .findFirst().orElse(null);
            test.assertTrue(first != null && first.stage().id().equals("matched"), "first branch used the victim's pre-impact HP");
            test.assertTrue(first != null && first.context.shouldExclude(hit.getUUID()), "branch excluded the actual hit entity");
            test.assertTrue(st.activeStages.stream().anyMatch(s -> blockCaster.getUUID().equals(s.casterUuid)
                    && s.spec == skill && s.stage().id().equals("wall")), "block hit evaluated caster context");
            test.runAfterDelay(8, () -> {
                test.assertTrue(st.activeStages.stream().anyMatch(s -> entityCaster.getUUID().equals(s.casterUuid)
                        && s.spec == skill && s.stage().id().equals("expired")), "field expired into a conditional stage");
                test.succeed();
            });
        });
    }
}
