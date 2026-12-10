package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class StageCloneGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        Consumer<GameTestHelper> fn = StageCloneGameTest::flight;
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_clone_flight"), () -> fn);
    }

    private static SkillSpec skill(int maxClones, int casterLimit) {
        return SkillJsonReader.parseSkill("""
                  {"schema_version":2,"id":"runrender:clone_regression","cooldown_ticks":5,
                   "stage":{"motion":{"mode":"GRAVITY","speed_per_tick":0.9,"gravity_per_tick":0.05,
                                      "max_range":7,"hit_radius":0.1,"launch_forward_offset":0.4},
                            "max_active_per_server":128,"max_active_per_caster":%d,
                            "clone_self":{"every_distance":1.5,"max_clones":%d},
                            "detector":{"shape":"NONE"},"cadence":{"mode":"INSTANT_CONTACT"}},
                   "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(casterLimit, maxClones));
    }

    private static void flight(GameTestHelper test) {
        // Private stage store avoids stepping other simultaneous GameTests. Use the real server launch and tick paths.
        var level = test.getLevel();
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var owner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "StageCloneGT"));
        owner.connection.markClientLoaded();
        owner.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 25, 0))));
        owner.setYRot(0); owner.setXRot(0);
        var server = level.getServer();
        long t = level.getGameTime();
        var st = new EngineServerState();
        var spec = skill(1, 8);
        test.assertTrue(StageRunner.launch(st, owner, spec, .65, -1, t), "launched real gravity flight");
        var parent = st.activeStages.getFirst();
        parent.context = parent.context.withMultiplied(2, 1, 3);
        StageRunner.stepAll(server, st, t + 1);
        test.assertTrue(st.activeStages.size() == 1, "below distance threshold");
        StageRunner.stepAll(server, st, t + 2);
        test.assertTrue(st.activeStages.size() == 2, "distance crossing produced one snapshot");
        var child = st.activeStages.getLast();
        test.assertTrue(parent.posY == child.posY && parent.posZ == child.posZ && parent.posX == child.posX
                        && child.prevPosZ == child.posZ && parent.velY == child.velY && child.velY < 0
                        && parent.velZ == child.velZ && parent.velX == child.velX && child.travelled == parent.travelled,
                "clone continues the actual fallen velocity, position and range; no birth movement");
        test.assertTrue(parent.activeId != child.activeId && parent.vfxInstanceId > 0 && child.vfxInstanceId > 0
                        && parent.vfxInstanceId != child.vfxInstanceId && parent.probeHit != child.probeHit
                        && child.context.cloneDescendant() && parent.context.castId().equals(child.context.castId())
                        && owner.getUUID().equals(child.casterUuid) && child.context.damageMultiplier() == 2
                        && child.context.radiusMultiplier() == 3 && child.chargeRatio == parent.chargeRatio
                        && parent.stageStartTick == child.stageStartTick && parent.endTick == child.endTick,
                "independent IDs/scratch, same owner, timing, charge and amplification");
        test.assertTrue(VfxServerRuntime.stop(child.vfxInstanceId)
                        && VfxServerRuntime.setParam(parent.vfxInstanceId, "power", .5),
                "stopping child playback does not stop parent");
        for (int i = 3; i <= 12; i++) {
            StageRunner.stepAll(server, st, t + i);
            test.assertTrue(st.activeStages.isEmpty() || st.activeStages.size() == 2, "same expiry, no clone cascade");
        }
        test.assertTrue(st.activeStages.isEmpty(), "both expire on original range, no orphan");
        VfxServerRuntime.stop(parent.vfxInstanceId);

        var capped = new EngineServerState();
        StageRunner.launch(capped, owner, skill(8, 1), .5, -1, t);
        StageRunner.stepAll(server, capped, t + 1);
        StageRunner.stepAll(server, capped, t + 2);
        test.assertTrue(capped.activeStages.size() == 1 && capped.activeStages.getFirst().emittedClones == 0,
                "per-owner capacity denies split, preserving the source");
        VfxServerRuntime.stop(capped.activeStages.getFirst().vfxInstanceId);
        // 33 equally eligible roots in one step; a clone lineage never receives a second emission pass.
        var burst = new EngineServerState();
        var burstSpec = skill(1, 0);
        int roots = StageCloneService.MAX_BIRTHS_PER_TICK + 1;
        for (int i = 0; i < roots; ++i) {
            test.assertTrue(StageRunner.launch(burst, owner, burstSpec, .5, -1, t), "burst root launched");
        }
        for (int i = 1; i <= 2; ++i) StageRunner.stepAll(server, burst, t + i);
        test.assertTrue(burst.activeStages.size() == roots + StageCloneService.MAX_BIRTHS_PER_TICK,
                "global birth cap applies even while owner/server stage capacity remains");
        for (var stage : burst.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        test.succeed();
    }
}
