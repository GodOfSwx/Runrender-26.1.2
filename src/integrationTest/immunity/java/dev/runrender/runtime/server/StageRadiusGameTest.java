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

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class StageRadiusGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stationary_contact_radius"),
                () -> (Consumer<GameTestHelper>) test -> contactRadius(test, false));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:orbit_contact_radius"),
                () -> (Consumer<GameTestHelper>) test -> contactRadius(test, true));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:burst_radius_expire"),
                () -> (Consumer<GameTestHelper>) test -> burstRadius(test, false));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:burst_radius_recast"),
                () -> (Consumer<GameTestHelper>) test -> burstRadius(test, true));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:ordered_radial_targets"),
                () -> (Consumer<GameTestHelper>) StageRadiusGameTest::orderedRadialTargets);
    }

    private static FakePlayer caster(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RadiusGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 35, 0))));
        player.setYRot(0);
        player.setXRot(0);
        return player;
    }

    private static void contactRadius(GameTestHelper test, boolean orbit) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        long now = player.level().getGameTime();
        String stationary = """
                {"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}}
                """;
        String motion = orbit ? """
                {"mode":"ORBIT","anchor":"FIXED_POINT","angular_speed_deg_per_sec":0,"hit_radius":0.75}
                """ : stationary;
        var peer = SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{"stage_tags":["peer"],"motion":%s,
                 "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(stationary), "test:peer");
        String stage = """
                {"id":"active","motion":%s,"detector":{"shape":"POINT_SPHERE","radius":%s},
                 "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5},
                 "interactions":[{"relation":"SELF","target_tags":["peer"],"action":"AMPLIFY","damage_multiplier":2}]}
                """;
        record Sample(String json, double launch, double transition) {}
        for (var sample : List.of(new Sample("5", 5, 5), new Sample("\"caster.hp / 4\"", 5, 3),
                new Sample("\"caster.hp / 200\"", 0.1, 0.1))) {
            var skill = SkillJsonReader.parseSkill("""
                    {"schema_version":2,"stages":[
                     {"id":"start","motion":%s,"transitions":{"on_expire":"active"},
                      "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5}},%s],
                     "vfx":{"asset":"runrender:void_orb_drop"}}
                    """.formatted(stationary, stage.formatted(motion, sample.json())), "test:contact");
            for (boolean transition : new boolean[]{false, true}) {
                for (double excess : new double[]{0, 0.01}) {
                    var st = new EngineServerState();
                    String label = "orbit=" + orbit + " radius=" + sample.json() + " transition=" + transition + " gap=" + excess;
                    try {
                        player.setHealth(20);
                        test.assertTrue(StageRunner.launchStage(st, player, skill, transition ? 0 : 1,
                                1, -1, 0, false, now), "Launch " + label);
                        StageInstance sensor = st.activeStages.getFirst();
                        if (transition) {
                            player.setHealth(12);
                            test.assertTrue(StageRunner.switchToStage(st, sensor, player, sensor.stage().transitions().onExpire(),
                                    now), "Transition " + label);
                            sensor.context = sensor.context.withMultiplied(1, 1, 2);
                        }
                        double expected = transition ? sample.transition() : sample.launch();
                        test.assertValueEqual(expected, sensor.resolvedDetectorRadius, "Entry radius " + label);
                        player.setHealth(8); // Contact uses the stage snapshot, not the caster's later health.
                        double reach = Math.max(orbit ? 0.75 : 0.5, expected) * (transition ? 2 : 1);
                        var center = new Vec3(sensor.posX + reach + 0.5 + excess, sensor.posY, sensor.posZ);
                        test.assertTrue(StageRunner.launch(st, player, peer, 1, -1, now, center,
                                new Vec3(0, 0, 1), null, null), "Peer " + label);
                        var other = st.activeStages.getLast();
                        StageRunner.stepAll(server, st, now + 1);
                        test.assertValueEqual(excess == 0 ? 2.0 : 1.0, other.context.damageMultiplier(),
                                "Resolved radius, floor and multiplier exactly once: " + label);
                    } finally {
                        for (var live : st.activeStages) VfxServerRuntime.stop(live.vfxInstanceId);
                    }
                }
            }
        }
        test.succeed();
    }

    private static void orderedRadialTargets(GameTestHelper test) {
        var player = caster(test);
        var level = test.getLevel();
        long now = level.getGameTime();
        var origin = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 154, 1)));
        var aim = new Vec3(0, 0, 1);
        for (String mode : List.of("POINT_SPHERE", "CYLINDER", "impact")) {
            var st = new EngineServerState();
            var skill = SkillJsonReader.parseSkill("""
                    {"schema_version":2,"id":"test:ordered_radial","stage":{
                     "motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                     "detector":{"shape":"%s","radius":2,"max_targets":1,"radial_falloff":false},
                     "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5},
                     "effects":{"damage":2,"direct_hit_bonus":1}},
                     "vfx":{"asset":"runrender:void_orb_drop"}}
                    """.formatted(mode.equals("impact") ? "POINT_SPHERE" : mode));
            var first = test.spawnWithNoFreeWill(EntityType.COW, 1, 154, 1);
            var second = test.spawnWithNoFreeWill(EntityType.COW, 1, 154, 1);
            var winner = first.getId() < second.getId() ? first : second;
            var loser = winner == first ? second : first;
            try {
                // Test fallback against deliberately misaligned indices, independently of world query order.
                test.assertTrue(StageDetectorRunner.findOrderedTarget(List.of(loser, winner), 0, winner.getId()) == winner,
                        "Wrong ID at selected index must fall back to ID lookup");
                test.assertTrue(StageDetectorRunner.findOrderedTarget(List.of(winner, loser), 2, winner.getId()) == winner,
                        "Out-of-range index must fall back to ID lookup");
                test.assertTrue(StageDetectorRunner.findOrderedTarget(List.of(loser), 0, winner.getId()) == null,
                        "Missing ID must not hit another entity");

                test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now, origin, aim, null, null),
                        "Launch " + mode);
                var inst = st.activeStages.getFirst();
                var center = new Vec3(inst.posX, inst.posY, inst.posZ);
                first.setPos(center.add(0, 0, 1));
                second.setPos(center.add(0, 0, 1));
                float hp = winner.getHealth();
                float loserHp = loser.getHealth();
                // Invoke the gameplay detector with an outer borrow, as nested hit handlers can do.
                var outer = st.acquireDetectorScratch();
                try {
                    outer.indices[0] = 321;
                    if (mode.equals("impact")) {
                        StageDetectorRunner.resolveImpact(st, level, player.getUUID(), player, skill, inst.stage(), 1,
                                center, aim, winner.getId(), inst, StageRunner.LOGGER);
                    } else {
                        StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, player, now, true, StageRunner.LOGGER);
                    }
                    test.assertValueEqual(321, outer.indices[0], "Nested detector keeps caller's scratch: " + mode);
                } finally {
                    st.releaseDetectorScratch();
                }
                test.assertValueEqual(hp - (mode.equals("impact") ? 3 : 2), winner.getHealth(),
                        "Smallest entity ID wins the distance tie: " + mode);
                test.assertValueEqual(loserHp, loser.getHealth(), "Target cap still limits tied hits: " + mode);
            } finally {
                first.discard();
                second.discard();
                for (var inst : st.activeStages) VfxServerRuntime.stop(inst.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void burstRadius(GameTestHelper test, boolean recast) {
        var player = caster(test);
        var st = new EngineServerState();
        long now = player.level().getGameTime();
        var spec = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:burst","recast":{"min_delay_ticks":0,"window_ticks":5},
                 "stage":{"motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                   "detector":{"shape":"POINT_SPHERE","radius":2,"radial_falloff":false},
                   "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5},
                   "effects":{"end_pop_damage":2,"recast_damage":2}},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var origin = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 66, 1)));
        test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now, origin,
                new Vec3(0, 0, 1), null, null), "Launch stationary burst");
        var field = st.activeStages.getFirst();
        var center = new Vec3(field.posX, field.posY + 0.5, field.posZ);
        var inside = test.spawnWithNoFreeWill(EntityType.COW, 1, 68, 1);
        var tangent = test.spawnWithNoFreeWill(EntityType.COW, 1, 68, 2);
        var corner = test.spawnWithNoFreeWill(EntityType.COW, 2, 68, 2);
        try {
            inside.setPos(center.add(0, 1.75, 0));
            tangent.setPos(center.add(0, 2, 0));
            corner.setPos(center.add(1.9, 1.75, 0));
            float hp = inside.getHealth();
            if (recast) {
                test.assertTrue(StageRunner.executeRecast(st, player, spec, field.activeId, spec.recast(), now),
                        "Recast burst");
            } else {
                StageRunner.stepAll(test.getLevel().getServer(), st, field.endTick);
            }
            test.assertValueEqual(hp - 2, inside.getHealth(), "Upper cap lies inside the actual burst sphere");
            test.assertValueEqual(hp - 2, tangent.getHealth(), "Exact upper contact is inclusive");
            test.assertValueEqual(hp, corner.getHealth(), "AABB corner is outside the sphere");
        } finally {
            inside.discard();
            tangent.discard();
            corner.discard();
            VfxServerRuntime.stop(field.vfxInstanceId);
        }
        test.succeed();
    }
}
