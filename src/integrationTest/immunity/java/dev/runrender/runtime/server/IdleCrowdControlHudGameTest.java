package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusSpec;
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
public final class IdleCrowdControlHudGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:idle_crowd_control_hud"),
                () -> (Consumer<GameTestHelper>) IdleCrowdControlHudGameTest::run);
    }

    private static void run(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "CrowdControlGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 55, 0))));
        var state = new EngineServerState();
        var id = player.getUUID();
        long now = level.getGameTime();
        int root = EnginePayloads.STATUS_ROOT_BIT;
        int silence = EnginePayloads.STATUS_SILENCE_BIT;
        int stun = EnginePayloads.STATUS_STUN_BIT;

        EngineHudSync.syncHud(state, player, "skill.runrender.feedback.limit");
        var initialHud = state.sentHuds.get(id);
        flags(test, state, id, 0);
        test.assertTrue(!EngineHudSync.dockNeedsPeriodicTick(state.sentDocks.get(id), now),
                "The dock was idle before the first status arrived");

        var rootEntry = status("test:idle_root", StatusSpec.EffectKind.ROOT, 8, 0);
        CombatResolver.applyStatusEntry(state, level, player, id, player, rootEntry, now);
        flags(test, state, id, root);
        var rootedDock = state.sentDocks.get(id);
        CombatResolver.applyStatusEntry(state, level, player, id, player, rootEntry, now);
        test.assertTrue(rootedDock == state.sentDocks.get(id), "Refreshing ROOT does not send another dock");

        CombatResolver.applyStatusEntry(state, level, player, id, player,
                status("test:idle_silence", StatusSpec.EffectKind.SILENCE, 12, 0), now);
        flags(test, state, id, root | silence);
        CombatResolver.applyStatusEntry(state, level, player, id, player,
                status("test:idle_stun", StatusSpec.EffectKind.STUN, 3, 0), now);
        flags(test, state, id, root | silence | stun);
        var stunnedDock = state.sentDocks.get(id);
        test.assertValueEqual(1, CombatResolver.cleanseStatuses(state, level, player, id,
                new EffectSpec.CleanseRule("test:idle_silence", "", null, 1), now), "Remove the explicit silence");
        test.assertTrue(stunnedDock == state.sentDocks.get(id), "STUN still implies SILENCE; flags did not change");

        CombatResolver.stepStatuses(state, now + 2);
        test.assertTrue(stunnedDock == state.sentDocks.get(id), "STUN remains through its last active tick");
        CombatResolver.stepStatuses(state, now + 3);
        flags(test, state, id, root);
        test.assertValueEqual(1, CombatResolver.cleanseStatuses(state, level, player, id,
                new EffectSpec.CleanseRule("test:idle_root", "", null, 1), now + 3), "Remove the last control status");
        flags(test, state, id, 0);
        test.assertTrue(initialHud == state.sentHuds.get(id), "CC changes did not disturb existing HUD feedback");

        CombatResolver.applyStatusEntry(state, level, player, id, player,
                status("test:idle_shield", StatusSpec.EffectKind.SHIELD, 10, 5), now + 3);
        test.assertValueEqual(5.0, state.sentHuds.get(id).shieldPotency(), "Shield still uses the full HUD sync");
        test.assertValueEqual(1, CombatResolver.cleanseStatuses(state, level, player, id,
                new EffectSpec.CleanseRule("test:idle_shield", "", null, 1), now + 3), "Remove the shield");
        test.assertValueEqual(0.0, state.sentHuds.get(id).shieldPotency(), "Shield cleanse clears the full HUD");
        flags(test, state, id, 0);

        test.assertTrue(EngineHudSync.selectSkill(state, player, "runrender:aegis_ward_gt"), "Select the fixed cooldown fixture");
        test.assertValueEqual(60, state.sentHuds.get(id).cooldownTotalTicks(), "Unmodified cooldown");
        var hastedRoot = new StatusSpec.Entry("test:idle_root_haste", StatusSpec.EffectKind.ROOT,
                4, 20, 0, 1, StatusSpec.StackRule.REFRESH, "", null, 0, null, null,
                new StatModifiersSpec(0, 0, 0, 1, 0));
        CombatResolver.applyStatusEntry(state, level, player, id, player, hastedRoot, now + 3);
        flags(test, state, id, root);
        test.assertValueEqual(30, state.sentHuds.get(id).cooldownTotalTicks(), "ROOT with haste updates the full HUD too");
        CombatResolver.stepStatuses(state, now + 7);
        flags(test, state, id, 0);
        test.assertValueEqual(60, state.sentHuds.get(id).cooldownTotalTicks(), "Expiry restores the full HUD cooldown");
        test.succeed();
    }

    private static void flags(GameTestHelper test, EngineServerState state, UUID id, int expected) {
        var dock = state.sentDocks.get(id);
        test.assertTrue(dock != null && dock.statusFlags() == expected, "Expected dock flags: " + expected + ", got " + dock);
    }

    private static StatusSpec.Entry status(String id, StatusSpec.EffectKind kind, int duration, double potency) {
        return new StatusSpec.Entry(id, kind, duration, 20, potency, 1, StatusSpec.StackRule.REFRESH, "");
    }
}
