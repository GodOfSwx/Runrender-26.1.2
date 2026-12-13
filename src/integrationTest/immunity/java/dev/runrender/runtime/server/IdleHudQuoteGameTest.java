package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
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
public final class IdleHudQuoteGameTest {
    private static final String SKILL = "runrender:zz_idle_quote_gt";

    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:idle_hud_quote"),
                () -> (Consumer<GameTestHelper>) IdleHudQuoteGameTest::changingQuote);
    }

    private static EnginePayloads.ActiveSlotHud quote(EnginePayloads.DockSync dock) {
        return dock.activeSlots().stream().filter(slot -> SKILL.equals(slot.skillId())).findFirst().orElseThrow();
    }

    private static void changingQuote(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "QuoteGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 55, 0))));
        var state = new EngineServerState();
        var id = player.getUUID();
        long now = test.getLevel().getGameTime();
        long tick = (now + 4) & ~3L;
        // FakePlayer is outside the roster; substitute only the player lookup.
        int[] lookups = {0};
        java.util.function.LongConsumer settle = time -> EngineHudSync.settleResources(
                test.getLevel().getServer(), state, time, (server, uid) -> {
                    lookups[0]++;
                    return uid.equals(id) ? player : null;
                });
        try {
            // The dynamic fixture is at the opposite end of the catalog, outside these seven slots.
            EngineHudSync.selectSkill(state, player, "runrender:aegis_ward_gt");
            settle.accept(tick);
            test.assertValueEqual(0, lookups[0], "No polling for an idle static window");
            state.status.apply(id, id, new StatusSpec.Entry("runrender:haste_gt", StatusSpec.EffectKind.HASTE,
                    6, 1, 1, 1, StatusSpec.StackRule.REFRESH, "", null, 0, null, null,
                    new StatModifiersSpec(0, 0, 0, 1, 0)), tick);
            settle.accept(tick + 4);
            test.assertValueEqual(30, state.sentHuds.get(id).cooldownTotalTicks(), "Haste halves a fixed cooldown");
            settle.accept(tick + 8);
            test.assertValueEqual(60, state.sentHuds.get(id).cooldownTotalTicks(), "First poll after haste expires");
            state.status.clearTarget(id);
            lookups[0] = 0;
            tick += 12;
            player.setHealth(20);
            test.assertTrue(EngineHudSync.selectSkill(state, player, SKILL), "Select dynamic quote");
            var initial = state.sentDocks.get(id);
            test.assertTrue(!EngineHudSync.dockNeedsPeriodicTick(initial, tick), "No timers, no control status");
            test.assertValueEqual(120.0, quote(initial).energyCost(), "Price initially exceeds the cap");
            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(
                    SKILL, EnginePayloads.InputAction.PRESS, 1));
            var rejected = state.sentHuds.get(id);
            test.assertValueEqual("skill.runrender.feedback.no_energy", rejected.feedbackKey(), "Press denied");
            state.status.apply(id, id, new StatusSpec.Entry("runrender:discount_gt", StatusSpec.EffectKind.MARK,
                    60, 1, 1, 1, StatusSpec.StackRule.REFRESH, ""), now);
            settle.accept(tick - 1);
            test.assertValueEqual(0, lookups[0], "No off-cadence polling");
            settle.accept(tick);
            test.assertValueEqual(118.0, quote(state.sentDocks.get(id)).energyCost(), "New caster stack at full energy");
            test.assertTrue(rejected == state.sentHuds.get(id), "Dock-only change must not clear or repeat feedback");
            test.assertValueEqual(1, lookups[0], "Single lookup for idle quote");

            player.setHealth(12);
            settle.accept(tick + 4);
            var updated = state.sentDocks.get(id);
            var hud = state.sentHuds.get(id);
            test.assertValueEqual(70.0, quote(updated).energyCost(), "HP drop makes cast affordable");
            test.assertValueEqual(24, quote(updated).cooldownTotalTicks(), "HP-dependent cooldown in dock");
            test.assertValueEqual(24, hud.cooldownTotalTicks(), "Selected HUD agrees with dock");
            settle.accept(tick + 8);
            test.assertTrue(updated == state.sentDocks.get(id) && hud == state.sentHuds.get(id),
                    "No new snapshots at constant HP and stacks");

            EngineHudSync.selectSkill(state, player, "runrender:zone_gt");
            EngineHudSync.syncHud(state, player, "skill.runrender.feedback.limit");
            var neighbor = state.sentHuds.get(id);
            player.setHealth(14);
            settle.accept(tick + 12);
            var other = quote(state.sentDocks.get(id));
            test.assertValueEqual(82.0, other.energyCost(), "Visible unselected price");
            test.assertValueEqual(28, other.cooldownTotalTicks(), "Visible unselected cooldown");
            test.assertTrue(neighbor == state.sentHuds.get(id), "Unselected changes are dock-only");
            test.assertValueEqual(state.energy.maxEnergy(), state.energy.current(id, now), "Quotes spend no energy");
            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(
                    SKILL, EnginePayloads.InputAction.PRESS, 2));
            test.assertValueEqual(1, state.activeStages.size(), "Affordable press starts a stage");
            test.assertValueEqual(state.energy.maxEnergy() - other.energyCost(), state.energy.current(id, now),
                    "Press spends the visible price");
            test.assertValueEqual(other.cooldownTotalTicks(), quote(state.sentDocks.get(id)).cooldownRemainingTicks(),
                    "Press starts the quoted cooldown");
        } finally {
            for (var stage : state.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }
}
