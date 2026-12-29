package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class GameplayUpgradesGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        register(event, "single_cast_trace", GameplayUpgradesGameTest::singleCastTrace);
        register(event, "zone_recast_triggers", GameplayUpgradesGameTest::zoneRecastAndTriggers);
        register(event, "barrier_intercept", GameplayUpgradesGameTest::barrierInterceptsProjectileAndRepelsMob);
        register(event, "tether_and_charges", GameplayUpgradesGameTest::tetherChargesAndBreak);
        register(event, "block_reaction_extras", GameplayUpgradesGameTest::blockReactionHealCooldownReflect);
        register(event, "void_orb_drop_hover_pull", GameplayUpgradesGameTest::voidOrbDropHoversAndPulls);
        register(event, "on_kill_stage_transition", GameplayUpgradesGameTest::onKillTransitionsAndReloadInspectWork);
        register(event, "shield_and_self_filter", GameplayUpgradesGameTest::shieldBucketsSelfFilterAndContextExclude);
        register(event, "package_2a_composability", GameplayUpgradesGameTest::package2AComposability);
        register(event, "package_2b1_displacement_reactions", GameplayUpgradesGameTest::package2B1DisplacementReactions);
        register(event, "package_2b2_combat_flow", GameplayUpgradesGameTest::package2B2CombatFlow);
        register(event, "sustain_windup_lifecycle", GameplayUpgradesGameTest::sustainWindupLifecycle);
        register(event, "charge_catalog_reload", GameplayUpgradesGameTest::chargeCatalogReload);
        register(event, "windup_reload_refund", GameplayUpgradesGameTest::windupReloadRefund);
        register(event, "windup_abandon_refund", GameplayUpgradesGameTest::windupAbandonRefund);
        register(event, "overlapping_control_locks", GameplayUpgradesGameTest::overlappingControlLocks);
        register(event, "energy_hud_at_cap", GameplayUpgradesGameTest::energyHudAtCap);
        register(event, "buffered_charge_release", GameplayUpgradesGameTest::bufferedChargeRelease);
        register(event, "combo_windup_expiry", GameplayUpgradesGameTest::comboWindupExpiry);
        register(event, "direct_cast_windup_ownership", GameplayUpgradesGameTest::directCastWindupOwnership);
        register(event, "active_only_cancel_keeps_toggle_pose", GameplayUpgradesGameTest::activeOnlyCancelKeepsTogglePose);
        register(event, "package_3a_expr_and_validator", GameplayUpgradesGameTest::package3AExprAndValidator);
        register(event, "package_3b_passives_and_modifiers", GameplayUpgradesGameTest::package3BPassivesAndModifiers);
    }

    private static void register(RegisterEvent event, String name, Consumer<GameTestHelper> fn) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:" + name), () -> fn);
    }

    static void forceArenaChunks(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        BlockPos origin = test.absolutePos(BlockPos.ZERO);
        ChunkPos center = new ChunkPos(origin.getX() >> 4, origin.getZ() >> 4);
        List<CompletableFuture<?>> futures = new ArrayList<>(16);
        for (int dx = -1; dx <= 2; dx++) {
            for (int dz = -1; dz <= 2; dz++) {
                futures.add(level.getChunkSource().addTicketAndLoadWithRadius(
                        TicketType.FORCED, new ChunkPos(center.x() + dx, center.z() + dz), 3));
            }
        }
        long deadlineNs = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadlineNs) {
            boolean allDone = true;
            for (int i = 0; i < futures.size(); i++) {
                if (!futures.get(i).isDone()) {
                    allDone = false;
                    break;
                }
            }
            if (allDone) break;
            if (!level.getChunkSource().pollTask()) {
                LockSupport.parkNanos(100_000L);
            }
        }
        for (int dx = -1; dx <= 2; dx++) {
            for (int dz = -1; dz <= 2; dz++) {
                level.getChunk(center.x() + dx, center.z() + dz);
            }
        }
    }

    private static FakePlayer setupArena(GameTestHelper test, String name) {
        forceArenaChunks(test);
        for (int x = -3; x <= 5; x++) {
            for (int z = -2; z <= 12; z++) {
                test.setBlock(new BlockPos(x, 7, z), Blocks.STONE);
            }
        }
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), name));
        player.setInvulnerable(false);
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 8, 0))));
        player.setYRot(0.0F);
        player.setXRot(0.0F);
        player.yRotO = 0.0F;
        player.xRotO = 0.0F;
        player.setYHeadRot(0.0F);
        return player;
    }

    private static void singleCastTrace(GameTestHelper test) {
        var player = setupArena(test, "TraceOwner");
        var level = test.getLevel();
        var server = level.getServer();
        var source = new net.minecraft.commands.CommandSourceStack(net.minecraft.commands.CommandSource.NULL,
                player.position(), net.minecraft.world.phys.Vec2.ZERO, level,
                net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER, "TraceOwner",
                net.minecraft.network.chat.Component.literal("TraceOwner"), server, player);
        var st = EngineServerRuntime.state(server);
        try {
            int cast = executePrefixedCommand(server, source, "skill trace cast runrender:zone_gt");
            test.assertValueEqual(1, cast, "Trace launches a real cast");
            var first = st.trace;
            test.assertTrue(first != null && first.bound(), "Trace binds the actual root cast ID");
            test.assertTrue(st.activeStages.stream().anyMatch(s -> first.matches(s.context.castId())
                    && s.casterUuid.equals(player.getUUID())), "Tracked stage belongs to this cast");
            test.assertValueEqual(1, executePrefixedCommand(server, source, "skill trace show"), "Report readable");
            test.assertValueEqual(0, executePrefixedCommand(server, source, "skill trace cast runrender:zone_gt"),
                    "Traced cast obeys the real cooldown");
            test.assertTrue(st.trace.page(1).stream().anyMatch(s -> s.contains("denied") && s.contains("cooldown")),
                    "Real preflight refusal explains the failure");
            test.assertValueEqual(1, executePrefixedCommand(server, source, "skill trace clear"), "Report cleared");
            test.assertTrue(st.trace == null, "Clearing trace restores disabled state");
        } finally {
            if (st.trace != null && st.trace.owner.equals(player.getUUID())) st.clearTrace();
        }
        test.succeed();
    }

    private static void chargeCatalogReload(GameTestHelper test) {
        var player = setupArena(test, "ChargeReload");
        var level = test.getLevel();
        var state = new EngineServerState(); // Never replace the shared catalog or cancel other GameTests' casts.
        long now = level.getGameTime();
        UUID caster = player.getUUID();
        UUID compatible = UUID.randomUUID();
        UUID removed = UUID.randomUUID();
        String before = """
                {"schema_version":2,"charge":{"min_ticks":2,"max_ticks":20},
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"runrender:prism_javelin"}}
                """;
        var old = SkillJsonReader.parseSkill(before, "runrender:zone_gt");
        var missing = SkillJsonReader.parseSkill(before, "test:removed_charge");
        var instant = SkillCatalog.get(old.id());
        var charged = SkillCatalog.get("runrender:status_charge_test");
        test.assertTrue(instant != null && !instant.charge().requiresHold(), "Replacement is instant");
        test.assertTrue(charged != null && charged.charge().requiresHold(), "Other skill still charges");

        long vfx = VfxServerRuntime.start(Identifier.parse(old.vfx().asset()), VfxAnchor.entityEyes(player));
        try {
            state.charges.press(caster, old.id(), old, vfx, now, 1);
            state.charges.press(compatible, charged.id(), charged, -1L, now, 2);
            state.charges.press(removed, missing.id(), missing, -1L, now, 3);
            var kept = state.charges.held(compatible);
            CastCoordinator.onCatalogReloaded(level.getServer(), state, now);
            test.assertTrue(state.charges.held(caster) == null, "Same-ID change to instant clears the hold");
            test.assertTrue(!VfxServerRuntime.extendMinimumSeconds(vfx, 1.0), "Old charge VFX was stopped");
            test.assertTrue(state.charges.held(removed) == null, "Deleted skill clears its hold");
            test.assertTrue(kept != null && kept == state.charges.held(compatible), "Compatible hold survives");

            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(old.id(), EnginePayloads.InputAction.RELEASE, 1));
            test.assertTrue(state.activeStages.isEmpty(), "Stale release does not cast the replacement");
            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(old.id(), EnginePayloads.InputAction.PRESS, 4));
            test.assertTrue(state.activeStages.stream().anyMatch(s -> caster.equals(s.casterUuid) && s.spec == instant),
                    "Next press casts the replacement without reselecting it");
        } finally {
            VfxServerRuntime.stop(vfx);
            for (var stage : state.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }

    private static void overlappingControlLocks(GameTestHelper test) {
        var player = setupArena(test, "LockReplace");
        var state = new EngineServerState();
        var id = player.getUUID();
        var speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        var modifier = Identifier.parse("runrender:cast_lock_move_scale");
        var move = SkillJsonReader.parseSkill("""
                {"schema_version":2,"cast_phase":{"active_ticks":5,"lock_move":true},
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"runrender:void_orb_drop"}}
                """, "test:move_lock");
        var aim = SkillJsonReader.parseSkill("""
                {"schema_version":2,"cast_phase":{"active_ticks":20,"lock_aim":true},
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"runrender:void_orb_drop"}}
                """, "test:aim_lock");
        try {
            test.assertTrue(CastCoordinator.castDirect(state, player, move, 0.0), "Move lock accepted");
            test.assertTrue(speed.getModifier(modifier) != null, "First cast stops movement");
            test.assertTrue(CastCoordinator.castDirect(state, player, aim, 0.0), "Aim lock accepted");
            var hud = state.sentHuds.get(id);
            test.assertTrue(hud.controlLockMask() == CastPhaseSpec.LOCK_AIM_BIT
                    && hud.controlLockDurationTicks() == 20, "HUD reports only the replacement lock");
            test.assertTrue(speed.getModifier(modifier) == null, "Aim-only cast releases movement immediately");
        } finally {
            CastCoordinator.clearControlLock(state, player);
            for (var stage : state.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
        }
        test.succeed();
    }

    private static void windupAbandonRefund(GameTestHelper test) {
        var player = setupArena(test, "AbandonWindup");
        var state = new EngineServerState();
        state.energy.reconfigure(new SkillSpec.EngineResourceConfig(100.0, 0.0, ""));
        var level = test.getLevel();
        long now = level.getGameTime();
        var id = player.getUUID();
        var speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        var modifier = Identifier.parse("runrender:cast_lock_move_scale");
        var spec = SkillJsonReader.parseSkill("""
                {"schema_version":2,"energy_cost":11,
                 "cast_phase":{"windup_ticks":8,"active_ticks":12,"lock_move":true},
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"runrender:void_orb_drop"}}
                """, "test:abandoned_windup");
        state.energy.trySpend(id, 7.0, now);
        test.assertTrue(CastCoordinator.castDirect(state, player, spec, 0.0), "First windup accepted");
        test.assertValueEqual(82.0, state.energy.current(id, now), "Energy was reserved");
        // Same lifecycle cleanup called by the dimension-change handler.
        CastCoordinator.clearPlayerCastState(state, player, now);
        CastCoordinator.clearPlayerCastState(state, player, now);
        test.assertValueEqual(93.0, state.energy.current(id, now), "Lifecycle cleanup refunded once");
        test.assertTrue(!state.pendingWindups.containsKey(id) && speed.getModifier(modifier) == null,
                "Lifecycle cleanup removed windup and movement lock");

        test.assertTrue(CastCoordinator.castDirect(state, player, spec, 0.0), "Second windup accepted");
        float health = player.getHealth();
        try {
            player.setHealth(0.0F); // Lose eligibility without dispatching lifecycle cleanup.
            test.assertTrue(!EngineHudSync.canCast(player), "Player cannot cast at release");
            CastCoordinator.stepWindups(level.getServer(), state, now + 8);
            CastCoordinator.stepWindups(level.getServer(), state, now + 8);
            test.assertValueEqual(93.0, state.energy.current(id, now + 8), "Invalid release refunded once");
            test.assertTrue(state.pendingWindups.isEmpty() && state.activeStages.isEmpty(), "Neither cast launched");
            test.assertTrue(state.controlLocks.isEmpty() && speed.getModifier(modifier) == null, "Invalid release removed lock");
        } finally {
            player.setHealth(health);
            CastCoordinator.clearPlayerCastState(state, player, now + 8);
        }
        test.succeed();
    }

    private static void windupReloadRefund(GameTestHelper test) {
        var player = setupArena(test, "ReloadWindup");
        var server = test.getLevel().getServer();
        var state = new EngineServerState();
        state.energy.reconfigure(new SkillSpec.EngineResourceConfig(100.0, 0.0, ""));
        long now = test.getLevel().getGameTime();
        UUID id = player.getUUID();
        var speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        var modifier = Identifier.parse("runrender:cast_lock_move_scale");
        var old = SkillJsonReader.parseSkill("""
                {"schema_version":2,"energy_cost":11,
                 "cast_phase":{"windup_ticks":8,"lock_move":true,"lock_cast":true,"cancelable":false},
                 "stage":{"motion":{"mode":"STATIONARY"}},"vfx":{"asset":"runrender:void_orb_drop"}}
                """, "test:removed_windup");
        // Leave room below max energy so a double refund is visible.
        state.energy.trySpend(id, 7.0, now);
        test.assertTrue(CastCoordinator.castDirect(state, player, old, 0.0), "Windup accepted");
        test.assertTrue(state.pendingWindups.containsKey(id) && state.controlLocks.containsKey(id)
                && speed.getModifier(modifier) != null, "Pending cast owns movement and cast locks");
        test.assertValueEqual(82.0, state.energy.current(id, now), "Reserved energy");
        CastCoordinator.onCatalogReloaded(server, state, now);
        CastCoordinator.onCatalogReloaded(server, state, now);
        CastCoordinator.stepWindups(server, state, now + 8);
        test.assertValueEqual(93.0, state.energy.current(id, now), "Canceled reservation refunded exactly once");
        test.assertTrue(state.pendingWindups.isEmpty() && state.activeStages.isEmpty(), "Old cast cannot launch");
        test.assertTrue(state.controlLocks.isEmpty() && speed.getModifier(modifier) == null, "All locks removed");
        EngineHudSync.syncHud(state, player, "");
        var hud = state.sentHuds.get(id);
        test.assertTrue(hud.energy() == 93.0 && hud.controlLockMask() == 0, "Reload HUD sees settled state");
        test.succeed();
    }

    private static void energyHudAtCap(GameTestHelper test) {
        var player = setupArena(test, "EnergyCap");
        var state = new EngineServerState();
        state.energy.reconfigure(new SkillSpec.EngineResourceConfig(10.0, 0.75, ""));
        long odd = test.getLevel().getGameTime() | 1L;
        UUID id = player.getUUID();
        UUID exact = UUID.randomUUID();
        UUID partial = UUID.randomUUID();
        state.energy.trySpend(id, 0.5, odd - 1);
        state.energy.trySpend(exact, 0.75, odd - 1);
        state.energy.trySpend(partial, 2.5, odd - 1);
        // FakePlayer is not in the live player list. Use the same recipients as settleResources.
        var recipients = EngineHudSync.tickEnergyHud(state, odd);
        test.assertTrue(recipients.contains(id) && recipients.contains(exact), "Odd tick emits both final updates");
        test.assertTrue(!recipients.contains(partial), "Odd tick still throttles intermediate updates");
        EngineHudSync.syncHud(state, player, "");
        test.assertValueEqual(10.0, state.sentHuds.get(id).energy(), "HUD quotes the full pool");
        test.assertValueEqual(List.of(partial), EngineHudSync.tickEnergyHud(state, odd + 1),
                "Even tick emits progress without repeating the final update");
        test.succeed();
    }

    private static void bufferedChargeRelease(GameTestHelper test) {
        var player = setupArena(test, "BufferedCharge");
        var state = new EngineServerState();
        UUID id = player.getUUID();
        long now = test.getLevel().getGameTime();
        String skill = "runrender:status_charge_test";
        test.assertTrue(EngineHudSync.selectSkill(state, player, skill), "Hold skill selected");
        state.controlLocks.put(id, new EngineServerState.ControlLockState(CastPhaseSpec.LOCK_CAST_BIT, now, now + 1, 1));
        CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(skill, EnginePayloads.InputAction.PRESS, 42));
        CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(skill, EnginePayloads.InputAction.RELEASE, 41));
        test.assertTrue(state.bufferedPresses.containsKey(id), "Stale release preserves newer press");
        CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(skill, EnginePayloads.InputAction.RELEASE, 42));
        CastCoordinator.clearControlLock(state, player);
        try {
            CastCoordinator.stepBufferedPresses(test.getLevel().getServer(), state, now + 1);
            test.assertTrue(state.bufferedPresses.isEmpty() && state.charges.held(id) == null
                    && state.activeStages.isEmpty(), "A released key cannot start a deferred hold");
        } finally {
            var hold = state.charges.forceClearHold(id);
            if (hold != null) VfxServerRuntime.stop(hold.vfxInstanceId());
        }
        test.succeed();
    }

    private static void comboWindupExpiry(GameTestHelper test) {
        var player = setupArena(test, "ComboWindup");
        var server = test.getLevel().getServer();
        var spec = SkillCatalog.get("runrender:windup_combo_gt");
        UUID id = player.getUUID();
        long now = test.getLevel().getGameTime();
        test.assertTrue(spec != null && spec.maxCharges() == 2, "Combo fixture loaded");
        for (boolean cancel : new boolean[] { false, true }) {
            var state = new EngineServerState();
            state.energy.reconfigure(new SkillSpec.EngineResourceConfig(100.0, 0.0, ""));
            // The first step has one tick left when the second press is accepted.
            state.combos.recordStepCast(id, spec, 0, now - 1);
            CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(spec.id(), EnginePayloads.InputAction.PRESS, 1));
            var pending = state.pendingWindups.get(id);
            test.assertTrue(pending != null && pending.comboStepIndex() == 1
                    && pending.releaseTick() == now + 4, "Final step reserved inside window");
            try {
                CastCoordinator.stepCombos(server, state, now + 1);
                test.assertValueEqual(2, state.skillCharges.availableCharges(id, spec.id(), 2, 40, now + 1),
                        "Expiry must not settle a pending continuation");
                if (cancel) {
                    CastCoordinator.handleInput(state, player, new EnginePayloads.SkillInput(
                            spec.id(), EnginePayloads.InputAction.CANCEL, 1));
                }
                CastCoordinator.stepWindups(server, state, now + 4);
                CastCoordinator.stepCombos(server, state, now + 4);
                CastCoordinator.stepCombos(server, state, now + 5);
                test.assertValueEqual(1, state.skillCharges.availableCharges(id, spec.id(), 2, 40, now + 5),
                        "Completion or cancellation after deadline settles the chain exactly once");
                test.assertValueEqual(cancel ? 100.0 : 97.0, state.energy.current(id, now + 5), "Reservation ownership");
                test.assertTrue(state.pendingWindups.isEmpty() && state.activeStages.isEmpty() == cancel,
                        "Only successful continuation launches");
            } finally {
                for (var stage : state.activeStages) VfxServerRuntime.stop(stage.vfxInstanceId);
            }
        }
        test.succeed();
    }

    private static void zoneRecastAndTriggers(GameTestHelper test) {
        var player = setupArena(test, "ZoneTest");
        player.setHealth(10.0F);
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 1, 8, 4);
        double cowStartHp = cow.getHealth();

        SkillSpec zone = SkillCatalog.get("runrender:zone_gt");
        test.assertTrue(zone != null, "zone_gt loaded");

        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(zone.id(), EnginePayloads.InputAction.PRESS, 1));

        test.runAfterDelay(4, () -> {
            test.assertTrue(cow.getHealth() < cowStartHp, "zone periodic pulse damaged cow");
            test.assertTrue(player.getHealth() > 10.0F, "ON_DAMAGE hit trigger healed caster");
            double hpAfterPulse = cow.getHealth();

            var st = EngineServerRuntime.state(test.getLevel().getServer());
            UUID id = player.getUUID();
            long now = player.level().getGameTime();
            var armed = st.sentDocks.get(id);
            test.assertTrue(armed.activeSlots().stream().anyMatch(slot -> slot.skillId().equals(zone.id())
                    && slot.energyCost() == 7.0 && slot.recastExpiresServerTick() > now),
                    "Armed dock quotes the same seven energy as the next press");
            st.energy.adjust(id, -st.energy.maxEnergy(), now);
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(zone.id(), EnginePayloads.InputAction.PRESS, 2));
            test.assertTrue(st.recasts.isArmed(id, zone.id(), now), "no energy preserves the recast window");
            test.assertTrue(cow.getHealth() == hpAfterPulse, "rejected recast caused no damage");

            st.energy.refill(id);
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(zone.id(), EnginePayloads.InputAction.PRESS, 3));
            test.assertTrue(cow.getHealth() <= hpAfterPulse - 6.0, "retry detonated zone onto cow");
            test.assertTrue(!st.recasts.isArmed(id, zone.id(), now), "successful one-shot recast consumes window");
            test.assertTrue(st.sentDocks.get(id).activeSlots().stream().anyMatch(slot -> slot.skillId().equals(zone.id())
                    && slot.energyCost() == zone.energyCost() && slot.recastExpiresServerTick() == 0),
                    "Disarming the recast restores the base price");
            double expected = st.energy.maxEnergy() - 7.0;
            test.assertTrue(Math.abs(st.energy.current(id, now) - expected) < 1.0e-6, "successful recast costs exactly seven energy");

            // A stale ready window without a live stage must clear without charging again.
            st.recasts.arm(id, zone.id(), Long.MAX_VALUE, now, now + 10, zone.recast());
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(zone.id(), EnginePayloads.InputAction.PRESS, 4));
            test.assertTrue(!st.recasts.isArmed(id, zone.id(), now), "stale recast was retired");
            test.assertTrue(Math.abs(st.energy.current(id, now) - expected) < 1.0e-6, "missing stage refunds energy");
            test.assertTrue(st.activeStages.stream().noneMatch(z -> player.getUUID().equals(z.casterUuid)),
                    "zone removed on end_on_recast");
            test.succeed();
        });
    }

    private static void barrierInterceptsProjectileAndRepelsMob(GameTestHelper test) {
        var player = setupArena(test, "BarrierTest");
        var level = test.getLevel();
        SkillSpec barrier = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:barrier_gt",
                  "cooldown_ticks": 20,
                  "stage": {
                    "motion": {
                      "mode": "WALL_FRAME",
                      "cast_distance": 3.0,
                      "wall_width": 6.0,
                      "wall_height": 3.5,
                      "half_thickness": 0.8
                    },
                    "detector": { "shape": "ORIENTED_WALL", "radial_falloff": false },
                    "cadence": {
                      "mode": "THREE_BEAT",
                      "rise_ticks": 2,
                      "hold_ticks": 40,
                      "fall_ticks": 4,
                      "interval_ticks": 2
                    },
                    "effects": {
                      "damage": 2.0,
                      "knockback_strength": 0.7,
                      "block_projectiles": true,
                      "repel_enemies": true
                    }
                  },
                  "vfx": { "asset": "runrender:aegis_ward" }
                }
                """, "runrender:barrier_gt");

        test.assertTrue(EngineServerRuntime.castDirect(player, barrier, 0.0), "barrier cast succeeds");
        test.runAfterDelay(3, () -> {
            var mob = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 8, 3);
            double mobBeforeHp = mob.getHealth();

            var shooter = test.spawnWithNoFreeWill(EntityType.SKELETON, 1, 8, 6);
            Vec3 wallTarget = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(1, 9, 3)));
            Arrow arrow = new Arrow(level, shooter, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ARROW), null);
            arrow.setPos(wallTarget.x, wallTarget.y, wallTarget.z + 0.15);
            arrow.setDeltaMovement(0.0, 0.0, -0.45);
            level.addFreshEntity(arrow);

            test.runAfterDelay(4, () -> {
                test.assertTrue(arrow.isRemoved() || !arrow.isAlive(), "barrier intercepted enemy arrow");
                test.assertTrue(mob.getHealth() < mobBeforeHp, "barrier contact damaged encroaching enemy");
                test.succeed();
            });
        });
    }

    private static void tetherChargesAndBreak(GameTestHelper test) {
        var player = setupArena(test, "TetherTest");
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 1, 8, 4);
        SkillSpec tether = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:tether_gt",
                  "cooldown_ticks": 40,
                  "max_charges": 2,
                  "stage": {
                    "motion": {
                      "mode": "LINKED_TETHER",
                      "cast_range": 6.0,
                      "hit_radius": 1.5,
                      "break_range": 8.0
                    },
                    "detector": { "shape": "LINKED_TARGET", "radius": 1.5 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 5 },
                    "effects": {
                      "damage": 2.0,
                      "pull_strength": 0.1,
                      "break_damage": 5.0
                    }
                  },
                  "vfx": { "asset": "runrender:prism_javelin" }
                }
                """, "runrender:tether_gt");

        double startHp = cow.getHealth();
        test.assertTrue(EngineServerRuntime.castDirect(player, tether, 0.0), "first tether charge casts");
        long now = test.getLevel().getGameTime();
        var st = EngineServerRuntime.state(test.getLevel().getServer());
        test.assertValueEqual(
                st.skillCharges.availableCharges(player.getUUID(), tether.id(), tether.maxCharges(), tether.cooldownTicks(), now),
                1, "second charge still available after first cast");

        test.runAfterDelay(8, () -> {
            double hpAfterPulses = cow.getHealth();
            test.assertTrue(hpAfterPulses <= startHp - 4.0,
                    "tether dealt multiple continuous periodic damage pulses (start=" + startHp + ", now=" + hpAfterPulses + ")");
            // Pull target past break_range = 8.0 -> triggers break_damage = 5.0!
            Vec3 farPos = player.position().add(0.0, 0.0, 12.0);
            cow.setPos(farPos.x, farPos.y, farPos.z);
            test.runAfterDelay(2, () -> {
                test.assertTrue(cow.getHealth() <= hpAfterPulses - 5.0, "tether break dealt break_damage");
                test.assertTrue(st.activeStages.stream().noneMatch(t -> player.getUUID().equals(t.casterUuid)),
                        "tether removed after exceeding break_range");
                test.succeed();
            });
        });
    }

    private static void blockReactionHealCooldownReflect(GameTestHelper test) {
        var player = setupArena(test, "ReactionTest");
        var level = test.getLevel();
        player.setHealth(10.0F);
        var zombie = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 8, 2);
        double zombieBefore = zombie.getHealth();

        SkillSpec shield = SkillCatalog.get("runrender:reaction_gt");
        test.assertTrue(shield != null && EngineServerRuntime.selectSkill(player, shield.id()), "reaction_gt selected");

        var st = EngineServerRuntime.state(level.getServer());
        test.assertTrue(EngineServerRuntime.castDirect(player, shield, 0.0), "cast shield skill");
        long now = level.getGameTime();
        long cdBeforeBlock = st.skillCharges.rechargeRemainingTicks(player.getUUID(), shield.id(), 1, 60, now);
        test.assertValueEqual(cdBeforeBlock, 60L, "cooldown started at 60 ticks");
        test.assertTrue(!player.hurtServer(level, level.damageSources().mobAttack(zombie), 4.0F), "incoming hit blocked");
        test.assertValueEqual(player.getHealth(), 13.0F, "block reaction healed player by 3");
        test.assertValueEqual(zombie.getHealth(), (float) (zombieBefore - 4.0), "block reaction reflected 4 damage");
        long cdAfterBlock = st.skillCharges.rechargeRemainingTicks(player.getUUID(), shield.id(), 1, 60, now);
        test.assertValueEqual(cdAfterBlock, 40L, "block reaction reduced cooldown by 20 ticks");
        test.succeed();
    }

    private static void voidOrbDropHoversAndPulls(GameTestHelper test) {
        var player = setupArena(test, "VoidOrbDropTest");
        player.setXRot(15.0F);
        double groundY = test.absolutePos(new BlockPos(1, 8, 0)).getY();
        var cow = test.spawn(EntityType.COW, 2, 8, 3);
        cow.goalSelector.removeAllGoals(g -> true);
        cow.setNoGravity(true);
        double startHp = cow.getHealth();
        Vec3 cowStartPos = cow.position();

        SkillSpec orbDrop = SkillCatalog.get("runrender:void_orb_drop_gt");
        test.assertTrue(orbDrop != null, "void_orb_drop_gt loaded");
        test.assertTrue(EngineServerRuntime.castDirect(player, orbDrop, 0.0), "void_orb_drop_gt cast succeeds");

        var st = EngineServerRuntime.state(test.getLevel().getServer());
        test.runAfterDelay(8, () -> {
            StageInstance inst = st.activeStages.stream()
                    .filter(s -> player.getUUID().equals(s.casterUuid) && "runrender:void_orb_drop_gt".equals(s.spec.id()))
                    .findFirst().orElse(null);
            test.assertTrue(inst != null, "void_orb_drop stage active after flight settle");
            test.assertTrue("pull".equals(inst.stage().id()),
                    "expected transition to pull stage, got " + inst.stage().id());
            test.assertTrue(Math.abs(inst.posY - (groundY + 1.0)) < 1.0e-6,
                    "expected hover altitude groundY + 1.0=" + (groundY + 1.0) + ", got " + inst.posY);

            test.runAfterDelay(22, () -> {
                test.assertTrue(cow.getHealth() <= startHp - 3.0,
                        "void_orb_drop dealt 3.0 damage pulse inside 3-block pull radius");
                double beforeDist = Math.hypot(cowStartPos.x - inst.posX, cowStartPos.z - inst.posZ);
                double afterDist = Math.hypot(cow.getX() - inst.posX, cow.getZ() - inst.posZ);
                test.assertTrue(cow.tickCount > 0, "expected target cow to tick under FORCED chunk ticket, got tickCount=" + cow.tickCount);
                test.assertTrue(afterDist < beforeDist,
                        "void_orb_drop pulled target inward (" + beforeDist + " -> " + afterDist
                                + ", inst=" + inst.posX + "," + inst.posY + "," + inst.posZ
                                + " stage=" + inst.stage().id() + " tickCount=" + cow.tickCount
                                + " vel=" + cow.getDeltaMovement() + " hp=" + cow.getHealth() + ")");
                test.succeed();
            });
        });
    }

    private static void onKillTransitionsAndReloadInspectWork(GameTestHelper test) {
        var player = setupArena(test, "OnKillTest");
        var victim = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 8, 4);
        victim.setHealth(4.0F);
        var neighbor = test.spawnWithNoFreeWill(EntityType.COW, 3, 8, 4);
        Vec3 victimPos = victim.getBoundingBox().getCenter();
        double neighborStartHp = neighbor.getHealth();

        SkillSpec killChain = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:kill_chain_gt",
                  "cooldown_ticks": 10,
                  "stages": [
                    {
                      "id": "lance",
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 2.0, "max_range": 16.0, "hit_radius": 0.5 },
                      "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                      "effects": { "damage": 20.0 },
                      "transitions": { "on_kill": { "to": "aftershock", "signal": "aftershock" } }
                    },
                    {
                      "id": "aftershock",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.5 },
                      "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 20, "interval_ticks": 5 },
                      "effects": { "damage": 4.0 }
                    }
                  ],
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);

        test.assertTrue(EngineServerRuntime.castDirect(player, killChain, 0.0), "kill_chain_gt cast succeeds");
        var st = EngineServerRuntime.state(test.getLevel().getServer());
        test.runAfterDelay(6, () -> {
            test.assertTrue(!victim.isAlive() || victim.isRemoved(), "lance killed zombie victim");
            StageInstance inst = st.activeStages.stream()
                    .filter(s -> player.getUUID().equals(s.casterUuid) && "runrender:kill_chain_gt".equals(s.spec.id()))
                    .findFirst().orElse(null);
            test.assertTrue(inst != null, "on_kill stage active after kill");
            test.assertTrue("aftershock".equals(inst.stage().id()),
                    "expected aftershock stage, got " + inst.stage().id());
            test.assertTrue(Math.abs(inst.posX - victimPos.x) < 0.75 && Math.abs(inst.posZ - victimPos.z) < 0.75,
                    "aftershock anchored at killed victim center");

            test.runAfterDelay(8, () -> {
                test.assertTrue(neighbor.getHealth() <= neighborStartHp - 4.0,
                        "aftershock pulse damaged adjacent cow (" + neighbor.getHealth() + " vs " + neighborStartHp + ")");

                var reloadRes = SkillCatalog.reloadFromServer(test.getLevel().getServer());
                test.assertTrue(reloadRes.errors().isEmpty(), "SkillCatalog.reloadFromServer succeeded without errors");
                test.assertTrue(reloadRes.skillCount() > 0, "SkillCatalog.reloadFromServer loaded skills");
                var lines = SkillCommands.formatInspectLines(SkillCatalog.get("runrender:void_orb_drop_gt"));
                test.assertTrue(lines.size() >= 3 && lines.getFirst().contains("runrender:void_orb_drop_gt"),
                        "SkillCommands.formatInspectLines formats void_orb_drop_gt");
                test.succeed();
            });
        });
    }

    private static void shieldBucketsSelfFilterAndContextExclude(GameTestHelper test) {
        var level = test.getLevel();
        var player = setupArena(test, "ShieldSelfTest");
        player.setHealth(12.0F);
        var zombie = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 8, 3);
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 2, 8, 3);
        double zombieHpBefore = zombie.getHealth();
        double cowHpBefore = cow.getHealth();

        SkillSpec selfShield = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:self_shield_gt",
                  "target_filter": { "mode": "SELF_ONLY" },
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 2.0 },
                    "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 20, "interval_ticks": 20 },
                    "effects": { "damage": 0.0 }
                  },
                  "on_hit_statuses": [
                    { "id": "runrender:arcane_barrier", "kind": "SHIELD", "duration_ticks": 80, "potency": 8.0 }
                  ],
                  "vfx": { "asset": "runrender:aegis_ward" }
                }
                """);

        SkillSpec excludeChain = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:exclude_trigger_gt",
                  "stages": [
                    {
                      "id": "lance",
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 2.0, "max_range": 16.0, "hit_radius": 0.4 },
                      "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                      "effects": { "damage": 3.0 },
                      "transitions": { "on_entity_hit": { "to": "echo", "exclude_trigger_target": true } }
                    },
                    {
                      "id": "echo",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 10, "interval_ticks": 5 },
                      "effects": { "damage": 4.0 }
                    }
                  ],
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);

        test.assertTrue(EngineServerRuntime.castDirect(player, selfShield, 0.0), "self_shield cast succeeds");
        test.assertTrue(EngineServerRuntime.castDirect(player, excludeChain, 0.0), "exclude_trigger cast succeeds");
        var st = EngineServerRuntime.state(level.getServer());

        test.runAfterDelay(6, () -> {
            long now = level.getGameTime();
            // 1) SELF_ONLY applied SHIELD status without modifying vanilla AbsorptionAmount!
            test.assertValueEqual((double) player.getAbsorptionAmount(), 0.0, "SHIELD no longer overrides vanilla absorption");
            test.assertValueEqual(st.status.shieldPotency(player.getUUID(), now), 8.0, "SELF_ONLY pulse applied 8.0 SHIELD");

            // 2) Normal melee attack absorbed fully (5.0 <= 8.0), leaving 3.0 shield and full 12.0 HP!
            player.invulnerableTime = 0;
            test.assertTrue(!player.hurtServer(level, level.damageSources().mobAttack(zombie), 5.0F),
                    "first 5.0 attack canceled by SHIELD");
            test.assertValueEqual(player.getHealth(), 12.0F, "health intact after full shield absorb");
            test.assertValueEqual(st.status.shieldPotency(player.getUUID(), now), 3.0, "3.0 shield remaining");

            // 3) Second 5.0 attack breaks shield and passes 2.0 damage through to health!
            player.invulnerableTime = 0;
            test.assertTrue(player.hurtServer(level, level.damageSources().mobAttack(zombie), 5.0F),
                    "overflow damage passes through broken shield");
            test.assertTrue(player.getHealth() < 12.0F && player.getHealth() >= 9.9F,
                    "overflow reduced HP by ~2.0 (got " + player.getHealth() + ")");
            test.assertValueEqual(st.status.shieldPotency(player.getUUID(), now), 0.0, "shield exhausted");

            // 4) BYPASSES_INVULNERABILITY bypasses SHIELD cleanly!
            st.status.apply(player.getUUID(), player.getUUID(),
                    selfShield.statuses().onHit().getFirst(), now);
            player.invulnerableTime = 0;
            player.hurtServer(level, level.damageSources().genericKill(), 2.0F);
            test.assertValueEqual(st.status.shieldPotency(player.getUUID(), now), 8.0,
                    "genericKill bypassed SHIELD without consuming shield bucket");

            // 5) exclude_trigger_target: zombie took ONLY lance (3.0), while adjacent cow took echo (4.0)!
            test.assertTrue(Math.abs((zombieHpBefore - zombie.getHealth()) - 3.0) < 0.01,
                    "trigger zombie excluded from echo stage damage (dmg=" + (zombieHpBefore - zombie.getHealth()) + ")");
            test.assertTrue(cow.getHealth() <= cowHpBefore - 4.0,
                    "adjacent cow hit by echo stage damage (hp=" + cow.getHealth() + ")");
            test.succeed();
        });
    }

    private static void package2AComposability(GameTestHelper test) {
        var level = test.getLevel();
        forceArenaChunks(test);
        for (int x = -2; x <= 20; x++) {
            for (int z = -2; z <= 28; z++) {
                test.setBlock(new BlockPos(x, 49, z), Blocks.STONE);
            }
        }

        // Lane 1 (x = 0): Ally AMPLIFY gate + bolt
        var ampCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2AAmpCaster"));
        ampCaster.connection.markClientLoaded();
        ampCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 50, 0))));
        ampCaster.setYRot(0.0F); ampCaster.yRotO = 0.0F; ampCaster.setYHeadRot(0.0F);
        var ampZombie = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 50, 7);
        double ampZombieBefore = ampZombie.getHealth();

        // Lane 2 (x = 16): RING + ORBIT blades around caster
        var orbitCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2AOrbitCaster"));
        orbitCaster.connection.markClientLoaded();
        orbitCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(16, 50, 0))));
        orbitCaster.setYRot(0.0F); orbitCaster.yRotO = 0.0F; orbitCaster.setYHeadRot(0.0F);
        var orbitCow = test.spawnWithNoFreeWill(EntityType.COW, 16, 50, 2);
        double orbitCowBefore = orbitCow.getHealth();

        // Lane 3 (x = 7): Hostile REFLECT wall + transfer_ownership back onto zombie behind attacker
        var reflectOwner = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2AReflectOwner"));
        reflectOwner.connection.markClientLoaded();
        reflectOwner.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(7, 50, 1))));
        reflectOwner.setYRot(0.0F); reflectOwner.yRotO = 0.0F; reflectOwner.setYHeadRot(0.0F);
        var hostileShooter = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2AHostileShooter"));
        hostileShooter.connection.markClientLoaded();
        hostileShooter.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(7, 50, 7))));
        hostileShooter.setYRot(180.0F); hostileShooter.yRotO = 180.0F; hostileShooter.setYHeadRot(180.0F);
        var reflectZombie = test.spawnWithNoFreeWill(EntityType.HUSK, 7, 50, 9);
        double reflectZombieBefore = reflectZombie.getHealth();

        // Lane 4 (z = 24): Chain lightning hopping entity(x=0) -> tagged pylon(x=4) -> distant entity(x=7)
        var relayCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2ARelayCaster"));
        relayCaster.connection.markClientLoaded();
        relayCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(4, 50, 20))));
        relayCaster.setYRot(0.0F); relayCaster.yRotO = 0.0F; relayCaster.setYHeadRot(0.0F);
        var chainMob1 = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 50, 24);
        var chainMob2 = test.spawnWithNoFreeWill(EntityType.HUSK, 7, 50, 24);
        double cm1Before = chainMob1.getHealth();
        double cm2Before = chainMob2.getHealth();

        SkillSpec ampWall = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:amp_wall_gt",
                  "stage": {
                    "stage_tags": ["boost_gate"],
                    "motion": { "mode": "WALL_FRAME", "cast_distance": 3.0, "wall_width": 3.0, "wall_height": 3.0, "half_thickness": 0.65 },
                    "detector": { "shape": "ORIENTED_WALL" },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 0, "hold_ticks": 40, "fall_ticks": 5, "interval_ticks": 10 },
                    "interactions": [
                      { "id": "amp_ally", "relation": "ALLY", "target_tags": ["projectile"], "action": "AMPLIFY", "damage_multiplier": 1.5, "speed_multiplier": 1.25 }
                    ]
                  },
                  "vfx": { "asset": "runrender:bastion_wall" }
                }
                """);

        SkillSpec reflectWall = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:reflect_wall_gt",
                  "stage": {
                    "stage_tags": ["mirror_wall"],
                    "motion": { "mode": "WALL_FRAME", "cast_distance": 3.0, "wall_width": 3.0, "wall_height": 3.0, "half_thickness": 0.65 },
                    "detector": { "shape": "ORIENTED_WALL" },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 0, "hold_ticks": 40, "fall_ticks": 5, "interval_ticks": 10 },
                    "interactions": [
                      { "id": "mirror_bounce", "relation": "HOSTILE", "target_tags": ["projectile"], "action": "REFLECT", "transfer_ownership": true }
                    ]
                  },
                  "vfx": { "asset": "runrender:bastion_wall" }
                }
                """);

        SkillSpec bolt = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:bolt_gt",
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.0, "max_range": 20.0, "hit_radius": 0.5 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec orbitBlades = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:orbit_blades_gt",
                  "stage": {
                    "spawn_pattern": { "mode": "RING", "count": 3, "radius": 2.0 },
                    "motion": { "mode": "ORBIT", "anchor": "CASTER", "start_radius": 2.0, "end_radius": 2.0, "angular_speed_deg_per_sec": 360.0, "height_offset": 0.8, "hit_radius": 0.9 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 1.1 },
                    "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 30, "interval_ticks": 2 },
                    "effects": { "damage": 2.0 }
                  },
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);

        SkillSpec pylon = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:pylon_gt",
                  "stage": {
                    "stage_tags": ["pylon"],
                    "motion": { "mode": "STATIONARY", "cast_range": 4.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.6 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 60, "interval_ticks": 20 },
                    "effects": { "damage": 0.0 }
                  },
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);

        SkillSpec chainViaPylon = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:chain_pylon_gt",
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 14.0, "hit_radius": 0.5 },
                    "detector": {
                      "shape": "POINT_SPHERE",
                      "radius": 0.0,
                      "chain": {
                        "range": 6.0,
                        "damage_multiplier": 0.5,
                        "max_hops": 3,
                        "chain_stage_tags": ["pylon"],
                        "chain_stage_relation": "ALLY"
                      }
                    },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        test.assertTrue(EngineServerRuntime.castDirect(ampCaster, ampWall, 0.0), "amp wall cast");
        test.assertTrue(EngineServerRuntime.castDirect(orbitCaster, orbitBlades, 0.0), "ring orbit cast");
        test.assertTrue(EngineServerRuntime.castDirect(reflectOwner, reflectWall, 0.0), "reflect wall cast");
        test.assertTrue(EngineServerRuntime.castDirect(relayCaster, pylon, 0.0), "pylon cast");

        test.runAfterDelay(2, () -> {
            test.assertTrue(EngineServerRuntime.castDirect(ampCaster, bolt, 0.0), "amp bolt cast");
            test.assertTrue(EngineServerRuntime.castDirect(hostileShooter, bolt, 0.0), "hostile bolt cast toward reflect wall");

            relayCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 50, 21))));
            test.assertTrue(EngineServerRuntime.castDirect(relayCaster, chainViaPylon, 0.0), "chain bolt cast");

            test.runAfterDelay(20, () -> {
                double ampDmg = ampZombieBefore - ampZombie.getHealth();
                double orbitDmg = orbitCowBefore - orbitCow.getHealth();
                double reflectDmg = reflectZombieBefore - reflectZombie.getHealth();
                double cm1Dmg = cm1Before - chainMob1.getHealth();
                double cm2Dmg = cm2Before - chainMob2.getHealth();

                test.assertTrue(Math.abs(ampDmg - 6.0) < 0.05,
                        "AMPLIFY wall boosted 4.0 projectile by 1.5x to 6.0 (actual=" + ampDmg + ")");
                test.assertTrue(orbitDmg >= 2.0,
                        "RING + ORBIT damaged nearby cow (orbitDmg=" + orbitDmg + ")");
                test.assertTrue(Math.abs(reflectDmg - 4.0) < 0.05,
                        "REFLECT wall bounced projectile back onto reflectZombie for 4.0 (reflectDmg=" + reflectDmg + ")");
                test.assertTrue(Math.abs(cm1Dmg - 4.0) < 0.05,
                        "Primary chain zombie took 4.0 (actual=" + cm1Dmg + ")");
                test.assertTrue(Math.abs(cm2Dmg - 1.0) < 0.05,
                        "Distant zombie took 1.0 (4.0 * 0.5 * 0.5) chained through tagged pylon stage (actual=" + cm2Dmg + ")");
                test.succeed();
            });
        });
    }

    private static void package2B1DisplacementReactions(GameTestHelper test) {
        var level = test.getLevel();
        forceArenaChunks(test);
        for (int x = -4; x <= 24; x++) {
            for (int z = -4; z <= 26; z++) {
                test.setBlock(new BlockPos(x, 27, z), Blocks.STONE);
            }
        }

        // Lane A (x = 0): PUSH -> on_wall_slam into 3-block tall stone wall at z = 7
        for (int wx = -1; wx <= 1; wx++) {
            for (int wy = 28; wy <= 30; wy++) {
                test.setBlock(new BlockPos(wx, wy, 7), Blocks.STONE);
            }
        }
        var pushWallCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1WallCaster"));
        pushWallCaster.connection.markClientLoaded();
        pushWallCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 28, 0))));
        pushWallCaster.setYRot(0.0F); pushWallCaster.yRotO = 0.0F; pushWallCaster.setYHeadRot(0.0F);
        var wallVictim = test.spawn(EntityType.HUSK, 0, 28, 5);
        wallVictim.goalSelector.removeAllGoals(g -> true);
        wallVictim.targetSelector.removeAllGoals(g -> true);
        double wallVictimBefore = wallVictim.getHealth();

        // Lane B (x = 8): PUSH -> on_wall_slam into enemy WallFrame -> slam_follow_up_stage AoE
        var barrierCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1BarrierCaster"));
        barrierCaster.connection.markClientLoaded();
        barrierCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(8, 28, 8))));
        barrierCaster.setYRot(180.0F); barrierCaster.yRotO = 180.0F; barrierCaster.setYHeadRot(180.0F);
        var wfSlamCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1WfSlamCaster"));
        wfSlamCaster.connection.markClientLoaded();
        wfSlamCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(8, 28, 0))));
        wfSlamCaster.setYRot(0.0F); wfSlamCaster.yRotO = 0.0F; wfSlamCaster.setYHeadRot(0.0F);
        var wfVictim = test.spawn(EntityType.HUSK, 8, 28, 4);
        wfVictim.goalSelector.removeAllGoals(g -> true);
        wfVictim.targetSelector.removeAllGoals(g -> true);
        var wfNeighbor = test.spawnWithNoFreeWill(EntityType.HUSK, 10, 28, 6);
        double wfVictimBefore = wfVictim.getHealth();
        double wfNeighborBefore = wfNeighbor.getHealth();

        // Lane C1 (x = 15, z = 2..6): Blocked SWAP against tight 1-wide corridor walls
        for (int wy = 28; wy <= 31; wy++) {
            test.setBlock(new BlockPos(14, wy, 2), Blocks.STONE);
            test.setBlock(new BlockPos(16, wy, 2), Blocks.STONE);
            test.setBlock(new BlockPos(14, wy, 3), Blocks.STONE);
            test.setBlock(new BlockPos(16, wy, 3), Blocks.STONE);
        }
        test.setBlock(new BlockPos(15, 30, 2), Blocks.STONE);
        var swapBlockedCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1SwapBlocked"));
        swapBlockedCaster.connection.markClientLoaded();
        swapBlockedCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(15, 28, 2))));
        swapBlockedCaster.setYRot(0.0F); swapBlockedCaster.yRotO = 0.0F; swapBlockedCaster.setYHeadRot(0.0F);
        var ravager = test.spawnWithNoFreeWill(EntityType.RAVAGER, 15, 28, 6);
        Vec3 blockedCasterStart = swapBlockedCaster.position();
        Vec3 ravagerStart = ravager.position();

        // Lane C2 (x = 15 & x = 20, z = 16..20): Open BLINK_BEHIND and open SWAP
        var blinkCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1BlinkCaster"));
        blinkCaster.connection.markClientLoaded();
        blinkCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(15, 28, 16))));
        blinkCaster.setYRot(0.0F); blinkCaster.yRotO = 0.0F; blinkCaster.setYHeadRot(0.0F);
        var blinkTarget = test.spawnWithNoFreeWill(EntityType.HUSK, 15, 28, 19);
        blinkTarget.setYRot(180.0F); blinkTarget.yRotO = 180.0F; blinkTarget.setYHeadRot(180.0F);

        var swapOpenCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1SwapOpen"));
        swapOpenCaster.connection.markClientLoaded();
        swapOpenCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(20, 28, 16))));
        swapOpenCaster.setYRot(0.0F); swapOpenCaster.yRotO = 0.0F; swapOpenCaster.setYHeadRot(0.0F);
        var swapTarget = test.spawnWithNoFreeWill(EntityType.HUSK, 20, 28, 20);
        Vec3 swapCasterStart = swapOpenCaster.position();
        Vec3 swapTargetStart = swapTarget.position();

        // Lane D (x = 0, z = 18..22): StatusReaction (shatter_gt prio 20 beats shatter_low_gt prio 5)
        var reactCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B1ReactCaster"));
        reactCaster.connection.markClientLoaded();
        reactCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 28, 16))));
        reactCaster.setYRot(0.0F); reactCaster.yRotO = 0.0F; reactCaster.setYHeadRot(0.0F);
        var reactPrimary = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 28, 20);
        var reactAdjacent = test.spawnWithNoFreeWill(EntityType.HUSK, 2, 28, 20);
        double reactPrimaryBefore = reactPrimary.getHealth();
        double reactAdjBefore = reactAdjacent.getHealth();

        SkillSpec slamPushSkill = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:slam_push_gt",
                  "stages": [
                    {
                      "id": "bolt",
                      "max_active_per_server": 64,
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 12.0, "hit_radius": 0.6 },
                      "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                      "effects": { "damage": 2.0 }
                    },
                    {
                      "id": "slam_pulse",
                      "max_active_per_server": 64,
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.5 },
                      "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 8, "interval_ticks": 10 },
                      "effects": { "damage": 4.0 }
                    }
                  ],
                  "displacements": [
                    {
                      "id": "shove",
                      "trigger": "ON_ENTITY_HIT",
                      "target_role": "TARGET",
                      "mode": "PUSH",
                      "direction_source": "STAGE_AIM",
                      "strength": 1.6,
                      "lift": 0.08,
                      "respect_knockback_resistance": false,
                      "on_wall_slam": {
                        "enabled": true,
                        "min_horizontal_speed": 0.3,
                        "damage": 5.0,
                        "follow_up_stage": "slam_pulse",
                        "track_ticks": 20,
                        "statuses": [
                          { "id": "runrender:wall_stun", "kind": "STUN", "duration_ticks": 45 }
                        ]
                      }
                    }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec enemyWall = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:enemy_wall_gt",
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "WALL_FRAME", "cast_distance": 2.0, "wall_width": 3.5, "wall_height": 3.5, "half_thickness": 0.65 },
                    "detector": { "shape": "ORIENTED_WALL" },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 0, "hold_ticks": 40, "fall_ticks": 5, "interval_ticks": 10 },
                    "effects": { "damage": 0.0 }
                  },
                  "vfx": { "asset": "runrender:bastion_wall" }
                }
                """);

        SkillSpec blinkBehindSkill = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:blink_behind_gt",
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 10.0, "hit_radius": 0.6 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 0.0 }
                  },
                  "displacements": [
                    { "id": "blink", "trigger": "ON_ENTITY_HIT", "target_role": "CASTER", "mode": "BLINK_BEHIND", "behind_distance": 1.5 }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec swapSkill = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:swap_gt",
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 10.0, "hit_radius": 0.6 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 0.0 }
                  },
                  "displacements": [
                    { "id": "swap", "trigger": "ON_ENTITY_HIT", "target_role": "TARGET", "mode": "SWAP" }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec frostPrimer = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:frost_primer_gt",
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 10.0, "hit_radius": 0.6 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 1.0 }
                  },
                  "on_hit_statuses": [
                    { "id": "runrender:frost_tag", "kind": "SLOW", "duration_ticks": 60, "potency": 0.2, "tags": ["frost"] }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec burnDetonator = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:burn_detonator_gt",
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 10.0, "hit_radius": 0.6 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 1.0 }
                  },
                  "on_hit_statuses": [
                    { "id": "runrender:burn_tag", "kind": "DOT", "duration_ticks": 60, "tick_interval_ticks": 20, "potency": 1.0, "tags": ["burn"] }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        test.assertTrue(EngineServerRuntime.castDirect(barrierCaster, enemyWall, 0.0), "enemy wall spawned");
        test.assertTrue(EngineServerRuntime.castDirect(pushWallCaster, slamPushSkill, 0.0), "wall slam push cast");
        test.assertTrue(EngineServerRuntime.castDirect(wfSlamCaster, slamPushSkill, 0.0), "wallframe slam push cast");
        test.assertTrue(EngineServerRuntime.castDirect(swapBlockedCaster, swapSkill, 0.0), "blocked swap cast");
        test.assertTrue(EngineServerRuntime.castDirect(blinkCaster, blinkBehindSkill, 0.0), "blink behind cast");
        test.assertTrue(EngineServerRuntime.castDirect(swapOpenCaster, swapSkill, 0.0), "open swap cast");
        test.assertTrue(EngineServerRuntime.castDirect(reactCaster, frostPrimer, 0.0), "frost primer cast");

        var st = EngineServerRuntime.state(level.getServer());
        test.runAfterDelay(15, () -> {
            double afterFrostDmg = reactPrimaryBefore - reactPrimary.getHealth();
            int preBurnInvTime = reactPrimary.invulnerableTime;
            test.assertTrue(EngineServerRuntime.castDirect(reactCaster, burnDetonator, 0.0), "burn detonator cast");

            test.runAfterDelay(12, () -> {
                long now = level.getGameTime();
                double reactPrimaryDmg = reactPrimaryBefore - reactPrimary.getHealth();

                // Lane A assertions: stone wall slam
                double wallVictimDmg = wallVictimBefore - wallVictim.getHealth();
                test.assertTrue(wallVictimDmg >= 6.9,
                        "Expected bolt(2.0) + wall slam(5.0) >= 7.0 on wallVictim, got " + wallVictimDmg);
                test.assertTrue(st.status.isStunned(wallVictim.getUUID(), now),
                        "Expected wall_stun status applied on stone wall slam");

                // Lane B assertions: enemy WallFrame slam + follow_up_stage AoE
                double wfVictimDmg = wfVictimBefore - wfVictim.getHealth();
                double wfNeighborDmg = wfNeighborBefore - wfNeighbor.getHealth();
                test.assertTrue(wfVictimDmg >= 6.9,
                        "Expected bolt(2.0) + wallframe slam(5.0) >= 7.0 on wfVictim, got " + wfVictimDmg);
                test.assertTrue(wfNeighborDmg >= 3.9,
                        "Expected slam_follow_up_stage AoE(4.0) on adjacent husk, got " + wfNeighborDmg);

                // Lane C assertions: blocked SWAP aborted cleanly; open BLINK_BEHIND & SWAP succeeded
                test.assertTrue(swapBlockedCaster.position().distanceTo(blockedCasterStart) < 0.05
                                && ravager.position().distanceTo(ravagerStart) < 0.05,
                        "Expected blocked SWAP in narrow corridor to abort cleanly (casterDelta="
                                + swapBlockedCaster.position().distanceTo(blockedCasterStart)
                                + ", ravagerDelta=" + ravager.position().distanceTo(ravagerStart) + ")");
                test.assertTrue(blinkCaster.position().z > blinkTarget.position().z + 0.8,
                        "Expected BLINK_BEHIND caster behind target (casterZ=" + blinkCaster.position().z
                                + ", targetZ=" + blinkTarget.position().z + ")");
                test.assertTrue(swapOpenCaster.position().distanceTo(swapTargetStart) < 0.5
                                && swapTarget.position().distanceTo(swapCasterStart) < 0.5,
                        "Expected open SWAP to exchange caster and target positions");

                // Lane D assertions: shatter_gt (prio 20) over shatter_low_gt (prio 5)
                double reactAdjDmg = reactAdjBefore - reactAdjacent.getHealth();
                test.assertTrue(reactPrimaryDmg >= 7.9,
                        "Expected frost(1.0) + burn(1.0) + shatter_gt reaction(6.0) >= 8.0 on reactPrimary, got " + reactPrimaryDmg
                                + " (afterFrost=" + afterFrostDmg + ", preBurnInvTime=" + preBurnInvTime + ", tickCount=" + reactPrimary.tickCount + ")");
                test.assertTrue(Math.abs(reactAdjDmg - 3.0) < 0.1,
                        "Expected shatter_gt AoE 3.0 (not shatter_low_gt 1.0) on adjacent husk, got " + reactAdjDmg);
                test.assertTrue(st.status.isStunned(reactPrimary.getUUID(), now),
                        "Expected shatter_gt STUN applied to reactPrimary");
                test.assertTrue(st.status.markStacks(reactPrimary.getUUID(), "runrender:frost_tag", now) == 0
                                && st.status.markStacks(reactPrimary.getUUID(), "runrender:burn_tag", now) == 0,
                        "Expected BOTH frost_tag and burn_tag consumed by shatter_gt");

                test.succeed();
            });
        });
    }

    private static void package2B2CombatFlow(GameTestHelper test) {
        var level = test.getLevel();
        forceArenaChunks(test);
        for (int x = -4; x <= 28; x++) {
            for (int z = -4; z <= 28; z++) {
                test.setBlock(new BlockPos(x, 70, z), Blocks.STONE);
            }
        }

        // Lane A1 (x = 0): bypass_vanilla_iframes=true allows two rapid hits 2 ticks apart
        var bypassCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2BypassCaster"));
        bypassCaster.connection.markClientLoaded();
        bypassCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 71, 0))));
        bypassCaster.setYRot(0.0F); bypassCaster.yRotO = 0.0F; bypassCaster.setYHeadRot(0.0F);
        var bypassHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 71, 4);
        double bypassBefore = bypassHusk.getHealth();

        // Lane A2 (x = 6): hit_icd_ticks=8 throttles 2-tick periodic zone over 12 ticks (first hit + next eligible >= t+8 -> 2 hits)
        var icdCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2IcdCaster"));
        icdCaster.connection.markClientLoaded();
        icdCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(6, 71, 0))));
        icdCaster.setYRot(0.0F); icdCaster.yRotO = 0.0F; icdCaster.setYHeadRot(0.0F);
        var icdHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 6, 71, 3);
        double icdBefore = icdHusk.getHealth();

        // Lane B (x = 12): ComboChain + 4-tick server input buffer + window expiry cooldown
        var comboCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2ComboCaster"));
        comboCaster.connection.markClientLoaded();
        comboCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(12, 71, 0))));
        comboCaster.setYRot(0.0F); comboCaster.yRotO = 0.0F; comboCaster.setYHeadRot(0.0F);
        var comboHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 12, 71, 5);
        double comboBefore = comboHusk.getHealth();

        // Lane C (x = 18): TOGGLE aura keeps running in background after [G] switchSkill
        var toggleCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2ToggleCaster"));
        toggleCaster.connection.markClientLoaded();
        toggleCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(18, 71, 0))));
        toggleCaster.setYRot(0.0F); toggleCaster.yRotO = 0.0F; toggleCaster.setYHeadRot(0.0F);
        var toggleHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 18, 71, 2);
        double toggleBefore = toggleHusk.getHealth();

        // Lane D (x = 24): CHANNEL interrupted by RELEASE (z=0), STUN (z=10), and [G] switch (z=20)
        var chanRelCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2ChanRel"));
        chanRelCaster.connection.markClientLoaded();
        chanRelCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(24, 71, 0))));
        chanRelCaster.setYRot(0.0F); chanRelCaster.yRotO = 0.0F; chanRelCaster.setYHeadRot(0.0F);
        var chanRelHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 24, 71, 4);
        double chanRelBefore = chanRelHusk.getHealth();

        var chanStunCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2ChanStun"));
        chanStunCaster.connection.markClientLoaded();
        chanStunCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(24, 71, 10))));
        chanStunCaster.setYRot(0.0F); chanStunCaster.yRotO = 0.0F; chanStunCaster.setYHeadRot(0.0F);
        test.spawnWithNoFreeWill(EntityType.HUSK, 24, 71, 14);

        var chanSwitchCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2ChanSwitch"));
        chanSwitchCaster.connection.markClientLoaded();
        chanSwitchCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(24, 71, 20))));
        chanSwitchCaster.setYRot(0.0F); chanSwitchCaster.yRotO = 0.0F; chanSwitchCaster.setYHeadRot(0.0F);
        test.spawnWithNoFreeWill(EntityType.HUSK, 24, 71, 24);

        // Lane E (x = 0, z = 14): CastPhaseSpec lock_move/lock_aim/lock_cast + TTL expiration
        var lockCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg2B2LockCaster"));
        lockCaster.connection.markClientLoaded();
        lockCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 71, 14))));
        lockCaster.setYRot(0.0F); lockCaster.yRotO = 0.0F; lockCaster.setYHeadRot(0.0F);

        SkillSpec bypassBolt = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:bypass_bolt_gt",
                  "cooldown_ticks": 0,
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 2.0, "max_range": 10.0, "hit_radius": 0.6 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                    "effects": { "damage": 3.0, "knockback_strength": 0.0, "knockback_lift": 0.0, "bypass_vanilla_iframes": true }
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillSpec icdZone = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "runrender:icd_zone_gt",
                  "cooldown_ticks": 0,
                  "stage": {
                    "max_active_per_server": 64,
                    "motion": { "mode": "STATIONARY", "cast_range": 3.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 2.5 },
                    "cadence": { "mode": "PERIODIC", "initial_pulse_delay_ticks": 0, "duration_ticks": 12, "interval_ticks": 2 },
                    "effects": { "damage": 3.0, "bypass_vanilla_iframes": true, "hit_icd_ticks": 8 }
                  },
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);

        SkillSpec comboSpec = SkillCatalog.get("runrender:combo_gt");
        SkillSpec toggleSpec = SkillCatalog.get("runrender:toggle_aura_gt");
        SkillSpec channelSpec = SkillCatalog.get("runrender:channel_beam_gt");
        SkillSpec lockSpec = SkillCatalog.get("runrender:locked_slam_gt");
        test.assertTrue(comboSpec != null && toggleSpec != null && channelSpec != null && lockSpec != null,
                "2B-2 GameTest datapack skills loaded");

        var st = EngineServerRuntime.state(level.getServer());
        Identifier lockModId = Identifier.fromNamespaceAndPath("runrender", "cast_lock_move_scale");

        test.assertTrue(EngineServerRuntime.castDirect(bypassCaster, bypassBolt, 0.0), "bypass bolt #1");
        test.assertTrue(EngineServerRuntime.castDirect(icdCaster, icdZone, 0.0), "icd zone");
        test.assertTrue(EngineHudSync.catalogOption(comboSpec).dynamicEnergyCost(),
                "Combo 5 → 0 → 5 has no single fixed catalog price");
        EngineServerRuntime.handleInput(comboCaster,
                new EnginePayloads.SkillInput(comboSpec.id(), EnginePayloads.InputAction.PRESS, 1));
        test.assertTrue(st.sentDocks.get(comboCaster.getUUID()).activeSlots().stream().anyMatch(slot ->
                        slot.skillId().equals(comboSpec.id()) && slot.comboStep() == 1 && slot.energyCost() == 0.0),
                "Dock previews the free second combo step instead of the root cost");
        EngineServerRuntime.handleInput(toggleCaster,
                new EnginePayloads.SkillInput(toggleSpec.id(), EnginePayloads.InputAction.PRESS, 1));
        EngineServerRuntime.handleInput(chanRelCaster,
                new EnginePayloads.SkillInput(channelSpec.id(), EnginePayloads.InputAction.PRESS, 1));
        EngineServerRuntime.handleInput(chanStunCaster,
                new EnginePayloads.SkillInput(channelSpec.id(), EnginePayloads.InputAction.PRESS, 1));
        EngineServerRuntime.handleInput(chanSwitchCaster,
                new EnginePayloads.SkillInput(channelSpec.id(), EnginePayloads.InputAction.PRESS, 1));
        EngineServerRuntime.handleInput(lockCaster,
                new EnginePayloads.SkillInput(lockSpec.id(), EnginePayloads.InputAction.PRESS, 1));

        test.runAfterDelay(1, () -> {
            // Lane E active lock check at t=1
            var activeLock = st.controlLocks.get(lockCaster.getUUID());
            test.assertTrue(activeLock != null, "Expected active ControlLockState on lockCaster at t=1");
            int expectedMask = CastPhaseSpec.LOCK_MOVE_BIT | CastPhaseSpec.LOCK_AIM_BIT | CastPhaseSpec.LOCK_CAST_BIT;
            test.assertValueEqual(expectedMask, activeLock.lockMask(), "ControlLock bitmask");
            test.assertTrue(lockCaster.getAttribute(Attributes.MOVEMENT_SPEED).getModifier(lockModId) != null,
                    "Expected cast_lock_move_scale attribute modifier while lock_move active");
            var syncedHud = st.sentHuds.get(lockCaster.getUUID());
            test.assertTrue(syncedHud != null && syncedHud.controlLockMask() == expectedMask
                            && syncedHud.controlLockDurationTicks() == 10,
                    "Expected HudSync to carry controlLockMask=7 and duration=10");

            test.runAfterDelay(1, () -> {
                // t=2: fire 2nd bypass bolt, buffer step 1 of combo (stepCooldown=5 -> 3 remaining <= 4),
                // and switch [G] skill on toggleCaster while toggle_aura_gt stays active in background
                test.assertTrue(EngineServerRuntime.castDirect(bypassCaster, bypassBolt, 0.0), "bypass bolt #2");

                long nowT2 = level.getGameTime();
                test.assertValueEqual(0L, EngineServerRuntime.cooldownRemaining(comboCaster.getUUID(), comboSpec.id(), nowT2),
                        "Open combo step 0 must not start full cooldown yet");
                EngineServerRuntime.handleInput(comboCaster,
                        new EnginePayloads.SkillInput(comboSpec.id(), EnginePayloads.InputAction.PRESS, 2));
                test.assertTrue(st.bufferedPresses.containsKey(comboCaster.getUUID()),
                        "Expected fast combo step 1 press inside 4-tick window to buffer on server");

                test.assertTrue(EngineServerRuntime.selectSkill(toggleCaster, "runrender:child_expr_lance_gt"),
                        "toggleCaster switched [G] to child_expr_lance_gt");
                test.assertTrue(st.sustains.isSustaining(toggleCaster.getUUID(), toggleSpec.id()),
                        "Expected TOGGLE skill to stay running in background after [G] switch");

                test.runAfterDelay(4, () -> {
                    // t=6: interrupt CHANNEL casters via RELEASE, STUN, and skill switch
                    test.assertTrue(st.sustains.isSustaining(chanRelCaster.getUUID(), channelSpec.id()),
                            "chanRelCaster still channeling at t=6");
                    EngineServerRuntime.handleInput(chanRelCaster,
                            new EnginePayloads.SkillInput(channelSpec.id(), EnginePayloads.InputAction.RELEASE, 1));
                    test.assertTrue(!st.sustains.isSustaining(chanRelCaster.getUUID(), channelSpec.id()),
                            "Expected CHANNEL to stop immediately on RELEASE");

                    CombatResolver.applyStatusEntry(st, level, null, null, chanStunCaster,
                            new StatusSpec.Entry("test:gt_stun", StatusSpec.EffectKind.STUN, 10, 20, 0.0, 1, null, ""),
                            level.getGameTime());

                    EngineServerRuntime.selectSkill(chanSwitchCaster, "runrender:child_expr_lance_gt");
                    test.assertTrue(!st.sustains.isSustaining(chanSwitchCaster.getUUID(), channelSpec.id()),
                            "Expected CHANNEL to stop immediately on [G] switch");

                    test.runAfterDelay(6, () -> {
                        // t=12: verify A1, A2, B buffered step 1 hit, C background TOGGLE + manual off, D stun interrupt
                        double bypassDmg = bypassBefore - bypassHusk.getHealth();
                        test.assertTrue(Math.abs(bypassDmg - 6.0) < 0.1,
                                "Expected bypass_vanilla_iframes=true to deliver 3.0+3.0=6.0 across 2 ticks (actual=" + bypassDmg + ")");

                        double icdDmg = icdBefore - icdHusk.getHealth();
                        test.assertTrue(Math.abs(icdDmg - 6.0) < 0.1,
                                "Expected hit_icd_ticks=8 on 2-tick zone over 10 ticks to deal 2*3.0=6.0 (actual=" + icdDmg + ")");

                        double comboDmg = comboBefore - comboHusk.getHealth();
                        test.assertTrue(Math.abs(comboDmg - 5.0) < 0.1,
                                "Expected combo step 0 (2.0) + buffered step 1 (3.0) = 5.0 (actual=" + comboDmg + ")");
                        test.assertTrue(!st.bufferedPresses.containsKey(comboCaster.getUUID()),
                                "Buffered combo press consumed cleanly");
                        test.assertTrue(st.sentDocks.get(comboCaster.getUUID()).activeSlots().stream().anyMatch(slot ->
                                        slot.skillId().equals(comboSpec.id()) && slot.comboStep() == 2 && slot.energyCost() == 5.0),
                                "Dock returns to the paid final step after the free step");

                        double chanRelDmg = chanRelBefore - chanRelHusk.getHealth();
                        test.assertTrue(chanRelDmg >= 3.9,
                                "Expected CHANNEL beam to hit chanRelHusk >= 4.0 before release (actual=" + chanRelDmg + ")");
                        test.assertTrue(!st.sustains.isSustaining(chanStunCaster.getUUID(), channelSpec.id()),
                                "Expected CHANNEL to stop on STUN");

                        double toggleDmg = toggleBefore - toggleHusk.getHealth();
                        test.assertTrue(toggleDmg >= 4.0,
                                "Expected background TOGGLE aura to keep pulsing >= 4.0 after [G] switch (actual=" + toggleDmg + ")");
                        EngineServerRuntime.handleInput(toggleCaster,
                                new EnginePayloads.SkillInput(toggleSpec.id(), EnginePayloads.InputAction.PRESS, 2));
                        test.assertTrue(!st.sustains.isSustaining(toggleCaster.getUUID(), toggleSpec.id()),
                                "Expected second PRESS on toggle_aura_gt to turn TOGGLE off");
                        test.assertTrue(EngineServerRuntime.cooldownRemaining(toggleCaster.getUUID(), toggleSpec.id(), level.getGameTime()) > 0L,
                                "Expected TOGGLE off to start cooldown");

                        test.assertTrue(!st.controlLocks.containsKey(lockCaster.getUUID()),
                                "Expected controlLock to expire cleanly after 10-tick TTL");
                        test.assertTrue(lockCaster.getAttribute(Attributes.MOVEMENT_SPEED).getModifier(lockModId) == null,
                                "Expected cast_lock_move_scale modifier removed on lock expiry");
                        var postLockHud = st.sentHuds.get(lockCaster.getUUID());
                        test.assertTrue(postLockHud != null && postLockHud.controlLockMask() == 0,
                                "Expected HudSync controlLockMask=0 after lock TTL");

                        test.runAfterDelay(15, () -> {
                            // t=27: Lane B combo window (18 ticks from t=5 -> 23) expired & triggered full cooldown.
                            long nowT27 = level.getGameTime();
                            test.assertTrue(st.combos.active(comboCaster.getUUID(), nowT27) == null,
                                    "Expected unfinished combo window to expire by t=27");
                            test.assertTrue(EngineServerRuntime.cooldownRemaining(comboCaster.getUUID(), comboSpec.id(), nowT27) > 0L,
                                    "Expected expired combo window to trigger full cooldown");

                            test.succeed();
                        });
                    });
                });
            });
        });
    }

    private static void sustainWindupLifecycle(GameTestHelper test) {
        var player = setupArena(test, "SustainWindup");
        var level = test.getLevel();
        var st = EngineServerRuntime.state(level.getServer());
        var id = player.getUUID();
        var skillId = "runrender:sustain_windup_gt";
        test.assertTrue(SkillCatalog.get(skillId) != null, "Windup fixture loaded");
        double initialEnergy = st.energy.current(id, level.getGameTime());
        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(skillId, EnginePayloads.InputAction.PRESS, 1));
        var original = st.sustains.active(id);
        test.assertTrue(original != null && original.isPreparing(), "Windup reserves the session");
        test.assertTrue(st.skillPoses.containsKey(id), "Windup owns its PAL cue");

        test.runAfterDelay(4, () -> {
            test.assertTrue(st.sustains.active(id) == original && original.isPreparing(), "No repeat during windup");
            test.assertTrue(st.activeStages.stream().noneMatch(stage -> id.equals(stage.casterUuid)),
                    "No stage exists before activation");
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(skillId, EnginePayloads.InputAction.RELEASE, 1));
            test.assertTrue(!st.pendingWindups.containsKey(id) && st.sustains.active(id) == null
                    && !st.skillPoses.containsKey(id), "Release cancels the pending stage and its PAL cue");
            test.assertTrue(Math.abs(st.energy.current(id, level.getGameTime()) - initialEnergy) < 1e-6,
                    "Release refunds the entry cost");

            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(skillId, EnginePayloads.InputAction.PRESS, 2));
            var current = st.sustains.active(id);
            test.assertTrue(current != null && current != original && current.isPreparing(),
                    "Canceled windup consumed no cooldown/charge");
            test.runAfterDelay(8, () -> {
                test.assertTrue(st.sustains.active(id) == current && current.isPreparing()
                        && st.activeStages.stream().noneMatch(stage -> id.equals(stage.casterUuid)),
                        "Old windup deadline cannot activate replacement");
            });
            test.runAfterDelay(11, () -> {
                test.assertTrue(st.sustains.active(id) == current && !current.isPreparing()
                        && st.activeStages.stream().anyMatch(stage -> id.equals(stage.casterUuid)),
                        "Skill launches only after its own windup");
                test.assertTrue(st.skillPoses.containsKey(id), "Active PAL cue is owned by the cast");
            });
            test.runAfterDelay(18, () -> {
                test.assertTrue(st.sustains.active(id) == null && !st.skillPoses.containsKey(id)
                        && st.activeStages.stream().noneMatch(stage -> id.equals(stage.casterUuid)),
                        "Expiry stops all stages and the owned PAL cue");
                test.succeed();
            });
        });
    }

    private static void directCastWindupOwnership(GameTestHelper test) {
        var player = setupArena(test, "WindupCommand");
        var level = test.getLevel();
        var server = level.getServer();
        var st = EngineServerRuntime.state(server);
        var source = sustainRegressionSource(player);
        var id = player.getUUID();
        String channel = "runrender:sustain_windup_gt";
        String next = "skill cast runrender:windup_active_only_gt";

        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(channel, EnginePayloads.InputAction.PRESS, 1));
        var original = st.sustains.active(id);
        var pending = st.pendingWindups.get(id);
        test.assertTrue(original != null && original.isPreparing() && pending != null, "CHANNEL is winding up");
        double energyBefore = st.energy.current(id, level.getGameTime());
        test.assertValueEqual(0, executePrefixedCommand(server, source, next),
                "A direct command must not replace a pending CHANNEL windup");
        test.assertTrue(st.sustains.active(id) == original && st.pendingWindups.get(id) == pending,
                "The rejected command keeps the original sustain and pending cast paired");
        test.assertTrue(st.energy.current(id, level.getGameTime()) == energyBefore, "No second cast cost");

        test.runAfterDelay(11, () -> test.assertTrue(st.sustains.active(id) == original && !original.isPreparing(),
                "The original CHANNEL still activates normally"));
        test.runAfterDelay(18, () -> {
            test.assertTrue(st.sustains.active(id) == null && !st.pendingWindups.containsKey(id),
                    "Original CHANNEL expires instead of getting stuck");
            test.assertValueEqual(1, executePrefixedCommand(server, source, next), "Command works when windup slot is free");
            EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(
                    "runrender:windup_active_only_gt", EnginePayloads.InputAction.CANCEL, 2));
            test.succeed();
        });
    }

    private static void activeOnlyCancelKeepsTogglePose(GameTestHelper test) {
        var player = setupArena(test, "TogglePoseOwner");
        var level = test.getLevel();
        var server = level.getServer();
        var st = EngineServerRuntime.state(server);
        var id = player.getUUID();
        String toggle = "runrender:toggle_aura_gt";
        String activeOnly = "runrender:windup_active_only_gt";

        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(toggle, EnginePayloads.InputAction.PRESS, 1));
        var active = st.sustains.active(id);
        var owner = st.skillPoses.get(id);
        test.assertTrue(active != null && owner != null && owner.sessionId() == active.sessionId(),
                "TOGGLE owns the current PAL clip");
        var latePose = SkillPoseSync.trackingPose(st, id, player.getId(), active.startedTick() + 7);
        test.assertTrue(latePose != null && latePose.playerId() == player.getId() && latePose.playerUuid().equals(id)
                        && latePose.clipId().equals("runrender:test_toggle") && latePose.elapsedTicks() == 7L,
                "New watchers see the active TOGGLE clip at its current age");
        test.assertTrue(SkillPoseSync.trackingPose(st, id, player.getId(), active.startedTick() - 1) == null,
                "Never publish a pose before the sustain starts");
        var offlineWatcher = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "OfflinePoseViewer"));
        test.assertTrue(offlineWatcher.connection != null && !offlineWatcher.connection.getConnection().isConnected()
                        && SkillPoseSync.trackingPose(st, id, player.getId(), level.getGameTime()) != null,
                "Regression fixture has a real active pose but no network transport");
        SkillPoseSync.sendToNewWatcher(st, offlineWatcher, player);
        test.assertValueEqual(1, executePrefixedCommand(server, sustainRegressionSource(player),
                "skill cast " + activeOnly), "A non-sustain skill can wind up while TOGGLE runs");
        var pending = st.pendingWindups.get(id);
        test.assertTrue(pending != null && !pending.spec().animation().hasWindup()
                && pending.spec().animation().hasActive(), "Only the eventual active phase has a clip");
        test.assertTrue(st.skillPoses.get(id) == owner, "No PLAY replaced the TOGGLE cue");

        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(activeOnly, EnginePayloads.InputAction.CANCEL, 2));
        test.assertTrue(!st.pendingWindups.containsKey(id), "The active-only windup is canceled");
        test.assertTrue(st.sustains.active(id) == active && st.skillPoses.get(id) == owner,
                "An unrelated cancel must not clear or send STOP to the TOGGLE pose");
        test.assertTrue(latePose.equals(SkillPoseSync.trackingPose(st, id, player.getId(), active.startedTick() + 7)),
                "An unrelated cast does not change the pose sent to a new watcher");

        EngineServerRuntime.handleInput(player, new EnginePayloads.SkillInput(toggle, EnginePayloads.InputAction.PRESS, 3));
        test.assertTrue(st.sustains.active(id) == null && !st.skillPoses.containsKey(id),
                "The real owner can still stop its clip normally");
        test.assertTrue(SkillPoseSync.trackingPose(st, id, player.getId(), active.startedTick() + 7) == null,
                "A stopped sustain never sends stale playback to a new watcher");
        test.succeed();
    }

    private static net.minecraft.commands.CommandSourceStack sustainRegressionSource(FakePlayer player) {
        var level = player.level();
        return new net.minecraft.commands.CommandSourceStack(net.minecraft.commands.CommandSource.NULL,
                player.position(), net.minecraft.world.phys.Vec2.ZERO, level,
                net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER,
                "SustainRegression", net.minecraft.network.chat.Component.literal("SustainRegression"),
                level.getServer(), player);
    }

    private static void package3AExprAndValidator(GameTestHelper test) {
        var level = test.getLevel();
        forceArenaChunks(test);
        for (int x = -3; x <= 14; x++) {
            for (int z = -2; z <= 10; z++) {
                test.setBlock(new BlockPos(x, 90, z), Blocks.STONE);
            }
        }

        // Verify abstract parent excluded from live catalog, while child inherited & resolved variables
        test.assertTrue(SkillCatalog.get("runrender:base_abstract_gt") == null,
                "Expected abstract skill base_abstract_gt to stay out of runnable SkillCatalog");
        SkillSpec childLance = SkillCatalog.get("runrender:child_expr_lance_gt");
        SkillSpec allyHeal = SkillCatalog.get("runrender:ally_heal_pulse_gt");
        test.assertTrue(childLance != null && allyHeal != null,
                "Expected child_expr_lance_gt and ally_heal_pulse_gt loaded in catalog");

        // Verify /skill validate works without mutating active SkillCatalog
        var server = level.getServer();
        int beforeCount = SkillCatalog.all().size();
        var cmdSource = server.createCommandSourceStack().withSuppressedOutput();
        int validateAllRc = server.getCommands().getDispatcher() != null
                ? executePrefixedCommand(server, cmdSource, "skill validate all") : 0;
        int validateChildRc = executePrefixedCommand(server, cmdSource, "skill validate runrender:child_expr_lance_gt");
        int validateMissingRc = executePrefixedCommand(server, cmdSource, "skill validate runrender:does_not_exist_gt");
        test.assertTrue(validateAllRc >= 1, "Expected /skill validate all to pass cleanly (rc=" + validateAllRc + ")");
        test.assertTrue(validateChildRc >= 1, "Expected /skill validate child to pass cleanly (rc=" + validateChildRc + ")");
        test.assertValueEqual(0, validateMissingRc, "Expected /skill validate on missing skill to report failure (rc=0)");
        test.assertValueEqual(beforeCount, SkillCatalog.all().size(),
                "/skill validate must not alter active SkillCatalog size");

        // Lane A (x = 0): Multi-target AoE evaluates target.missing_hp + target.stacks('runrender:frost_tag') per target
        var exprCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3AExprCaster"));
        exprCaster.connection.markClientLoaded();
        exprCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 91, 0))));
        exprCaster.setYRot(0.0F); exprCaster.yRotO = 0.0F; exprCaster.setYHeadRot(0.0F);

        var huskFull = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 91, 4);
        var huskInjured = test.spawnWithNoFreeWill(EntityType.HUSK, 1, 91, 4);
        huskInjured.setHealth(16.0F); // missing_hp = 4.0 -> +2.0
        double fullBefore = huskFull.getHealth();
        double injuredBefore = huskInjured.getHealth();

        var st = EngineServerRuntime.state(server);
        long t0 = level.getGameTime();
        var frostEntry = new StatusSpec.Entry(
                "runrender:frost_tag", StatusSpec.EffectKind.SLOW, 100, 20, 0.2, 5,
                StatusSpec.StackRule.STACK_INTENSITY, "");
        CombatResolver.applyStatusEntry(st, level, exprCaster, exprCaster.getUUID(), huskInjured, frostEntry, t0);
        CombatResolver.applyStatusEntry(st, level, exprCaster, exprCaster.getUUID(), huskInjured, frostEntry, t0);

        // Lane B (x = 8): ALLY_ONLY effects.heal heals injured tamed wolf by 4.0 + caster.missing_hp * 0.2 (= 6.0) without hurting it
        var healCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3AHealCaster"));
        healCaster.connection.markClientLoaded();
        healCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(8, 91, 0))));
        healCaster.setYRot(0.0F); healCaster.yRotO = 0.0F; healCaster.setYHeadRot(0.0F);
        healCaster.setHealth(10.0F); // max=20 -> missing_hp = 10 -> heal = 4.0 + 2.0 = 6.0

        var allyWolf = test.spawnWithNoFreeWill(EntityType.WOLF, 8, 91, 2);
        allyWolf.tame(healCaster);
        allyWolf.setHealth(4.0F);
        double wolfBefore = allyWolf.getHealth();

        var enemyHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 9, 91, 2);
        enemyHusk.setHealth(10.0F);
        double enemyBefore = enemyHusk.getHealth();

        test.assertTrue(EngineServerRuntime.castDirect(exprCaster, childLance, 0.0), "child_expr_lance_gt cast");
        test.assertTrue(EngineServerRuntime.castDirect(healCaster, allyHeal, 0.0), "ally_heal_pulse_gt cast");

        test.runAfterDelay(10, () -> {
            double dmgFull = fullBefore - huskFull.getHealth();
            double dmgInjured = injuredBefore - huskInjured.getHealth();
            test.assertTrue(Math.abs(dmgFull - 4.0) < 0.1,
                    "Expected full-HP husk with 0 stacks to take base=4.0 (actual=" + dmgFull + ")");
            test.assertTrue(Math.abs(dmgInjured - 10.0) < 0.1,
                    "Expected injured husk (missing=4, 2 stacks) in SAME AoE to take 4+2+4=10.0 (actual=" + dmgInjured + ")");

            double wolfHealed = allyWolf.getHealth() - wolfBefore;
            test.assertTrue(Math.abs(wolfHealed - 6.0) < 0.15,
                    "Expected ALLY_ONLY heal=4+10*0.2=6.0 on tamed wolf (actual=" + wolfHealed + ")");
            test.assertValueEqual(0, allyWolf.invulnerableTime,
                    "Expected damage<=0 && heal>0 to skip hurtServer (invulnerableTime==0)");
            test.assertTrue(Math.abs(enemyHusk.getHealth() - enemyBefore) < 0.01,
                    "Expected ALLY_ONLY heal pulse not to heal hostile husk");

            test.succeed();
        });
    }

    private static void package3BPassivesAndModifiers(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var st = EngineServerRuntime.state(server);
        forceArenaChunks(test);
        for (int x = -4; x <= 24; x++) {
            for (int z = -4; z <= 12; z++) {
                test.setBlock(new BlockPos(x, 100, z), Blocks.STONE);
            }
        }

        // Verify passive catalog loading + /skill validate + /skill passive grant/list/revoke + SavedData
        test.assertTrue(SkillCatalog.getPassive("runrender:berserk_exec_gt") != null,
                "Expected runrender:berserk_exec_gt passive loaded in SkillCatalog");
        test.assertTrue(SkillCatalog.get("runrender:pkg3b_strike_gt") != null,
                "Expected runrender:pkg3b_strike_gt skill loaded in SkillCatalog");

        var cmdSource = server.createCommandSourceStack().withSuppressedOutput();
        test.assertTrue(executePrefixedCommand(server, cmdSource, "skill validate all") >= 1,
                "Expected /skill validate all to pass cleanly with 3B fixtures");
        test.assertTrue(executePrefixedCommand(server, cmdSource, "skill validate runrender:berserk_exec_gt") >= 1,
                "Expected /skill validate on passive id to pass cleanly");

        // Lane A (x = 0): StatModifiers (damage_dealt_delta +0.5 & damage_taken_delta +0.5 -> 2.25x single pass; heal_received_delta -1.0 blocks heal)
        var modCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3BModCaster"));
        modCaster.setInvulnerable(false);
        modCaster.connection.markClientLoaded();
        modCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(0, 101, 0))));

        var modHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 0, 101, 3);
        var armorAttr = modHusk.getAttribute(Attributes.ARMOR);
        if (armorAttr != null) armorAttr.setBaseValue(0.0);

        long now = level.getGameTime();
        var dmgDealtBuff = new StatusSpec.Entry(
                "runrender:mod_dealt_gt", StatusSpec.EffectKind.HASTE, 100, 20, 0.0, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, java.util.Set.of(), ExprValue.ZERO,
                new StatModifiersSpec(0.5, 0.0, 0.0, 0.0, 0.0));
        var dmgTakenDebuff = new StatusSpec.Entry(
                "runrender:mod_taken_gt", StatusSpec.EffectKind.MARK, 100, 20, 0.0, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, java.util.Set.of(), ExprValue.ZERO,
                new StatModifiersSpec(0.0, 0.5, -1.0, 0.0, 0.0));
        CombatResolver.applyStatusEntry(st, level, modCaster, modCaster.getUUID(), modCaster, dmgDealtBuff, now);
        CombatResolver.applyStatusEntry(st, level, modCaster, modCaster.getUUID(), modHusk, dmgTakenDebuff, now);

        double modHpBefore = modHusk.getHealth();
        modHusk.hurtServer(level, level.damageSources().playerAttack(modCaster), 4.0F);
        double modDmg = modHpBefore - modHusk.getHealth();
        test.assertTrue(Math.abs(modDmg - 9.0) < 0.05,
                "Expected 4.0 * 1.5 * 1.5 = 9.0 (single modifier application), got " + modDmg);

        double hpBeforeBlockedHeal = modHusk.getHealth();
        modHusk.heal(5.0F);
        test.assertTrue(Math.abs(modHusk.getHealth() - hpBeforeBlockedHeal) < 0.01,
                "Expected heal_received_delta=-1.0 to block healing cleanly");

        // Lane B (x = 6): pkg3b_strike_gt extra_effects per-hit + ON_HIT passive CLEANSE_STATUS + HEAL + MODIFY_ENERGY
        var strikeCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3BStrikeCaster"));
        strikeCaster.setInvulnerable(false);
        strikeCaster.connection.markClientLoaded();
        strikeCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(6, 101, 0))));
        strikeCaster.setYRot(0.0F); strikeCaster.yRotO = 0.0F; strikeCaster.setYHeadRot(0.0F);
        strikeCaster.setHealth(12.0F);
        EngineServerRuntime.selectSkill(strikeCaster, "runrender:pkg3b_strike_gt");

        var strikeHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 6, 101, 3);
        var strikeArmor = strikeHusk.getAttribute(Attributes.ARMOR);
        if (strikeArmor != null) strikeArmor.setBaseValue(0.0);
        var curseStatus = new StatusSpec.Entry(
                "runrender:hex_curse_gt", StatusSpec.EffectKind.SLOW, 120, 20, 0.2, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, java.util.Set.of("curse"));
        CombatResolver.applyStatusEntry(st, level, strikeCaster, strikeCaster.getUUID(), strikeHusk, curseStatus, now);
        double strikeHuskBefore = strikeHusk.getHealth();

        // Grant/revoke verification via GrantedPassivesSavedData on a non-skill entity UUID
        UUID grantUuid = modCaster.getUUID();
        test.assertTrue(GrantedPassivesSavedData.grant(server, st, grantUuid, "runrender:berserk_exec_gt"),
                "Expected SavedData grant to return true");
        test.assertTrue(GrantedPassivesSavedData.grantedFor(server, st, grantUuid).contains("runrender:berserk_exec_gt"),
                "Expected granted passive visible in SavedData");
        test.assertTrue(GrantedPassivesSavedData.revoke(server, st, grantUuid, "runrender:berserk_exec_gt"),
                "Expected SavedData revoke to return true");
        test.assertFalse(GrantedPassivesSavedData.grantedFor(server, st, grantUuid).contains("runrender:berserk_exec_gt"),
                "Expected revoked passive absent from SavedData");

        // Lane C (x = 12): Pre-hit absorption & stale Pre purge + ON_DAMAGED (healthDamage>0 only) + ON_OVERKILL
        var overkillCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3BOverkillCaster"));
        overkillCaster.setInvulnerable(false);
        overkillCaster.connection.markClientLoaded();
        overkillCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(12, 101, 0))));
        overkillCaster.setHealth(10.0F);
        GrantedPassivesSavedData.grant(server, st, overkillCaster.getUUID(), "runrender:berserk_exec_gt");

        // Verify ON_DAMAGED fires ONLY when healthDamage > 0.0f (absorbed hit with healthDamage == 0 skips ON_DAMAGED)
        var probeTagStatus = new StatusSpec.Entry(
                "runrender:probe_ondmg_tag_gt", StatusSpec.EffectKind.MARK, 100, 20, 0.0, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, java.util.Set.of("probe_ondmg"));
        CombatResolver.applyStatusEntry(st, level, overkillCaster, overkillCaster.getUUID(), overkillCaster, probeTagStatus, now);
        var casterMaxAbs = overkillCaster.getAttribute(Attributes.MAX_ABSORPTION);
        if (casterMaxAbs != null) casterMaxAbs.setBaseValue(10.0);
        overkillCaster.setAbsorptionAmount(4.0F);
        st.energy.trySpend(overkillCaster.getUUID(), 50.0, now); // energy -> 50.0
        double energyBeforeAbsorbed = st.energy.current(overkillCaster.getUUID(), now);
        var dmgProbeMob = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 12, 101, 1);
        overkillCaster.hurtServer(level, level.damageSources().mobAttack(dmgProbeMob), 2.0F); // absorbed completely: healthDamage == 0
        test.assertTrue(Math.abs(st.energy.current(overkillCaster.getUUID(), now) - energyBeforeAbsorbed) < 0.5,
                "Expected ON_DAMAGED NOT to trigger when healthDamage == 0.0f");
        overkillCaster.invulnerableTime = 0;
        overkillCaster.hurtServer(level, level.damageSources().mobAttack(dmgProbeMob), 6.0F); // breaks remaining 2 abs + deals 4 healthDamage
        test.assertTrue(st.energy.current(overkillCaster.getUUID(), now) >= energyBeforeAbsorbed + 24.0,
                "Expected ON_DAMAGED to grant +25 energy once healthDamage > 0.0f");
        overkillCaster.setAbsorptionAmount(0.0F);
        overkillCaster.setHealth(10.0F);

        var overkillHusk = test.spawnWithNoFreeWill(EntityType.HUSK, 12, 101, 3);
        var huskMaxAbs = overkillHusk.getAttribute(Attributes.MAX_ABSORPTION);
        if (huskMaxAbs != null) huskMaxAbs.setBaseValue(10.0);
        // Push a stale earlier-tick Pre entry (999f) AND hit once absorbed to 0 healthDamage before lethal hit
        st.pushPreHitHp(overkillHusk.getUUID(), 999.0f, now - 5L, level.damageSources().magic());
        overkillHusk.setAbsorptionAmount(6.0F);
        overkillHusk.hurtServer(level, level.damageSources().playerAttack(overkillCaster), 4.0F);
        test.assertTrue(overkillHusk.isAlive(), "Expected absorbed hit to keep overkillHusk alive");

        overkillHusk.invulnerableTime = 0;
        overkillHusk.setHealth(4.0F);
        overkillHusk.setAbsorptionAmount(2.0F);
        overkillHusk.hurtServer(level, level.damageSources().playerAttack(overkillCaster), 12.0F);

        test.assertFalse(overkillHusk.isAlive(), "Expected overkillHusk killed");
        test.assertFalse(st.preHitHpStacks.containsKey(overkillHusk.getUUID()),
                "Expected preHitHpStacks cleared on entity death");
        test.assertTrue(overkillCaster.getHealth() >= 14.0F,
                "Expected ON_OVERKILL heal=min(6, overkill_amount) >= 4.0 unaffected by stale/absorbed hits (actual="
                        + (overkillCaster.getHealth() - 10.0F) + ")");
        test.assertTrue(st.status.statusStacks(overkillCaster.getUUID(), "runrender:exec_frenzy_gt", now) >= 1,
                "Expected ON_OVERKILL to grant exec_frenzy_gt");
        SkillSpec strikeSpec = SkillCatalog.get("runrender:pkg3b_strike_gt");
        test.assertValueEqual(20, EngineExprSupport.evalCooldownTicks(st, strikeSpec, overkillCaster, 0, now),
                "Expected cooldown_haste_delta=1.0 to halve 40t cooldown -> 20t");

        // Lane D (x = 18): ON_SHIELD_BREAK triggers once safely, grants cc_resist_delta=1.0 (immune to STUN), and trims cooldown
        var shieldCaster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "Pkg3BShieldCaster"));
        shieldCaster.setInvulnerable(false);
        shieldCaster.connection.markClientLoaded();
        shieldCaster.setPos(Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(18, 101, 0))));
        shieldCaster.getAttribute(Attributes.ARMOR);
        GrantedPassivesSavedData.grant(server, st, shieldCaster.getUUID(), "runrender:berserk_exec_gt");
        st.skillCharges.tryConsumeCharge(shieldCaster.getUUID(), strikeSpec.id(), 1, 40, now);
        var shieldEntry = new StatusSpec.Entry(
                "runrender:test_shield_gt", StatusSpec.EffectKind.SHIELD, 100, 20, 2.0, 1,
                StatusSpec.StackRule.REFRESH, "");
        CombatResolver.applyStatusEntry(st, level, shieldCaster, shieldCaster.getUUID(), shieldCaster, shieldEntry, now);
        var attackerMob = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 18, 101, 2);
        shieldCaster.hurtServer(level, level.damageSources().mobAttack(attackerMob), 5.0F);

        test.assertTrue(st.status.statusStacks(shieldCaster.getUUID(), "runrender:shield_break_surge_gt", now) >= 1,
                "Expected ON_SHIELD_BREAK to apply shield_break_surge_gt");
        test.assertTrue(st.skillCharges.castCooldownRemainingTicks(shieldCaster.getUUID(), strikeSpec.id(), 1, 40, now) <= 30L,
                "Expected ON_SHIELD_BREAK MODIFY_COOLDOWN -10t to trim remaining cooldown");
        var stunEntry = new StatusSpec.Entry(
                "runrender:blocked_stun_gt", StatusSpec.EffectKind.STUN, 20, 20, 1.0, 1,
                StatusSpec.StackRule.REFRESH, "");
        CombatResolver.applyStatusEntry(st, level, attackerMob, attackerMob.getUUID(), shieldCaster, stunEntry, now);
        test.assertFalse(st.status.isStunned(shieldCaster.getUUID(), now),
                "Expected cc_resist_delta=1.0 from shield_break_surge_gt to grant full STUN immunity");

        // Fire pkg3b_strike_gt cast on Lane B and assert after projectile impact
        test.assertTrue(EngineServerRuntime.castDirect(strikeCaster, strikeSpec, 0.0),
                "Expected pkg3b_strike_gt castDirect");

        test.runAfterDelay(10, () -> {
            long checkNow = level.getGameTime();
            double strikeDmg = strikeHuskBefore - strikeHusk.getHealth();
            test.assertTrue(Math.abs(strikeDmg - 6.0) < 0.05,
                    "Expected stage 4.0 + extra_effects 2.0 = 6.0 dmg before curse cleanse, got " + strikeDmg);
            test.assertValueEqual(0, st.status.statusStacks(strikeHusk.getUUID(), "runrender:hex_curse_gt", checkNow),
                    "Expected ON_HIT CLEANSE_STATUS to remove curse from strikeHusk");
            test.assertTrue(strikeCaster.getHealth() >= 14.0F,
                    "Expected ON_HIT HEAL +2.0 on strikeCaster");
            test.assertTrue(st.energy.current(strikeCaster.getUUID(), checkNow) >= 95.0,
                    "Expected ON_HIT MODIFY_ENERGY +15.0 to restore energy toward cap (100)");

            GrantedPassivesSavedData.revoke(server, st, overkillCaster.getUUID(), "runrender:berserk_exec_gt");
            GrantedPassivesSavedData.revoke(server, st, shieldCaster.getUUID(), "runrender:berserk_exec_gt");
            test.succeed();
        });
    }

    private static int executePrefixedCommand(
            net.minecraft.server.MinecraftServer server,
            net.minecraft.commands.CommandSourceStack source,
            String command
    ) {
        try {
            var res = server.getCommands().getDispatcher().execute(command, source);
            return res;
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException ex) {
            return 0;
        }
    }
}
