package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.network.VfxPayloads;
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
public final class ChargeVfxGameTest {
    private static final String SKILL = "runrender:charge_vfx_gt";

    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:charge_vfx_expiry"),
                () -> (Consumer<GameTestHelper>) ChargeVfxGameTest::expiry);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:charge_vfx_pruned"),
                () -> (Consumer<GameTestHelper>) ChargeVfxGameTest::pruned);
    }

    // Move only the test entry's deadline, not the shared world clock. Inspect the actual
    // late-join payload without adding a production API that exposes mutable server state.
    static VfxPayloads.Start snapshot(long id) {
        return snapshot(id, null);
    }

    private static VfxPayloads.Start snapshot(long id, Long deadline) {
        try {
            var lookup = VfxServerRuntime.class.getDeclaredMethod("findEntry", long.class);
            lookup.setAccessible(true);
            var entry = lookup.invoke(null, id);
            if (entry == null) return null;
            if (deadline != null) {
                var field = entry.getClass().getDeclaredField("expiresAtGameTime");
                field.setAccessible(true);
                field.setLong(entry, deadline);
            }
            var payload = entry.getClass().getDeclaredMethod("toStartPayload");
            payload.setAccessible(true);
            return (VfxPayloads.Start) payload.invoke(entry);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Unable to inspect the isolated charge playback", e);
        }
    }

    private static FakePlayer caster(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var owner = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "ChargeVfxGT"));
        owner.connection.markClientLoaded();
        owner.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 55, 0))));
        owner.setYRot(0);
        owner.setXRot(0);
        return owner;
    }

    private static long press(GameTestHelper test, EngineServerState st, FakePlayer owner) {
        CastCoordinator.handleInput(st, owner, new EnginePayloads.SkillInput(SKILL, EnginePayloads.InputAction.PRESS, 17));
        var hold = st.charges.held(owner.getUUID());
        test.assertTrue(hold != null && hold.vfxInstanceId() > 0L, "Press creates a finite manual hold");
        return hold.vfxInstanceId();
    }

    private static VfxPayloads.Start release(GameTestHelper test, EngineServerState st, FakePlayer owner) {
        var input = new EnginePayloads.SkillInput(SKILL, EnginePayloads.InputAction.RELEASE, 17);
        CastCoordinator.handleInput(st, owner, input);
        CastCoordinator.handleInput(st, owner, input);
        test.assertTrue(st.charges.held(owner.getUUID()) == null && st.activeStages.size() == 1,
                "Duplicate release cannot launch another stage");
        long id = st.activeStages.getFirst().vfxInstanceId;
        var payload = snapshot(id, null);
        test.assertTrue(payload != null && payload.expiresAtGameTime() > test.getLevel().getGameTime()
                && payload.expiresAtGameTime() < Long.MAX_VALUE, "Release must use a live, finite playback");
        test.assertTrue(payload.anchorEntityId() == owner.getId() && payload.history().size() == 2
                && payload.history().getFirst().action() == VfxPayloads.ControlAction.SET_PARAM
                && payload.history().getFirst().textArg().equals("scale")
                && payload.history().getLast().action() == VfxPayloads.ControlAction.SIGNAL
                && payload.history().getLast().textArg().equals("release"),
                "Charge parameter and release signal reach the owner's playback exactly once, in order");
        return payload;
    }

    private static void expiry(GameTestHelper test) {
        var owner = caster(test);
        long now = test.getLevel().getGameTime();
        for (String mode : new String[] { "live", "exact", "short", "foreign", "cancel" }) {
            var st = new EngineServerState();
            long id = press(test, st, owner);
            try {
                long originalDeadline = snapshot(id, null).expiresAtGameTime();
                if (mode.equals("exact") || mode.equals("cancel")) snapshot(id, now);
                if (mode.equals("short")) snapshot(id, now + 1);
                if (mode.equals("foreign")) {
                    VfxServerRuntime.stop(id);
                    var other = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "OtherVfxGT"));
                    id = VfxServerRuntime.start(Identifier.parse("runrender:void_orb_drop"), VfxAnchor.entityEyes(other));
                    st.charges.forceClearHold(owner.getUUID());
                    st.charges.press(owner.getUUID(), SKILL, SkillCatalog.get(SKILL), id, now, 17);
                }
                if (mode.equals("cancel")) {
                    CastCoordinator.handleInput(st, owner, new EnginePayloads.SkillInput(SKILL, EnginePayloads.InputAction.CANCEL, 17));
                    test.assertTrue(st.charges.held(owner.getUUID()) == null && st.activeStages.isEmpty()
                            && snapshot(id, null) == null, "Cancel cleans up and never restarts VFX");
                    continue;
                }
                var result = release(test, st, owner);
                switch (mode) {
                    case "live" -> test.assertTrue(result.instanceId() == id && result.expiresAtGameTime() == originalDeadline,
                            "A live playback keeps its ID and longer lifetime");
                    case "exact" -> test.assertTrue(result.instanceId() != id && snapshot(id, null) == null,
                            "At the exact deadline, retire the old instance before launching");
                    case "short" -> test.assertTrue(result.instanceId() == id && result.expiresAtGameTime() >= now + 12,
                            "A live playback with insufficient time is extended for the flight");
                    case "foreign" -> test.assertTrue(result.instanceId() != id && snapshot(id, null).history().isEmpty(),
                            "Another owner's playback is neither signaled nor stopped");
                }
            } finally {
                VfxServerRuntime.stop(id);
                for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void pruned(GameTestHelper test) {
        var owner = caster(test);
        var st = new EngineServerState();
        long id = press(test, st, owner);
        snapshot(id, test.getLevel().getGameTime());
        test.runAfterDelay(6, () -> {
            try {
                test.assertTrue(snapshot(id, null) == null, "Server tick pruned the expired entry");
                CastCoordinator.stepHeldCharges(test.getLevel().getServer(), st);
                test.assertTrue(st.charges.held(owner.getUUID()) != null, "Manual hold survives its charge maximum");
                test.assertTrue(release(test, st, owner).instanceId() != id, "Pruned ID replaced at release");
            } finally {
                VfxServerRuntime.stop(id);
                for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
            test.succeed();
        });
    }
}
