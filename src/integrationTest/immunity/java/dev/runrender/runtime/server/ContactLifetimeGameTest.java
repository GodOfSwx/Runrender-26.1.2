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
public final class ContactLifetimeGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:direct_hit_radius"),
                () -> (Consumer<GameTestHelper>) ContactLifetimeGameTest::directHitRadius);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:repeat_beam_expiry"),
                () -> (Consumer<GameTestHelper>) ContactLifetimeGameTest::repeatBeamExpiry);
    }

    private static FakePlayer caster(GameTestHelper test, int y) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var caster = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "ContactGT"));
        caster.connection.markClientLoaded();
        caster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, y, 0))));
        caster.setYRot(0);
        caster.setXRot(0);
        return caster;
    }

    private static void directHitRadius(GameTestHelper test) {
        var caster = caster(test, 176);
        for (double radius : new double[]{0.5, 1, 2}) checkFlight(test, caster, radius, 0, false);
        checkFlight(test, caster, 4, 0, true);
        checkFlight(test, caster, 2, 0.25, false); // Real splash still uses hitPos and its own radius.
        test.succeed();
    }

    private static void checkFlight(GameTestHelper test, FakePlayer caster, double contact, double splash, boolean chain) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:wide_contact","stage":{
                 "motion":{"mode":"STRAIGHT","speed_per_tick":8,"max_range":12,"hit_radius":%s,"launch_forward_offset":0},
                 "detector":{"shape":"POINT_SPHERE","radius":%s,
                             "chain":{"range":1,"damage_multiplier":0.5,"max_hops":%d}},
                 "effects":{"damage":3,"direct_hit_bonus":1}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(contact, splash, chain ? 1 : 0));
        var level = test.getLevel();
        var st = new EngineServerState();
        long now = level.getGameTime();
        var victim = test.spawnWithNoFreeWill(EntityType.COW, 0, 176, 6);
        var neighbor = test.spawnWithNoFreeWill(EntityType.COW, 0, 176, 7);
        Vec3 origin = caster.getEyePosition();
        Vec3 aim = new Vec3(0, 0, 1);
        victim.setPos(origin.add(0, -0.6, 6));
        neighbor.setPos(origin.add(0, -0.6, 7.25));
        long vfx = -1;
        try {
            double front = victim.getBoundingBox().minZ;
            float hp = victim.getHealth();
            float other = neighbor.getHealth();
            test.assertTrue(StageRunner.launch(st, caster, skill, 1, -1, now, origin, aim, null, null),
                    "Direct-hit flight admitted");
            var flight = st.activeStages.getFirst();
            vfx = flight.vfxInstanceId;
            StageRunner.stepAll(level.getServer(), st, now + 1);
            var contactPos = new Vec3(flight.posX, flight.posY, flight.posZ);
            test.assertTrue(st.activeStages.isEmpty() && flight.probeHit.entityId == victim.getId()
                            && Math.abs(front - contactPos.z - contact) < 1e-5,
                    "Actual inflated contact at hit_radius=" + contact + " id=" + flight.probeHit.entityId
                            + " expected=" + victim.getId() + " gap=" + (front - contactPos.z));
            test.assertValueEqual(splash == 0 ? hp - 4 : hp, victim.getHealth(), "Direct bonus at hit_radius=" + contact);
            test.assertValueEqual(chain ? other - 2 : other, neighbor.getHealth(), "Only an explicit chain can hit a neighbor");
            if (splash == 0 && !chain) {
                flight.context = flight.context.advance(neighbor.getUUID(), true);
                StageDetectorRunner.resolveImpact(st, level, caster.getUUID(), caster, skill, flight.stage(), 1,
                        contactPos, aim, neighbor.getId(), flight, StageRunner.LOGGER);
                test.assertValueEqual(other, neighbor.getHealth(), "Revalidation honors trigger-target exclusion");
            }
        } finally {
            VfxServerRuntime.stop(vfx);
            victim.discard();
            neighbor.discard();
        }
    }

    private static void repeatBeamExpiry(GameTestHelper test) {
        var caster = caster(test, 185);
        checkBeam(test, caster, 3, 0, false);
        checkBeam(test, caster, 3, 45, false); // Also crosses the age-40 keepalive.
        checkBeam(test, caster, 0, 0, false);
        checkBeam(test, caster, 0, 0, true);
        checkBeam(test, caster, 3, 0, true);
        test.succeed();
    }

    private static void checkBeam(GameTestHelper test, FakePlayer caster, int repeat, int delay, boolean periodic) {
        String cadence = periodic ? """
                {"mode":"PERIODIC","duration_ticks":20,"interval_ticks":4}
                """ : delay == 0 ? """
                {"mode":"INSTANT_CONTACT"}
                """ : """
                {"mode":"DELAYED_CONTACT","delay_ticks":%d}
                """.formatted(delay);
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:repeat_contact","stage":{
                 "motion":{"mode":"CASTER_ATTACHED","range":8,"hit_radius":0.5},
                 "detector":{"shape":"RAY_CAPSULE"},"cadence":%s},
                 "sustain":{"mode":"CHANNEL","repeat_interval_ticks":%d},
                 "vfx":{"asset":"runrender:solaris_beam","tail_seconds":0.5}}
                """.formatted(cadence, repeat));
        var st = new EngineServerState();
        var level = test.getLevel();
        long now = level.getGameTime();
        long session = 17L;
        test.assertTrue(StageRunner.launchStage(st, caster, skill, 0, 1, -1, session, false, now),
                "Launch through the same entry point as a sustain repeat");
        long vfx = st.activeStages.getFirst().vfxInstanceId;
        try {
            var initial = ChargeVfxGameTest.snapshot(vfx);
            test.assertTrue(initial != null && initial.expiresAtGameTime() == now + skill.entryStage().cadence().totalTicks() + 10,
                    "Initial deadline includes the authored tail");
            StageRunner.stepAll(level.getServer(), st, now);
            if (delay > 0) {
                StageRunner.stepAll(level.getServer(), st, now + 40);
                test.assertTrue(st.activeStages.size() == 1, "Delayed beam is not prematurely retired");
                StageRunner.stepAll(level.getServer(), st, now + delay);
            }
            var current = ChargeVfxGameTest.snapshot(vfx);
            if (repeat > 0 && !periodic) {
                test.assertTrue(st.activeStages.isEmpty() && current != null
                                && current.expiresAtGameTime() == initial.expiresAtGameTime(),
                        "An independent shot keeps its own tail, not the eight-second session keepalive");
            } else {
                test.assertTrue(st.activeStages.size() == 1 && current != null && current.expiresAtGameTime() >= now + 160,
                        "Continuous or periodic beam retains its session keepalive");
                StageRunner.stopSustainedStages(st, caster.getUUID(), session);
                test.assertTrue(st.activeStages.isEmpty() && ChargeVfxGameTest.snapshot(vfx) == null,
                        "Session stop still owns and removes the attached beam");
            }
        } finally {
            VfxServerRuntime.stop(vfx);
        }
    }
}
