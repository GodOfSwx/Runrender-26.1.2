package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.runtime.network.EnginePayloads;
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
public final class AimPreviewGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:aim_preview_radius"),
                () -> (Consumer<GameTestHelper>) AimPreviewGameTest::changingRadius);
    }

    private static void changingRadius(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "PreviewGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 55, 0))));
        var state = new EngineServerState();
        var id = player.getUUID();
        var skill = SkillCatalog.get("runrender:preview_radius_gt");
        long now = test.getLevel().getGameTime();
        try {
            player.setHealth(20);
            test.assertTrue(EngineHudSync.selectSkill(state, player, skill.id()), "Select the dynamic field");
            var initial = state.sentPreviews.get(id);
            test.assertValueEqual(5.0, initial.preview().areaRadius(), "At 20 HP the server should preview radius 5");
            // A nonempty feedback key makes an unwanted full refresh observable despite HUD deduplication.
            EngineHudSync.syncHud(state, player, "skill.runrender.feedback.limit");
            var dock = state.sentDocks.get(id);
            var hud = state.sentHuds.get(id);
            // A FakePlayer is outside the live roster; only substitute the player lookup.
            long tick = (now + 4) & ~3L;
            test.assertTrue(!EngineHudSync.dockNeedsPeriodicTick(dock, tick) && initial.dynamic(),
                    "An idle dock must still poll this preview");
            player.setHealth(12);
            EngineHudSync.settleResources(test.getLevel().getServer(), state, tick,
                    (server, uid) -> id.equals(uid) ? player : null);
            var update = state.sentPreviews.get(id);
            test.assertValueEqual(3.0, update.preview().areaRadius(), "HP changed without a skill change");
            test.assertTrue(dock == state.sentDocks.get(id) && hud == state.sentHuds.get(id),
                    "An idle preview refresh must not invalidate HUD or dock");

            // The same preview must also be refreshed by one overlapping full HUD request.
            player.setHealth(16);
            state.skillCharges.tryConsumeCharge(id, "test:other", 1, 4, tick);
            int[] lookups = {0};
            EngineHudSync.settleResources(test.getLevel().getServer(), state, tick + 4, (server, uid) -> {
                lookups[0]++;
                return id.equals(uid) ? player : null;
            });
            test.assertValueEqual(1, lookups[0], "One player lookup for recharge and preview");
            test.assertTrue(state.sentHuds.get(id) != hud, "Full HUD takes priority over preview-only");
            var refreshed = state.sentPreviews.get(id);
            test.assertValueEqual(4.0, refreshed.preview().areaRadius(), "Full HUD includes updated preview");
            EngineHudSync.settleResources(test.getLevel().getServer(), state, tick + 8,
                    (server, uid) -> id.equals(uid) ? player : null);
            test.assertTrue(state.sentPreviews.get(id) == refreshed, "Stable HP reuses the same preview");
            test.assertValueEqual(state.energy.maxEnergy(), state.energy.current(id, now), "Preview spends no energy");
            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(
                    skill.id(), EnginePayloads.InputAction.PRESS, 1));
            test.assertValueEqual(1, state.activeStages.size(), "Press starts the field");
            test.assertValueEqual(refreshed.preview().areaRadius(), state.activeStages.getFirst().scaledDetectorRadius(),
                    "The actual launched field uses the previewed detector radius");
        } finally {
            for (var stage : state.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }
}
