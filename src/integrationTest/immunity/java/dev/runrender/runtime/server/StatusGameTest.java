package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.runtime.network.EnginePayloads;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.registries.RegisterEvent;

@EventBusSubscriber(modid = "runrender")
public final class StatusGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        register(event, "stage_recast", StatusGameTest::stageRecast);
        register(event, "dimension_recast", StatusGameTest::dimensionRecast);
        register(event, "expiry_recast", StatusGameTest::expiryRecast);
        register(event, "impulse_recast", StatusGameTest::impulseRecast);
        register(event, "instant_recast", StatusGameTest::instantRecast);
        register(event, "instant_recast_miss", StatusGameTest::instantRecastMiss);
        register(event, "final_dot", StatusGameTest::finalDot);
        register(event, "dot_reapply_at_expiry", StatusGameTest::dotReapplyAtExpiry);
        register(event, "mark_alias_cooldown", StatusGameTest::markAliasCooldown);
        register(event, "lethal_mark", StatusGameTest::lethalMark);
        register(event, "silenced_release", StatusGameTest::silencedRelease);
        register(event, "hit_outcome_triggers", StatusGameTest::hitOutcomeTriggers);
    }

    private static void register(RegisterEvent event, String name, Consumer<GameTestHelper> test) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:" + name), () -> test);
    }

    private static FakePlayer caster(GameTestHelper test, int localY) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "StatusTest"));
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, localY, 0))));
        player.setYRot(0);
        player.setXRot(0);
        player.yRotO = 0;
        player.xRotO = 0;
        player.setYHeadRot(0);
        return player;
    }

    private static SkillSpec sweep(String id, int damage, String effects) {
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,
                 "stage":{"max_active_per_caster":1,
                  "motion":{"mode":"CASTER_ATTACHED","range":2.6,"horizontal_only":true},
                  "detector":{"shape":"CONE_SWEEP","half_angle_deg":35,"vertical_tolerance":2.0,"max_targets":1,"radial_falloff":false},
                  "cadence":{"mode":"DELAYED_CONTACT","delay_ticks":0},
                  "effects":{"min_damage":%d,"max_damage":%d,"knockback_strength":0,"knockback_lift":0,"melee_damage_source":true}},
                 "vfx":{"asset":"runrender:prism_javelin"},%s}
                """.formatted(damage, damage, effects), "runrender:" + id);
    }

    private static void stageRecast(GameTestHelper test) {
        var spec = SkillCatalog.get("runrender:zz_stage_recast_gt");
        var player = caster(test, 60);
        var id = player.getUUID();
        long now = test.getLevel().getGameTime();
        var st = new EngineServerState();
        st.energy.reconfigure(new SkillSpec.EngineResourceConfig(100, 0, ""));
        test.assertTrue(spec != null && EngineHudSync.selectSkill(st, player, spec.id()), "Select field");
        CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                spec.id(), EnginePayloads.InputAction.PRESS, 1));
        var field = st.activeStages.getFirst();
        try {
            test.assertTrue(st.sentHuds.get(id).recastRemainingTicks() > 0
                            && st.sentDocks.get(id).activeSlots().stream().anyMatch(slot ->
                            slot.skillId().equals(spec.id()) && slot.energyCost() == 7),
                    "First press offers the field's recast");
            CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                    spec.id(), EnginePayloads.InputAction.PRESS, 2));
            test.assertTrue(st.activeStages.getFirst() == field && field.stage().id().equals("after"),
                    "Recast reuses the active instance for the follow-up");
            test.assertValueEqual(83.0, st.energy.current(id, now), "Field and transition paid once");
            var hud = st.sentHuds.get(id);
            var dock = st.sentDocks.get(id);
            CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                    spec.id(), EnginePayloads.InputAction.PRESS, 3));
            test.assertValueEqual(83.0, st.energy.current(id, now), "No fee for another press during cooldown");
            test.assertTrue(st.activeStages.size() == 1 && st.activeStages.getFirst() == field
                            && !st.recasts.isArmed(id, spec.id(), now),
                    "Inert follow-up stays active without inheriting a recast");
            test.assertTrue(hud.recastRemainingTicks() == 0 && dock.activeSlots().stream().anyMatch(slot ->
                            slot.skillId().equals(spec.id()) && slot.recastExpiresServerTick() == 0
                                    && slot.energyCost() == 10),
                    "Second press immediately removes the prompt and restores the base quote");
        } finally {
            VfxServerRuntime.stop(field.vfxInstanceId);
        }
        test.succeed();
    }

    private static void dimensionRecast(GameTestHelper test) {
        var spec = SkillCatalog.get("runrender:zz_stage_recast_gt");
        var player = caster(test, 60);
        var id = player.getUUID();
        var server = test.getLevel().getServer();
        var destination = server.getLevel(Level.NETHER);
        test.assertTrue(destination != null && destination != player.level(), "Need a different destination level");
        var moved = new FakePlayer(destination, new GameProfile(id, "StatusTest"));
        moved.connection.markClientLoaded();
        var st = EngineServerRuntime.state(server);
        long now = destination.getGameTime();
        try {
            test.assertTrue(spec != null && EngineHudSync.selectSkill(st, player, spec.id()), "Select field");
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(
                    spec.id(), EnginePayloads.InputAction.PRESS, 1));
            var field = st.activeStages.stream().filter(s -> id.equals(s.casterUuid)).findFirst().orElseThrow();
            test.assertTrue(st.recasts.isArmed(id, spec.id(), now), "Field is recastable before travel");
            EngineServerRuntime.onPlayerChangedDimension(new PlayerEvent.PlayerChangedDimensionEvent(
                    moved, player.level().dimension(), destination.dimension()));
            test.assertTrue(!st.recasts.isArmed(id, spec.id(), now)
                            && st.sentHuds.get(id).recastRemainingTicks() == 0,
                    "Travel clears the old recast and its HUD prompt");

            // Even a stale ready window must not dispatch a transition in another level.
            st.recasts.arm(id, spec.id(), field.activeId, now, now + 10, spec.recast());
            double before = st.energy.current(id, now);
            EngineServerRuntime.handleInput(moved, new EnginePayloads.SkillInput(
                    spec.id(), EnginePayloads.InputAction.PRESS, 2));
            test.assertTrue(st.activeStages.contains(field) && field.stage().id().equals("field"),
                    "Remote recast must leave the original field alone");
            test.assertTrue(!st.recasts.isArmed(id, spec.id(), now), "Stale window retired");
            test.assertValueEqual(before, st.energy.current(id, now), "Rejected recast refunded");
        } finally {
            st.activeStages.removeIf(s -> {
                if (!id.equals(s.casterUuid)) return false;
                VfxServerRuntime.stop(s.vfxInstanceId);
                return true;
            });
            EngineServerRuntime.onPlayerLogout(new PlayerEvent.PlayerLoggedOutEvent(moved));
        }
        test.succeed();
    }

    private static void expiryRecast(GameTestHelper test) {
        var player = caster(test, 64);
        long now = test.getLevel().getGameTime();
        var id = player.getUUID();
        for (String variant : new String[]{"inert", "newer", "stage", "override", "impulse"}) {
            var spec = SkillJsonReader.parseSkill("""
                    {"schema_version":2,"recast":{"min_delay_ticks":2,"window_ticks":10%s},
                     "stages":[{"id":"field","motion":{"mode":"STATIONARY","cast_range":0},
                                "cadence":{"mode":"PERIODIC","duration_ticks":3,"interval_ticks":1},
                                "transitions":{"on_expire":"after","on_recast":"after"}},
                               {"id":"after","motion":{"mode":"STATIONARY","cast_range":0},
                                "cadence":{"mode":"PERIODIC","duration_ticks":20,"interval_ticks":5}%s}],
                     "vfx":{"asset":"runrender:void_orb_drop"}%s}
                    """.formatted(
                    variant.equals("override") ? ",\"recast_vfx_asset\":\"aimcheck:generic\"" : "",
                    variant.equals("stage") ? ",\"effects\":{\"recast_damage\":2}" : "",
                    variant.equals("impulse") ? ",\"displacements\":[{\"mode\":\"PUSH\",\"trigger\":\"ON_RECAST\",\"target_role\":\"CASTER\"}]" : ""),
                    "runrender:expiry_recast_gt");
            var st = new EngineServerState();
            try {
                test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now), "Launch field");
                var field = st.activeStages.getFirst();
                test.assertValueEqual(field.activeId, st.recasts.peek(id, spec.id(), now).activeId(), "Field owns window");
                if (variant.equals("newer")) {
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now + 1), "Launch newer field");
                }
                StageRunner.stepAll(player.level().getServer(), st, now + 3);
                test.assertTrue(st.activeStages.contains(field) && field.stageIndex == 1, "Expired into live follow-up");
                var window = st.recasts.peek(id, spec.id(), now + 3);
                switch (variant) {
                    case "inert" -> test.assertValueEqual(RecastTracker.Status.NOT_ARMED, window.status(),
                            "An expired stage cannot leave a usable recast");
                    case "newer" -> test.assertValueEqual(st.activeStages.getLast().activeId, window.activeId(),
                            "Only the old instance's own window can be removed");
                    default -> test.assertTrue(window.activeId() == field.activeId
                                    && window.status() == RecastTracker.Status.TOO_EARLY
                                    && st.recasts.peek(id, spec.id(), now + 5).status() == RecastTracker.Status.READY
                                    && st.recasts.isArmed(id, spec.id(), now + 13)
                                    && !st.recasts.isArmed(id, spec.id(), now + 14),
                            "Eligible successor arms a fresh window: " + variant);
                }
            } finally {
                for (var stage : st.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void impulseRecast(GameTestHelper test) {
        var spec = SkillCatalog.get("runrender:zz_impulse_recast_gt");
        test.assertTrue(spec != null, "Impulse-only recast fixture loaded");
        var player = caster(test, 62);
        var id = player.getUUID();
        long now = test.getLevel().getGameTime();
        var st = new EngineServerState();
        st.energy.reconfigure(new SkillSpec.EngineResourceConfig(100, 0, ""));
        CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                spec.id(), EnginePayloads.InputAction.PRESS, 1));
        var field = st.activeStages.getFirst();
        try {
            test.assertValueEqual(90.0, st.energy.current(id, now), "First press pays only for the field");
            test.assertValueEqual(0.0, player.getDeltaMovement().y, "No launch on first press");
            var window = st.recasts.peek(id, spec.id(), now);
            CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                    spec.id(), EnginePayloads.InputAction.PRESS, 2));
            test.assertValueEqual(0.875, player.getDeltaMovement().y, "Second press launches the caster");
            test.assertTrue(window.status() == RecastTracker.Status.READY && window.activeId() == field.activeId,
                    "The impulse alone arms the live field");
            test.assertValueEqual(83.0, st.energy.current(id, now), "Second press pays the recast fee once");
            test.assertValueEqual(1, st.skillCharges.availableCharges(id, spec.id(), 2, 40, now),
                    "Recasting must not consume another base charge");
            test.assertTrue(st.activeStages.isEmpty() && !st.recasts.isArmed(id, spec.id(), now),
                    "Ending a recast retires both the stage and its window");
        } finally {
            VfxServerRuntime.stop(field.vfxInstanceId);
            for (var other : st.activeStages) {
                if (other != field) VfxServerRuntime.stop(other.vfxInstanceId);
            }
        }

        for (String mode : new String[]{"PUSH", "PULL", "VORTEX", "LAUNCH", "SWAP", "BLINK_BEHIND"}) {
            assertImpulseWindow(test, player, now, mode, "CASTER", "ON_RECAST",
                    !mode.equals("SWAP") && !mode.equals("BLINK_BEHIND"));
        }
        assertImpulseWindow(test, player, now, "PUSH", "TARGET", "ON_RECAST", false);
        assertImpulseWindow(test, player, now, "PUSH", "CASTER", "ON_ENTITY_HIT", false);
        test.succeed();
    }

    private static void assertImpulseWindow(GameTestHelper test, FakePlayer player, long now,
            String mode, String role, String trigger, boolean eligible) {
        var spec = SkillJsonReader.parseSkill("""
                {"schema_version":2,"recast":{"min_delay_ticks":2,"window_ticks":9,"end_on_recast":false},
                 "stage":{"motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                          "cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":5}},
                 "displacements":[{"mode":"PUSH","trigger":"ON_RECAST","target_role":"TARGET"},
                                  {"mode":"%s","trigger":"%s","target_role":"%s"}],
                 "vfx":{"asset":"runrender:void_orb_drop"}}
                """.formatted(mode, trigger, role), "runrender:impulse_window_gt");
        var st = new EngineServerState();
        var id = player.getUUID();
        test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now), "Launch field");
        var field = st.activeStages.getFirst();
        try {
            var window = st.recasts.peek(id, spec.id(), now + 1);
            test.assertValueEqual(eligible ? RecastTracker.Status.TOO_EARLY : RecastTracker.Status.NOT_ARMED,
                    window.status(), role + " " + trigger + " " + mode);
            if (!eligible) return;
            test.assertValueEqual(RecastTracker.Status.READY, st.recasts.peek(id, spec.id(), now + 2).status(),
                    "Delay boundary is inclusive");
            test.assertTrue(StageRunner.executeRecast(st, player, spec, field.activeId, spec.recast(), now + 2)
                            && st.activeStages.contains(field),
                    "Non-ending recast keeps the live stage");
            test.assertTrue(st.recasts.isArmed(id, spec.id(), now + 9) && !st.recasts.isArmed(id, spec.id(), now + 10),
                    "Non-ending recast keeps the original inclusive expiry");
        } finally {
            VfxServerRuntime.stop(field.vfxInstanceId);
        }
    }

    private static void instantRecast(GameTestHelper test) {
        var spec = SkillCatalog.get("runrender:instant_recast_gt");
        test.assertTrue(spec != null, "Instant recast fixture loaded");
        var player = caster(test, 76);
        var id = player.getUUID();
        long now = test.getLevel().getGameTime();
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 1, 76, 2);
        cow.setNoGravity(true);
        try {
            for (boolean blocked : new boolean[]{true, false}) {
                var st = new EngineServerState();
                st.energy.reconfigure(new SkillSpec.EngineResourceConfig(100, 0, ""));
                CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                        spec.id(), EnginePayloads.InputAction.PRESS, 1));
                test.assertValueEqual(90.0, st.energy.current(id, now), "First press pays for the field");
                var field = st.activeStages.getFirst();
                if (blocked) {
                    // The new window owns the second field. The old one fills the sweep's caster cap.
                    test.assertTrue(StageRunner.launch(st, player, spec, 1, -1, now), "Occupy one extra slot");
                }
                var armed = st.activeStages.getLast();
                try {
                    test.assertValueEqual(armed.activeId, st.recasts.peek(id, spec.id(), now).activeId(),
                            "Recast window points at the latest field");
                    float hp = cow.getHealth();
                    CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                            spec.id(), EnginePayloads.InputAction.PRESS, 2));
                    test.assertValueEqual(blocked ? hp : hp - 3, cow.getHealth(), "Only the accepted sweep hits");
                    test.assertTrue(!st.recasts.isArmed(id, spec.id(), now)
                            && !st.activeStages.contains(armed) && st.activeStages.size() == (blocked ? 1 : 0),
                            "A denied or immediately completed stage leaves no live recast");
                    double expected = blocked ? 90 : 83;
                    test.assertValueEqual(expected, st.energy.current(id, now),
                            "Refund rejection, not a successfully completed sweep");
                    test.assertValueEqual(expected, st.sentHuds.get(id).energy(), "HUD sees the settled charge");
                } finally {
                    VfxServerRuntime.stop(field.vfxInstanceId);
                    if (armed != field) VfxServerRuntime.stop(armed.vfxInstanceId);
                }
            }
        } finally {
            cow.discard();
        }
        test.succeed();
    }

    private static void instantRecastMiss(GameTestHelper test) {
        var player = caster(test, 88);
        var id = player.getUUID();
        var st = EngineServerRuntime.state(test.getLevel().getServer());
        long now = test.getLevel().getGameTime();
        String skill = "runrender:instant_recast_gt";
        double before = EngineServerRuntime.currentEnergy(id, now);
        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(skill, EnginePayloads.InputAction.PRESS, 1));
        var field = st.activeStages.stream().filter(s -> id.equals(s.casterUuid)).findFirst().orElseThrow();
        try {
            test.assertTrue(st.recasts.isArmed(id, skill, now), "First press armed the sweep");
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(skill, EnginePayloads.InputAction.PRESS, 2));
            test.assertTrue(!st.activeStages.contains(field) && !st.recasts.isArmed(id, skill, now),
                    "No lingering stage or repeatable window");
            test.assertValueEqual(before - 17, EngineServerRuntime.currentEnergy(id, now),
                    "A swing into empty space is still an accepted cast");
        } finally {
            VfxServerRuntime.stop(field.vfxInstanceId);
        }
        test.succeed();
    }

    private static void finalDot(GameTestHelper test) {
        var player = caster(test, 20);
        var target = test.spawnWithNoFreeWill(EntityType.COW, 1, 20, 2);
        target.setNoGravity(true);
        var skill = sweep("dot_probe", 1, """
                "on_hit_statuses":[{"id":"burn","kind":"DOT","duration_ticks":20,"tick_interval_ticks":20,"potency":2}]
                """);
        float before = target.getHealth();
        test.assertTrue(EngineServerRuntime.castDirect(player, skill, 0), "DoT sweep cast");
        test.assertValueEqual(before - 1, target.getHealth(), "initial hit");
        test.runAfterDelay(19, () -> test.assertValueEqual(before - 1, target.getHealth(), "no early pulse"));
        test.runAfterDelay(21, () -> test.assertValueEqual(before - 3, target.getHealth(), "final DoT pulse"));
        test.runAfterDelay(42, () -> {
            test.assertValueEqual(before - 3, target.getHealth(), "exactly one pulse");
            test.succeed();
        });
    }

    private static void dotReapplyAtExpiry(GameTestHelper test) {
        var first = caster(test, 20);
        var second = caster(test, 20);
        var target = test.spawnWithNoFreeWill(EntityType.COW, 1, 20, 2);
        target.setNoGravity(true);
        var level = test.getLevel();
        var state = new EngineServerState();
        var burn = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                20, 20, 2.0, 1, StatusSpec.StackRule.REFRESH, "");
        var strongerBurn = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                20, 20, 3.0, 1, StatusSpec.StackRule.REFRESH, "");
        long now = level.getGameTime();
        float before = target.getHealth();
        CombatResolver.applyStatusEntry(state, level, first, first.getUUID(), target, burn, now);

        test.runAfterDelay(20, () -> {
            // Force the real Runtime order: an impact reapplies before the status tick at expiry.
            CombatResolver.applyStatusEntry(state, level, second, second.getUUID(), target, strongerBurn, now + 20);
            CombatResolver.stepStatuses(state, now + 20);
            test.assertValueEqual(before - 2.0f, target.getHealth(), "old burn pulses once at replacement");
            CombatResolver.stepStatuses(state, now + 20);
            test.assertValueEqual(before - 2.0f, target.getHealth(), "repeated tick cannot replay the old burn");
        });
        test.runAfterDelay(40, () -> {
            CombatResolver.stepStatuses(state, now + 40);
            test.assertValueEqual(before - 5.0f, target.getHealth(), "new burn has its own cadence and potency");
            test.succeed();
        });
    }

    private static void markAliasCooldown(GameTestHelper test) {
        var player = caster(test, 32);
        var target = test.spawnWithNoFreeWill(EntityType.COW, 1, 32, 2);
        target.setNoGravity(true);
        var level = test.getLevel();
        var state = new EngineServerState();
        var mark = new StatusSpec.Entry("runrender:mark", StatusSpec.EffectKind.MARK,
                40, 20, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        var alias = sweep("detonate_alias", 0, """
                "detonate_marks":[{"mark_id":"mark","consume":false,"bonus_damage":2,
                                   "trigger":"ON_DAMAGE","icd_ticks":10}]
                """);
        var qualified = sweep("detonate_qualified", 0, """
                "detonate_marks":[{"mark_id":"runrender:mark","consume":true,"bonus_damage":3,
                                   "trigger":"ON_DAMAGE","icd_ticks":10}]
                """);
        var id = player.getUUID();
        var touch = HitOutcome.of(true, 0.0, false);
        var damage = HitOutcome.of(true, 1.0, false);
        var hitPos = target.getBoundingBox().getCenter();
        long now = level.getGameTime();
        float before = target.getHealth();
        CombatResolver.applyStatusEntry(state, level, player, id, target, mark, now);

        CombatResolver.applySkillHitEffects(state, level, player, id, target, alias, hitPos, touch);
        test.assertValueEqual(0, state.triggers.icdEntryCount(), "zero damage does not start the ON_DAMAGE cooldown");
        CombatResolver.applySkillHitEffects(state, level, player, id, target, alias, hitPos, damage);
        test.assertValueEqual(before - 2.0f, target.getHealth(), "bare mark rule detonates");
        test.assertValueEqual(10L, state.triggers.icdRemaining(id, "detonate:runrender:mark", now),
                "the gate records cooldown for the resolved mark");

        CombatResolver.applySkillHitEffects(state, level, player, id, target, alias, hitPos, damage);
        CombatResolver.applySkillHitEffects(state, level, player, id, target, qualified, hitPos, damage);
        test.assertValueEqual(before - 2.0f, target.getHealth(), "neither spelling bypasses cooldown");
        test.assertValueEqual(1, state.status.markStacks(target.getUUID(), mark.id(), now),
                "blocked consuming rule did not remove the mark");

        test.runAfterDelay(10, () -> {
            CombatResolver.applySkillHitEffects(state, level, player, id, target, qualified, hitPos, damage);
            test.assertValueEqual(before - 5.0f, target.getHealth(), "qualified rule fires after cooldown");
            test.assertValueEqual(0, state.status.markStacks(target.getUUID(), mark.id(), level.getGameTime()),
                    "admitted consuming rule removes the mark");
            test.succeed();
        });
    }

    private static void lethalMark(GameTestHelper test) {
        var player = caster(test, 32);
        var marked = test.spawnWithNoFreeWill(EntityType.COW, 1, 32, 2);
        var nearby = test.spawnWithNoFreeWill(EntityType.COW, 3, 32, 2);
        marked.setNoGravity(true);
        nearby.setNoGravity(true);
        var mark = sweep("mark_probe", 0, """
                "on_hit_statuses":[{"id":"mark","kind":"MARK","duration_ticks":20}]
                """);
        var detonate = sweep("detonate_probe", 20, """
                "detonate_marks":[{"mark_id":"mark","chain_damage":3,"chain_radius":2.2}]
                """);
        float before = nearby.getHealth();
        test.runAfterDelay(1, () -> {
            test.assertTrue(EngineServerRuntime.castDirect(player, mark, 0), "apply mark");
            test.assertTrue(EngineServerRuntime.castDirect(player, detonate, 0), "cast finisher");
            test.assertTrue(!marked.isAlive(), "base hit killed marked target");
            test.assertValueEqual(before - 3, nearby.getHealth(), "chain from lethal hit");
            test.succeed();
        });
    }

    private static void silencedRelease(GameTestHelper test) {
        var player = caster(test, 44);
        var charge = SkillCatalog.get("runrender:status_charge_test");
        var silence = sweep("silence_probe", 0, """
                "on_cast_statuses":[{"id":"silence","kind":"SILENCE","duration_ticks":8}]
                """);
        long now = test.getLevel().getGameTime();
        var press = new EnginePayloads.SkillInput(charge.id(), EnginePayloads.InputAction.PRESS, 1);
        var release = new EnginePayloads.SkillInput(charge.id(), EnginePayloads.InputAction.RELEASE, 1);
        EngineServerRuntime.handleInput(player, press);
        test.assertTrue(EngineServerRuntime.castDirect(player, silence, 0), "silence after press");
        double energy = EngineServerRuntime.currentEnergy(player.getUUID(), now);
        EngineServerRuntime.handleInput(player, release);
        test.assertValueEqual(energy, EngineServerRuntime.currentEnergy(player.getUUID(), now), "blocked release energy");
        test.assertValueEqual(0L, EngineServerRuntime.cooldownRemaining(player.getUUID(), charge.id(), now), "blocked release cooldown");
        var control = caster(test, 44);
        EngineServerRuntime.handleInput(control, press);
        EngineServerRuntime.handleInput(control, release);
        test.assertTrue(EngineServerRuntime.cooldownRemaining(control.getUUID(), charge.id(), now) > 0,
                "same inputs launch without silence");
        test.succeed();
    }

    private static void hitOutcomeTriggers(GameTestHelper test) {
        var player = caster(test, 56);
        var mob = test.spawnWithNoFreeWill(EntityType.COW, 1, 56, 2);
        var nearby = test.spawnWithNoFreeWill(EntityType.COW, 3, 56, 2);
        mob.setNoGravity(true);
        nearby.setNoGravity(true);
        double nearbyBefore = nearby.getHealth();

        test.runAfterDelay(1, () -> {
            // Zero-damage hit still triggers ON_TOUCH mark, but must NOT trigger ON_DAMAGE slow.
            var zeroTouch = sweep("touch_only", 0, """
                    "on_hit_statuses":[
                      {"id":"mark","kind":"MARK","duration_ticks":40,"trigger":"ON_TOUCH"},
                      {"id":"slow","kind":"SLOW","duration_ticks":40,"potency":0.5,"trigger":"ON_DAMAGE"}
                    ]
                    """);
            test.assertTrue(EngineServerRuntime.castDirect(player, zeroTouch, 0), "zero-damage sweep cast");
            test.assertTrue(mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)
                    .getModifier(Identifier.fromNamespaceAndPath("runrender", "status_move_scale")) == null,
                    "zero-damage hit must not apply ON_DAMAGE slow");

            // ON_KILL detonation must wait for an actual kill: non-lethal hit deals base damage only.
            var killDetonate = sweep("kill_detonate", 3, """
                    "on_hit_statuses":[
                      {"id":"slow","kind":"SLOW","duration_ticks":40,"potency":0.5,"trigger":"ON_DAMAGE"}
                    ],
                    "detonate_marks":[
                      {"mark_id":"mark","trigger":"ON_KILL","chain_radius":2.2,"chain_damage":4}
                    ]
                    """);
            test.assertTrue(EngineServerRuntime.castDirect(player, killDetonate, 0), "non-lethal hit cast");
            test.assertTrue(mob.isAlive(), "mob survives 3 damage");
            test.assertTrue(mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)
                    .getModifier(Identifier.fromNamespaceAndPath("runrender", "status_move_scale")) != null,
                    "actual damage applies ON_DAMAGE slow");
            test.assertValueEqual((float) nearbyBefore, nearby.getHealth(), "ON_KILL mark must not detonate on non-lethal hit");

            // Lethal follow-up satisfies ON_KILL and detonates the preserved ON_TOUCH mark onto nearby target.
            var finisher = sweep("kill_finisher", 20, """
                    "detonate_marks":[
                      {"mark_id":"mark","trigger":"ON_KILL","chain_radius":2.2,"chain_damage":4}
                    ]
                    """);
            test.assertTrue(EngineServerRuntime.castDirect(player, finisher, 0), "lethal hit cast");
            test.assertTrue(!mob.isAlive(), "finisher kills marked mob");
            test.assertValueEqual((float) (nearbyBefore - 4.0), nearby.getHealth(), "ON_KILL detonation chains on kill");
            test.succeed();
        });
    }
}
