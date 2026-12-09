package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

@EventBusSubscriber(modid = "runrender")
public final class DamageImmunityGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:damage_immunity"),
                () -> (Consumer<GameTestHelper>) DamageImmunityGameTest::check);
    }

    private static void check(GameTestHelper test) {
        var level = test.getLevel();
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "ImmunityTest"));
        player.setInvulnerable(false);
        player.connection.markClientLoaded();
        var mob = EntityType.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        var melee = level.damageSources().mobAttack(mob);
        var fall = level.damageSources().fall();
        var skill = SkillCatalog.get("runrender:immunity_test");
        test.assertTrue(skill != null && EngineServerRuntime.selectSkill(player, skill.id()), "test skill selected");
        test.assertTrue(EngineServerRuntime.castDirect(player, skill, 0), "cast succeeds");
        player.setHealth(5);
        player.hurtServer(level, level.damageSources().genericKill(), 1);
        test.assertValueEqual(player.getHealth(), 4f, "damage tagged to bypass immunity");
        player.invulnerableTime = 0;
        player.setHealth(5);
        var motionBeforeBlock = mob.getDeltaMovement();
        test.assertTrue(!player.hurtServer(level, melee, 3) && player.getHealth() == 5, "melee canceled on cast");
        test.assertTrue(motionBeforeBlock.equals(mob.getDeltaMovement()), "players-only counter excludes zombie attacker");
        // The dodge must not consume the shield. Fall passes the dodge and triggers the passive.
        player.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(1);
        player.setAbsorptionAmount(1);
        test.assertTrue(player.getAbsorptionAmount() == 1, "player starts with one absorption point");
        double beforeShield = EngineServerRuntime.currentEnergy(player.getUUID(), level.getGameTime());
        player.hurtServer(level, fall, 3);
        test.assertValueEqual(player.getHealth(), 5f, "health after passive");
        test.assertValueEqual(player.getAbsorptionAmount(), 1f, "absorption after passive");
        test.assertValueEqual(EngineServerRuntime.currentEnergy(player.getUUID(), level.getGameTime()), beforeShield,
                "selected free shield takes precedence over Aegis");
        player.invulnerableTime = 0;
        player.setHealth(12); // Above both thresholds, isolate the damage that passed the cast window.
        player.hurtServer(level, fall, 3);
        test.assertTrue(player.getHealth() == 10 && player.getAbsorptionAmount() == 0, "second fall deals damage");
        test.runAfterDelay(6, () -> {
            test.assertTrue(!EngineServerRuntime.castDirect(player, skill, 0), "cast still on cooldown");
            player.invulnerableTime = 0;
            player.hurtServer(level, melee, 1);
            test.assertTrue(player.getHealth() == 9, "melee deals damage at the exclusive end of the window");
            player.setHealth(5);
            player.invulnerableTime = 0;
            long now = level.getGameTime();
            double energy = EngineServerRuntime.currentEnergy(player.getUUID(), now);
            player.hurtServer(level, fall, 2);
            test.assertValueEqual(player.getHealth(), 5f, "unselected Aegis blocks while selected shield cools down");
            test.assertValueEqual(EngineServerRuntime.currentEnergy(player.getUUID(), now), energy - 3.0,
                    "Aegis charges energy per point of damage");
            player.invulnerableTime = 0;
            player.hurtServer(level, melee, 2);
            test.assertValueEqual(player.getHealth(), 5f, "Aegis follow-up window");
            test.assertValueEqual(EngineServerRuntime.currentEnergy(player.getUUID(), now), energy - 6.0,
                    "follow-up charges once");
            test.succeed();
        });
    }
}
