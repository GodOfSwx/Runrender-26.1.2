package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class TerminalInteractionGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:terminal_interaction_target"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::target);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:terminal_cancel_cleanup"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::cleanup);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:terminal_transition_cleanup"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::transitionCleanup);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_point_distance"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::pointDistance);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_swept_field"),
                () -> (Consumer<GameTestHelper>) test -> crossField(test, false));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_beam_field"),
                () -> (Consumer<GameTestHelper>) test -> crossField(test, true));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_interaction_views"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::interactionViews);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_pair_retirement"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::retirement);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_depth_guard"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::depthGuard);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_recast_guard"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::recastGuard);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_transition_capacity"),
                () -> (Consumer<GameTestHelper>) test -> failedTransition(test, true));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_transition_tether"),
                () -> (Consumer<GameTestHelper>) test -> failedTransition(test, false));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_fixed_single"),
                () -> (Consumer<GameTestHelper>) test -> fixedCapacity(test, "SINGLE", 1));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_fixed_fan"),
                () -> (Consumer<GameTestHelper>) test -> fixedCapacity(test, "FAN", 2));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_fixed_staggered_salvo"),
                () -> (Consumer<GameTestHelper>) test -> fixedCapacity(test, "STAGGERED_SALVO", 2));
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:stage_instant_exit"),
                () -> (Consumer<GameTestHelper>) TerminalInteractionGameTest::instantExit);
    }

    private static FakePlayer caster(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "TerminalGT"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 35, 0))));
        player.setYRot(0);
        player.setXRot(0);
        return player;
    }

    private static EngineServerState pair(GameTestHelper test, FakePlayer player, boolean movingOwnsRule,
                                          boolean self, String action, boolean route) {
        String rule = """
                {"relation":"ANY","target_tags":["pair"],"action":"%s","target_side":"%s","retrigger_ticks":3}
                """.formatted(action, self ? "SELF_STAGE" : "OTHER_STAGE");
        return pairWithRules(test, player, movingOwnsRule, rule, route);
    }

    private static EngineServerState pairWithRules(GameTestHelper test, FakePlayer player,
                                                   boolean movingOwnsRule, String rule, boolean route) {
        String arrived = """
                {"id":"arrived","motion":{"mode":"STATIONARY"},
                 "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5}}
                """;
        var moving = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:terminal","stages":[
                 {"id":"moving","stage_tags":["pair"],"interactions":[%s],
                  "motion":{"mode":"STRAIGHT","speed_per_tick":1,"max_range":1,"launch_forward_offset":0},
                  "transitions":%s},%s],"vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(movingOwnsRule ? rule : "", route ? "{\"on_expire\":\"arrived\"}" : "{}", arrived));
        var other = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:counterpart","stages":[
                 {"id":"field","stage_tags":["pair"],"interactions":[%s],
                  "motion":{"mode":"STATIONARY","cast_range":0},
                  "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5},
                  "transitions":{"on_expire":"arrived"}},%s],"vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(movingOwnsRule ? "" : rule, arrived));
        var st = new EngineServerState();
        long now = test.getLevel().getGameTime();
        test.assertTrue(StageRunner.launch(st, player, moving, 1.0, -1, now)
                && StageRunner.launch(st, player, other, 1.0, -1, now), "Both stages launched");
        test.assertValueEqual(2, st.activeStages.size(), "Two live stages");
        return st;
    }

    private static void target(GameTestHelper test) {
        var player = caster(test);
        long now = test.getLevel().getGameTime() + 1;
        for (String action : List.of("CANCEL", "REDIRECT", "REFLECT")) {
            for (boolean movingOwns : new boolean[] { true, false }) {
                for (boolean self : new boolean[] { false, true }) {
                    var st = pair(test, player, movingOwns, self, action, true);
                    var moving = st.activeStages.getFirst();
                    var other = st.activeStages.getLast();
                    boolean targetsMoving = movingOwns == self;
                    String label = action + " movingOwns=" + movingOwns + " self=" + self;
                    try {
                        StageRunner.stepAll(test.getLevel().getServer(), st, now);
                        var affected = targetsMoving ? moving : other;
                        if (action.equals("CANCEL")) {
                            test.assertTrue(affected.pendingCancel && !st.activeStages.contains(affected), label + " canceled");
                        } else {
                            test.assertValueEqual(1, affected.reflectionCount, label + " redirected once");
                        }
                        if (targetsMoving) {
                            test.assertValueEqual("moving", moving.stage().id(), label + " prevented expiry");
                        } else {
                            test.assertTrue(st.activeStages.contains(moving) && moving.stage().id().equals("arrived")
                                    && moving.stageStartTick == now && moving.context.spawnDepth() == 1,
                                    label + " must resolve the unchanged mover's expiry on this tick");
                        }
                    } finally {
                        VfxServerRuntime.stop(moving.vfxInstanceId);
                        VfxServerRuntime.stop(other.vfxInstanceId);
                    }
                }
            }
        }
        test.succeed();
    }

    private static void cleanup(GameTestHelper test) {
        var player = caster(test);
        long now = test.getLevel().getGameTime() + 1;
        for (boolean reverse : new boolean[] { false, true }) {
            var st = pair(test, player, true, false, "CANCEL", false);
            var mover = st.activeStages.getFirst();
            var field = st.activeStages.getLast();
            if (reverse) {
                Collections.reverse(st.activeStages);
                field.endTick = now; // It would take its own expiry route after being canceled.
            }
            try {
                StageRunner.stepAll(test.getLevel().getServer(), st, now);
                test.assertTrue(field.pendingCancel && field.stageIndex == 0, "Canceled stage must not take its own route");
                test.assertTrue(st.activeStages.isEmpty(), "No singleton is left behind, reverse=" + reverse);
                test.assertTrue(st.stageInteractions.isEmpty(), "No suppression left after terminal cancellation");
                test.assertTrue(!VfxServerRuntime.stop(field.vfxInstanceId), "Canceled VFX already stopped");
            } finally {
                VfxServerRuntime.stop(mover.vfxInstanceId);
                VfxServerRuntime.stop(field.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void transitionCleanup(GameTestHelper test) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        long now = test.getLevel().getGameTime() + 1;
        for (boolean movingOwns : new boolean[]{false, true}) {
            String side = movingOwns ? "OTHER_STAGE" : "SELF_STAGE";
            String transition = """
                    {"relation":"ANY","target_tags":["pair"],"action":"TRIGGER_TRANSITION",
                     "target_side":"%s","next_stage":"arrived","priority":100,"retrigger_ticks":3}
                    """.formatted(side);
            String cancel = """
                    {"relation":"ANY","target_tags":["pair"],"action":"CANCEL",
                     "target_side":"%s","priority":100,"retrigger_ticks":3}
                    """.formatted(side);
            for (boolean reverse : new boolean[]{false, true}) {
                for (String scenario : List.of("continue", "cancel", "singleton")) {
                    boolean canceled = scenario.equals("cancel");
                    boolean continuing = scenario.equals("continue");
                    var st = pairWithRules(test, player, movingOwns,
                            canceled ? transition + "," + cancel : transition, continuing);
                    var mover = st.activeStages.getFirst();
                    var field = st.activeStages.getLast();
                    if (reverse) Collections.reverse(st.activeStages);
                    String label = scenario + " movingOwns=" + movingOwns + " reverse=" + reverse;
                    try {
                        StageRunner.stepAll(server, st, now);
                        test.assertTrue(st.stageInteractions.isEmpty(), label + " cleared pair suppression");
                        test.assertTrue(st.activeStages.contains(mover) == continuing, label + " mover lifetime");
                        if (canceled) {
                            test.assertTrue(field.pendingCancel && field.stageIndex == 0 && st.activeStages.isEmpty(),
                                    label + " cancellation wins over a tied transition");
                            continue;
                        }
                        test.assertTrue(st.activeStages.contains(field) && field.stage().id().equals("arrived")
                                        && field.stageStartTick == now && field.pendingInteractionTransition == null,
                                label + " must consume the field transition on the terminal tick");
                        StageRunner.stepAll(server, st, now + 1);
                        test.assertTrue(field.stageStartTick == now && field.context.spawnDepth() == 1,
                                label + " must not replay the transition");
                    } finally {
                        VfxServerRuntime.stop(mover.vfxInstanceId);
                        VfxServerRuntime.stop(field.vfxInstanceId);
                    }
                }
            }
        }
        test.succeed();
    }

    private static void pointDistance(GameTestHelper test) {
        var a = new Vec3(29_000_000, 64, -29_000_000);
        var b = a.add(4, 0, 0);
        var midpoint = a.add(2, 0, 0);
        var above = midpoint.add(0, 3, 4);
        distanceBothWays(test, a, a, above, above, 29);
        distanceBothWays(test, a, b, midpoint, midpoint, 0);
        distanceBothWays(test, a, b, above, above, 25);
        distanceBothWays(test, b, a, b, b, 0);
        distanceBothWays(test, a, b, a.add(-2, 0, 0), a.add(-2, 0, 0), 4);
        distanceBothWays(test, a, b, b.add(2, 0, 0), b.add(2, 0, 0), 4);
        distanceBothWays(test, a, a.add(2, 4, 6), a.add(1, 2, 3), a.add(1, 2, 3), 0);
        distanceBothWays(test, a, b, midpoint.add(0, -1, 0), midpoint.add(0, 1, 0), 0);
        distanceBothWays(test, a, b, a.add(0, 0, 2), b.add(0, 0, 2), 4);
        test.succeed();
    }

    private static void distanceBothWays(GameTestHelper test, Vec3 a, Vec3 b, Vec3 c, Vec3 d, double expected) {
        test.assertValueEqual(expected, StageInteractionRunner.segmentToSegmentDistSq(
                a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, d.x, d.y, d.z), "AB to CD squared");
        test.assertValueEqual(expected, StageInteractionRunner.segmentToSegmentDistSq(
                c.x, c.y, c.z, d.x, d.y, d.z, a.x, a.y, a.z, b.x, b.y, b.z), "CD to AB squared");
    }

    private static void crossField(GameTestHelper test, boolean beam) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        long now = player.level().getGameTime();
        var origin = player.getEyePosition();
        var forward = new Vec3(0, 0, 1);
        String motion = beam ? """
                "motion":{"mode":"CASTER_ATTACHED","range":4,"hit_radius":0.3},
                "detector":{"shape":"RAY_CAPSULE"},
                "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5}
                """ : """
                "motion":{"mode":"STRAIGHT","speed_per_tick":4,"max_range":12,"launch_forward_offset":0,"hit_radius":0.3}
                """;
        var path = SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{"stage_tags":["path"],%s},"vfx":{"asset":"runrender:solaris_beam"}}
                """.formatted(motion), "test:path");
        var sensor = SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{
                 "motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                 "detector":{"shape":"POINT_SPHERE","radius":0.5},
                 "cadence":{"mode":"PERIODIC","duration_ticks":10,"interval_ticks":5},
                 "interactions":[{"relation":"SELF","target_tags":["path"],"action":"AMPLIFY","damage_multiplier":2}]},
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """, "test:sensor");
        for (boolean reverse : new boolean[]{true, false}) {
            for (double offset : new double[]{0.81, 0, 0.8}) {
                var st = new EngineServerState();
                String label = "beam=" + beam + " reverse=" + reverse + " offset=" + offset;
                try {
                    test.assertTrue(StageRunner.launch(st, player, path, 1, -1, now, origin, forward, null, null)
                                    && StageRunner.launch(st, player, sensor, 1, -1, now,
                                            origin.add(offset, 0, 2), forward, null, null), "Launch " + label);
                    var moving = st.activeStages.getFirst();
                    var field = st.activeStages.getLast();
                    if (reverse) Collections.reverse(st.activeStages);
                    StageRunner.stepAll(server, st, now + 1);
                    test.assertTrue(st.activeStages.size() == 2
                                    && Math.abs((beam ? moving.travelled : moving.posZ - moving.prevPosZ) - 4) < 1e-6
                                    && field.posZ == field.prevPosZ, "Four-block path past a fixed field " + label);
                    double expected = offset <= 0.8 ? 2 : 1;
                    test.assertValueEqual(expected, moving.context.damageMultiplier(), "Midpoint contact " + label);
                    test.assertValueEqual(1.0, field.context.damageMultiplier(), "Only the path is amplified");
                    StageRunner.stepAll(server, st, now + 2);
                    test.assertValueEqual(expected, moving.context.damageMultiplier(), "No duplicate trigger " + label);
                } finally {
                    for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
                }
            }
        }
        test.succeed();
    }

    private static void interactionViews(GameTestHelper test) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        long now = test.getLevel().getGameTime();
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:stage_views","stages":[
                  {"id":"bright","motion":{"mode":"STRAIGHT","launch_forward_offset":0},
                   "stage_tags":["Spark"],"effects":{"block_projectiles":true},
                   "interactions":[
                     {"relation":"SELF","target_tags":["spark","projectile"],"action":"AMPLIFY","damage_multiplier":10},
                     {"relation":"SELF","target_tags":["projectile"],"action":"AMPLIFY","damage_multiplier":0.5}],
                   "transitions":{"on_expire":"quiet"}},
                  {"id":"quiet","motion":{"mode":"STRAIGHT"},"stage_tags":["spark"],
                   "include_default_tags":false,"transitions":{"on_expire":"changed"}},
                  {"id":"changed","motion":{"mode":"STRAIGHT"},"stage_tags":["spark"],"include_default_tags":false,
                   "interactions":[{"relation":"SELF","target_tags":["spark","projectile"],"action":"AMPLIFY",
                                    "damage_multiplier":0.25}]}],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """);
        var st = new EngineServerState();
        try {
            test.assertTrue(StageRunner.launch(st, player, skill, 1, -1, now)
                    && StageRunner.launch(st, player, skill, 1, -1, now), "Launch overlapping same-owner stages");
            var a = st.activeStages.getFirst();
            var b = st.activeStages.getLast();
            StageRunner.stepAll(server, st, ++now);
            // Clamp(10) then halve gives 4; reversing equal-priority rules gives 5.
            test.assertValueEqual(4.0, a.context.damageMultiplier(), "Implicit projectile tag and authored order A");
            test.assertValueEqual(4.0, b.context.damageMultiplier(), "Implicit hostile block skipped for same owner B");
            var clone = new StageInstance(a, 999, player);
            test.assertTrue(StageRunner.switchToStage(st, a, player, a.stage().transitions().onExpire(), ++now),
                    "Same active ID switched into a stage with no rules or default tags");
            StageInteractionRunner.checkIncomingTerminalInteraction(st, a, now);
            test.assertTrue(st.stageInteractions.isEmpty(), "Neither the old tags nor old rules survived");
            test.assertTrue(StageRunner.switchToStage(st, a, player, a.stage().transitions().onExpire(), ++now),
                    "Changed rule set on same ID");
            StageInteractionRunner.checkIncomingTerminalInteraction(st, a, now);
            StageInteractionRunner.resolveStepInteractions(server, st, now, StageRunner.LOGGER);
            test.assertValueEqual(1.0, b.context.damageMultiplier(), "Only replacement rule ran, once");
            test.assertValueEqual(4.0, a.context.damageMultiplier(), "Default tags stayed disabled");
            VfxServerRuntime.stop(a.vfxInstanceId);
            st.activeStages.set(0, clone);
            StageInteractionRunner.resolveStepInteractions(server, st, ++now, StageRunner.LOGGER);
            test.assertValueEqual(4.0, b.context.damageMultiplier(), "Clone still uses original stage rules");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }

    private static void retirement(GameTestHelper test) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        var st = new EngineServerState();
        long now = test.getLevel().getGameTime();
        var early = field(2, false);
        var late = field(4, false);
        var switching = field(3, true);
        try {
            for (int i = 0; i < 64; i++) {
                var spec = i == 0 ? switching : i < 32 ? late : early;
                test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now), "Field launched");
            }
            var first = st.activeStages.getFirst();
            var second = st.activeStages.get(1);
            var last = st.activeStages.getLast();
            StageRunner.stepAll(server, st, now + 1);
            test.assertTrue(!st.stageInteractions.canInteract(first.activeId, last.activeId, now + 1),
                    "Overlapping fields suppress duplicate interactions");
            double damage = first.context.damageMultiplier();
            StageRunner.stepAll(server, st, now + 2);
            test.assertValueEqual(32, st.activeStages.size(), "Half the fields expired together");
            test.assertTrue(st.stageInteractions.canInteract(last.activeId, first.activeId, now + 2)
                    && !st.stageInteractions.canInteract(second.activeId, first.activeId, now + 2),
                    "Retire only pairs incident to expired IDs");
            test.assertValueEqual(damage, first.context.damageMultiplier(), "Survivors did not re-apply");
            StageRunner.stepAll(server, st, now + 3);
            test.assertTrue(first.stageIndex == 1 && first.context.damageMultiplier() > damage
                    && !st.stageInteractions.canInteract(first.activeId, second.activeId, now + 3),
                    "Same-ID transition re-enters and records fresh suppression in this tick");
            StageRunner.stepAll(server, st, now + 4);
            test.assertTrue(st.stageInteractions.isEmpty(), "Final cleanup retained no pairs");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }

    private static SkillSpec loopingStage(boolean byInteraction) {
        String action = byInteraction ? """
                "action":"TRIGGER_TRANSITION","next_stage":"live"
                """ : """
                "action":"AMPLIFY"
                """;
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:loop","recast":{"min_delay_ticks":0,"window_ticks":80},
                 "stages":[{"id":"live","motion":{"mode":"STATIONARY","cast_range":0},
                  "cadence":{"mode":"PERIODIC","duration_ticks":80,"interval_ticks":5},
                  "transitions":{"on_recast":"live"},
                  "interactions":[{"relation":"SELF","target_tags":["field"],%s}]}],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(action));
    }

    private static void depthGuard(GameTestHelper test) {
        var player = caster(test);
        var server = test.getLevel().getServer();
        var spec = loopingStage(true);
        long now = test.getLevel().getGameTime();
        for (boolean newerCast : new boolean[] {false, true}) {
            var st = new EngineServerState();
            try {
                test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now)
                        && StageRunner.launch(st, player, field(80, false), 1, -1, now), "Loop and field launched");
                var old = st.activeStages.getFirst();
                for (int i = 1; i <= StageContext.DEFAULT_MAX_SPAWN_DEPTH; i++) {
                    StageRunner.stepAll(server, st, now + i);
                    test.assertValueEqual(i, old.context.spawnDepth(), "Deferred interaction re-entered the same ID");
                }
                long denied = now + StageContext.DEFAULT_MAX_SPAWN_DEPTH + 1;
                test.assertValueEqual(old.activeId, st.recasts.peek(player.getUUID(), spec.id(), denied).activeId(),
                        "Old window still active before the depth guard");
                if (newerCast) {
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, denied), "A new cast owns the window");
                }
                long expected = newerCast ? st.activeStages.getLast().activeId : 0;
                StageRunner.stepAll(server, st, denied);
                test.assertTrue(!st.activeStages.contains(old) && !VfxServerRuntime.stop(old.vfxInstanceId),
                        "Depth guard removed old stage and VFX");
                long armed = st.recasts.peek(player.getUUID(), spec.id(), denied).activeId();
                test.assertTrue(st.stageInteractions.isEmpty() && armed == expected,
                        "Depth guard cleanup: pairsEmpty=" + st.stageInteractions.isEmpty()
                                + ", armed=" + armed + ", expected=" + expected);
            } finally {
                for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void recastGuard(GameTestHelper test) {
        var player = caster(test);
        var st = new EngineServerState();
        var spec = loopingStage(false);
        long now = test.getLevel().getGameTime();
        try {
            test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now)
                    && StageRunner.launch(st, player, field(80, false), 1, -1, now), "Recast and field launched");
            var loop = st.activeStages.getFirst();
            for (int i = 0; i < StageInstance.MAX_STAGE_TRANSITIONS_PER_TICK; i++) {
                test.assertTrue(StageRunner.executeRecast(st, player, spec, loop.activeId, spec.recast(), now),
                        "Same-tick recast within transition budget");
            }
            StageRunner.stepAll(test.getLevel().getServer(), st, now);
            test.assertTrue(!st.stageInteractions.isEmpty() && st.recasts.isArmed(player.getUUID(), spec.id(), now),
                    "Contact suppressed and window armed before final recast");
            test.assertTrue(!StageRunner.executeRecast(st, player, spec, loop.activeId, spec.recast(), now),
                    "Per-tick guard rejected the next recast");
            test.assertTrue(!st.activeStages.contains(loop) && !VfxServerRuntime.stop(loop.vfxInstanceId)
                    && !st.recasts.isArmed(player.getUUID(), spec.id(), now), "Ended recast and VFX");
            test.assertTrue(st.stageInteractions.isEmpty(), "No orphaned pair before the next tick");
        } finally {
            for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }

    private static SkillSpec transitionSpec(String destination) {
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:transition","recast":{"min_delay_ticks":0,"window_ticks":60},
                 "stages":[{"id":"live","motion":{"mode":"STATIONARY","cast_range":0},
                  "cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":5},
                  "transitions":{"on_recast":"next"},
                  "interactions":[{"relation":"SELF","target_tags":["field"],
                                   "action":"TRIGGER_TRANSITION","next_stage":"next"}]},
                  {"id":"next","cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":5},%s}],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(destination));
    }

    private static void instantExit(GameTestHelper test) {
        var player = caster(test);
        long now = test.getLevel().getGameTime();
        var spec = transitionSpec("""
                "motion":{"mode":"CASTER_ATTACHED","range":2.6,"horizontal_only":true},
                "detector":{"shape":"CONE_SWEEP","half_angle_deg":35,"vertical_tolerance":2}
                """);
        for (boolean newerCast : new boolean[]{true, false}) {
            var st = new EngineServerState();
            try {
                test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now)
                        && StageRunner.launch(st, player, field(80, false), 1, -1, now), "Stage and field launched");
                var old = st.activeStages.getFirst();
                test.assertValueEqual(old.activeId, st.recasts.peek(player.getUUID(), spec.id(), now).activeId(),
                        "Original stage owns a recast");
                if (newerCast) {
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now,
                            player.getEyePosition().add(8, 0, 0), new Vec3(0, 0, 1), null, null),
                            "A newer cast outside the interaction owns the window");
                }
                long expected = newerCast ? st.activeStages.getLast().activeId : 0;
                StageRunner.stepAll(test.getLevel().getServer(), st, now + 1);
                test.assertTrue(old.stageIndex == 1 && !st.activeStages.contains(old) && st.stageInteractions.isEmpty(),
                        "Deferred sweep completed immediately");
                test.assertTrue(VfxServerRuntime.stop(old.vfxInstanceId), "Completion preserved the visual tail");
                test.assertValueEqual(expected, st.recasts.peek(player.getUUID(), spec.id(), now + 1).activeId(),
                        "A completed transition must not own a stale recast or disarm its successor");
            } finally {
                for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void fixedCapacity(GameTestHelper test, String mode, int count) {
        var player = caster(test);
        long now = test.getLevel().getGameTime();
        for (int headroom : new int[]{4, 0, -1}) {
            boolean fits = headroom >= 0;
            for (boolean direct : new boolean[]{true, false}) {
                // Direct: a different skill occupies one server slot with the same motion.
                // Deferred: a newer cast of this skill occupies one caster slot.
                int limit = count + 1 + headroom;
                var spec = transitionSpec("""
                        "motion":{"mode":"STATIONARY"},"max_active_per_%s":%d,
                        "spawn_pattern":{"mode":"%s","count":%d,"stagger_interval_ticks":2}
                        """.formatted(direct ? "server" : "caster", limit, mode, count));
                var st = new EngineServerState();
                try {
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now)
                            && StageRunner.launch(st, player, field(80, false), 1, -1, now), "Stage and field launched");
                    var old = st.activeStages.getFirst();
                    boolean switched;
                    long newerId = 0;
                    if (direct) {
                        switched = StageRunner.executeRecast(st, player, spec, old.activeId, spec.recast(), now);
                    } else {
                        test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now,
                                player.getEyePosition().add(8, 0, 0), new Vec3(0, 0, 1), null, null),
                                "New cast outside the interaction");
                        newerId = st.activeStages.getLast().activeId;
                        StageRunner.stepAll(test.getLevel().getServer(), st, now + 1);
                        switched = st.activeStages.contains(old);
                    }
                    int others = direct ? 1 : 2;
                    int pending = fits && mode.equals("STAGGERED_SALVO") ? count - 1 : 0;
                    test.assertTrue(switched == fits && st.activeStages.contains(old) == fits && old.stageIndex == 1
                            && st.activeStages.size() == others + (fits ? count : 0) - pending
                            && st.pendingSalvos.size() == pending,
                            mode + " direct=" + direct + " limit=" + limit + " switched=" + switched
                                    + " active=" + st.activeStages.size() + " pending=" + st.pendingSalvos.size());
                    if (!fits) {
                        test.assertTrue(!VfxServerRuntime.stop(old.vfxInstanceId) && st.stageInteractions.isEmpty(),
                                "Denied before starting a partial pattern; old VFX and pairs retired");
                        test.assertValueEqual(newerId, st.recasts.peek(player.getUUID(), spec.id(), now + 1).activeId(),
                                "Only the newer cast may retain a recast");
                    } else if (pending > 0) {
                        StageRunner.stepAll(test.getLevel().getServer(), st, now + 3);
                        test.assertTrue(st.pendingSalvos.isEmpty() && st.activeStages.size() == others + count,
                                "Exact-fit salvo releases its delayed slot");
                    }
                } finally {
                    for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
                }
            }
        }
        test.succeed();
    }

    private static void failedTransition(GameTestHelper test, boolean capacity) {
        var player = caster(test);
        long now = test.getLevel().getGameTime();
        String destination = capacity ? """
                "motion":{"mode":"STATIONARY"},"max_active_per_caster":1,
                "spawn_pattern":{"mode":"FAN","count":"1 + charge_ratio"}
                """ : """
                "motion":{"mode":"LINKED_TETHER","cast_range":1,"hit_radius":0.1,"break_range":2},
                "detector":{"shape":"LINKED_TARGET","radius":1}
                """;
        var spec = transitionSpec(destination);
        // A full-charge two-slot fan exceeds its caster limit; the short tether aims into empty space.
        for (boolean direct : new boolean[]{true, false}) {
            for (boolean newerCast : new boolean[]{true, false}) {
                if (direct && newerCast) continue; // A press dispatches only the current recast owner.
                var st = new EngineServerState();
                try {
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now)
                            && StageRunner.launch(st, player, field(80, false), 1, -1, now), "Stage and field launched");
                    var old = st.activeStages.getFirst();
                    test.assertValueEqual(old.activeId, st.recasts.peek(player.getUUID(), spec.id(), now).activeId(),
                            "Window belongs to the original stage");
                    if (newerCast) {
                        test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now,
                                player.getEyePosition().add(8, 0, 0), new Vec3(0, 0, 1), null, null),
                                "New cast outside the interaction owns the same skill's window");
                    }
                    long expected = newerCast ? st.activeStages.getLast().activeId : 0;
                    if (direct) {
                        test.assertTrue(!StageRunner.executeRecast(st, player, spec, old.activeId, spec.recast(), now),
                                "Failed recast without a burst or displacement still rejects");
                    } else {
                        StageRunner.stepAll(test.getLevel().getServer(), st, now + 1);
                    }
                    test.assertTrue(old.stageIndex == 1 && !st.activeStages.contains(old)
                            && !VfxServerRuntime.stop(old.vfxInstanceId), "Failed destination retired the old stage and VFX");
                    test.assertTrue(st.stageInteractions.isEmpty() && st.pendingSalvos.isEmpty()
                            && st.activeStages.size() == (newerCast ? 2 : 1), "No extra slots or orphaned suppression");
                    test.assertValueEqual(expected, st.recasts.peek(player.getUUID(), spec.id(), now + 1).activeId(),
                            "Only live casts own recasts, direct=" + direct + ", newer=" + newerCast);
                } finally {
                    for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
                }
            }
        }
        test.succeed();
    }

    private static SkillSpec field(int duration, boolean transition) {
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:field_%d","stages":[
                 {"id":"live","max_active_per_server":64,"stage_tags":["field"],
                  "motion":{"mode":"STATIONARY","cast_range":0},
                  "cadence":{"mode":"PERIODIC","duration_ticks":%d,"interval_ticks":1},
                  "interactions":[{"relation":"SELF","action":"AMPLIFY","damage_multiplier":1.005,
                                   "target_tags":["field"]}],"transitions":%s},
                 {"id":"next","stage_tags":["field"],"motion":{"mode":"STATIONARY"},
                  "cadence":{"mode":"PERIODIC","duration_ticks":2,"interval_ticks":1}}],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(duration, duration, transition ? "{\"on_expire\":\"next\"}" : "{}"));
    }
}
