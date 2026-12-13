package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads;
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
public final class CasterEchoGameTest {
    // Concurrent fixtures extend past their template bounds at the default floor height.
    private static final int ECHO_Y = 155;
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:caster_echo_support"),
                () -> (Consumer<GameTestHelper>) CasterEchoGameTest::support);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:caster_echo_strike"),
                () -> (Consumer<GameTestHelper>) CasterEchoGameTest::strike);
    }

    private static FakePlayer caster(GameTestHelper test, String name) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        for (int x = -1; x <= 5; x++) for (int z = -1; z <= 5; z++) test.setBlock(new BlockPos(x, ECHO_Y - 1, z), Blocks.STONE);
        var p = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), name));
        p.connection.markClientLoaded();
        p.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, ECHO_Y, 2))));
        return p;
    }

    private static CasterEchoBody cast(GameTestHelper test, FakePlayer owner, String skill) {
        EngineServerRuntime.handleInput(owner, new EnginePayloads.SkillInput(
                "runrender:" + skill, EnginePayloads.InputAction.PRESS, 0));
        var state = EngineServerRuntime.state(test.getLevel().getServer());
        var body = state.casterEchoes.bodyFor(owner.getUUID());
        test.assertTrue(body != null && test.getLevel().getEntity(body.getUUID()) == body, "Echo is a physical tracked entity");
        test.assertTrue(!body.getUUID().equals(owner.getUUID()) && !body.shouldBeSaved(), "Distinct ephemeral entity");
        test.assertTrue(!SkillAimQueries.canTarget(owner, body), "Echo is excluded from skill targets");
        state.casterEchoes.onCast(owner, SkillCatalog.get("runrender:" + skill), owner.level().getGameTime());
        test.assertTrue(body == state.casterEchoes.bodyFor(owner.getUUID()), "One active echo; recast does not refresh or replace");
        return body;
    }

    private static void support(GameTestHelper test) {
        var p = caster(test, "EchoSupport");
        p.setHealth(8);
        var body = cast(test, p, "echo_support_gt");
        var origin = body.position();
        test.runAfterDelay(7, () -> {
            test.assertTrue(p.getHealth() == 10, "One configured heal applied to owner");
            test.assertTrue(!body.isRemoved() && body.position().distanceToSqr(origin) < 1e-6, "Stationary visible proxy");
        });
        test.runAfterDelay(14, () -> {
            test.assertTrue(p.getHealth() == 12 && body.isRemoved(), "Action cap ends echo after two heals");
            test.succeed();
        });
    }

    private static void strike(GameTestHelper test) {
        var p = caster(test, "EchoStriker");
        var body = cast(test, p, "echo_strike_gt");
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 2, ECHO_Y, 4);
        cow.setNoGravity(true);
        cow.hurtServer(test.getLevel(), test.getLevel().damageSources().playerAttack(p), 1.0f);
        float afterMelee = cow.getHealth();
        test.runAfterDelay(14, () -> {
            test.assertTrue(cow.getHealth() == afterMelee - 2, "One delayed strike, after vanilla damage immunity");
            test.assertTrue(!body.isRemoved(), "One of two allowed actions used");
        });
        float[] afterSecondMelee = new float[1];
        test.runAfterDelay(26, () -> {
            test.assertTrue(cow.getHealth() == afterMelee - 2, "Echo strike cannot schedule another strike");
            cow.hurtServer(test.getLevel(), test.getLevel().damageSources().playerAttack(p), 1.0f);
            afterSecondMelee[0] = cow.getHealth();
            test.assertTrue(afterSecondMelee[0] < afterMelee - 2, "Second owner hit lands");
            cow.setDeltaMovement(Vec3.ZERO);
            // Keep the cow in its arena; moving it sideways can enter another concurrent test.
            p.setPos(p.position().add(0, 16, 0));
        });
        test.runAfterDelay(41, () -> {
            test.assertTrue(!body.isRemoved(), "No action consumed for an ineligible target");
            test.assertTrue(cow.getHealth() == afterSecondMelee[0], "Delayed strike revalidates range");
        });
        test.runAfterDelay(52, () -> {
            var st = EngineServerRuntime.state(test.getLevel().getServer());
            test.assertTrue(body.isRemoved() && st.casterEchoes.bodyFor(p.getUUID()) == null, "Expired idle echo removed");
            test.succeed();
        });
    }
}
