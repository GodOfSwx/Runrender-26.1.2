package dev.runrender.runtime.server;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SustainSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.SustainTracker;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingHealEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.UUID;

/**
 * Authoritative server facade and NeoForge event router for RunRender skills.
 * Delegates state and simulation mechanics to focused services backed by {@link EngineServerState}.
 */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class EngineServerRuntime {

    static final class LockedTarget {
        final UUID targetUuid;
        final int entityId;
        final ResourceKey<Level> dimension;
        int lostLosTicks;

        LockedTarget(LivingEntity target) {
            targetUuid = target.getUUID();
            entityId = target.getId();
            dimension = target.level().dimension();
        }

        LivingEntity resolve(ServerPlayer player, TargetFilter filter) {
            if (!dimension.equals(player.level().dimension())) return null;
            Entity candidate = player.level().getEntity(entityId);
            return SkillAimQueries.canTarget(player, candidate, filter) && targetUuid.equals(candidate.getUUID())
                    ? (LivingEntity) candidate : null;
        }
    }

    private static final ServerSessionStore<EngineServerState> SESSIONS = new ServerSessionStore<>(EngineServerState::new);
    private static volatile MinecraftServer lastActiveServer;

    private EngineServerRuntime() {}

    static EngineServerState state(MinecraftServer server) {
        if (server != null) {
            lastActiveServer = server;
            return SESSIONS.get(server);
        }
        return SESSIONS.get(lastActiveServer);
    }

    private static EngineServerState state(ServerLevel level) {
        return state(level != null ? level.getServer() : null);
    }

    private static EngineServerState state(ServerPlayer player) {
        return state(player != null ? player.level() : null);
    }

    private static EngineServerState state() {
        return state((MinecraftServer) null);
    }

    public static void onCatalogReloaded(MinecraftServer server, SkillSpec.EngineResourceConfig config) {
        EngineServerState st = state(server);
        st.clearTrace();
        st.casterEchoes.clear();
        st.energy.reconfigure(config);
        st.immunity.endAllWindows();
        st.pendingSalvos.clear();
        st.forcedMotions.clear();
        st.damageTags.clear();
        st.parsedAssets.clear();
        st.invalidAssets.clear();
        st.exprWarnedKeys.clear();
        st.sentPreviews.clear();
        st.sentHuds.clear();
        st.sentDocks.clear();
        long reloadNow = server != null ? server.overworld().getGameTime() : 0L;
        CastCoordinator.onCatalogReloaded(server, st, reloadNow);
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            var held = st.charges.held(id);
            if (held != null && SkillCatalog.get(held.skillId()) == null) {
                st.charges.forceClearHold(id);
                VfxServerRuntime.stop(held.vfxInstanceId());
            }
            String selected = st.selectedSkills.get(id);
            if (selected != null && SkillCatalog.get(selected) == null) st.selectedSkills.remove(id);
            SkillSpec selectedSpec = SkillCatalog.get(EngineHudSync.getSelectedSkillId(st, id));
            if (selectedSpec == null || !selectedSpec.allowLockOn()) TargetLockService.clearLock(st, player);
            EngineHudSync.syncCatalog(player);
            EngineHudSync.syncHud(st, player, "");
        }
    }

    public static void setLockTarget(ServerPlayer player, int entityId) {
        TargetLockService.setLockTarget(state(player), player, entityId);
    }

    public static String getSelectedSkillId(UUID playerUuid) {
        return EngineHudSync.getSelectedSkillId(state(), playerUuid);
    }

    public static boolean selectSkill(ServerPlayer player, String skillId) {
        return EngineHudSync.selectSkill(state(player), player, skillId);
    }

    public static boolean cycleSkill(ServerPlayer player, int delta) {
        return EngineHudSync.cycleSkill(state(player), player, delta);
    }

    public static void refillEnergy(ServerPlayer player) {
        if (player == null) return;
        EngineServerState st = state(player);
        st.energy.refill(player.getUUID());
        EngineHudSync.syncHud(st, player, "");
    }

    public static void resetCooldowns(ServerPlayer player) {
        if (player == null) return;
        EngineServerState st = state(player);
        st.skillCharges.clearCaster(player.getUUID());
        st.immunity.resetCooldowns(player.getUUID());
        EngineHudSync.syncHud(st, player, "");
    }

    public static double currentEnergy(UUID playerUuid, long nowTick) {
        return state().energy.current(playerUuid, nowTick);
    }

    public static double maxEnergy() {
        return state().energy.maxEnergy();
    }

    public static long cooldownRemaining(UUID playerUuid, String skillId, long nowTick) {
        EngineServerState st = state();
        SkillSpec spec = SkillCatalog.get(skillId);
        int maxCharges = spec != null ? spec.maxCharges() : 1;
        int cd = spec != null ? EngineExprSupport.evalCooldownTicks(
                st, spec, st.knownPlayers.containsKey(playerUuid) ? st.knownPlayers.get(playerUuid).get() : null, 0, nowTick) : 0;
        return st.skillCharges.castCooldownRemainingTicks(playerUuid, skillId, maxCharges, cd, nowTick);
    }

    public static int activeStageCount() {
        return state().activeStages.size();
    }

    public static int activeProjectileCount() {
        int count = 0;
        for (StageInstance s : state().activeStages) {
            var m = s.stage().motion();
            if (m instanceof SkillMotionSpec.Straight || m instanceof SkillMotionSpec.GravityBallistic
                    || m instanceof SkillMotionSpec.ArcBezier) {
                count++;
            }
        }
        return count;
    }

    public static int activeBeamCount() {
        int count = 0;
        for (StageInstance s : state().activeStages) {
            if (s.stage().motion() instanceof SkillMotionSpec.CasterAttached
                    && s.stage().detector().shape() == DetectorSpec.Shape.RAY_CAPSULE) {
                count++;
            }
        }
        return count;
    }

    public static int activePullCount() {
        int count = 0;
        for (StageInstance s : state().activeStages) {
            if (s.stage().motion() instanceof SkillMotionSpec.Stationary) count++;
        }
        return count;
    }

    public static void handleInput(ServerPlayer player, EnginePayloads.SkillInput msg) {
        CastCoordinator.handleInput(state(player), player, msg);
    }

    /** Direct skill cast (used by /skill cast and tests); skips wait-for-hold using provided charge seconds. */
    public static boolean castDirect(ServerPlayer player, SkillSpec spec, double chargeSeconds) {
        return CastCoordinator.castDirect(state(player), player, spec, chargeSeconds);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        EngineServerState st = state(server);
        long now = server.overworld().getGameTime();
        StageRunner.runIsolated("immunity-and-locks", () -> {
            st.immunity.expire(now);
            TargetLockService.tickLocks(server, st);
            if ((now & 63L) == 0L) {
                st.triggers.pruneExpired(now);
            }
        });
        StageRunner.runIsolated("control-locks", () -> CastCoordinator.stepControlLocks(server, st, now));
        StageRunner.runIsolated("windups", () -> CastCoordinator.stepWindups(server, st, now));
        StageRunner.runIsolated("combos", () -> CastCoordinator.stepCombos(server, st, now));
        StageRunner.runIsolated("sustains", () -> CastCoordinator.stepSustains(server, st, now));
        StageRunner.runIsolated("held-charges", () -> CastCoordinator.stepHeldCharges(server, st));
        StageRunner.runIsolated("input-buffer", () -> CastCoordinator.stepBufferedPresses(server, st, now));
        StageRunner.runIsolated("caster-echoes", () -> st.casterEchoes.tick(now));
        StageRunner.runIsolated("stages", () -> StageRunner.stepAll(server, st, now));
        StageRunner.runIsolated("forced-motion", () -> DisplacementService.stepForcedMotions(server, st, now));
        StageRunner.runIsolated("statuses", () -> CombatResolver.stepStatuses(st, now));
        if (st.trace != null) st.tickTrace(now);
        StageRunner.runIsolated("resource-settle", () -> EngineHudSync.settleResources(server, st, now));
    }

    static void runIsolated(String phase, Runnable work) {
        StageRunner.runIsolated(phase, work);
    }

    static <T> boolean removeSameElement(List<T> list, int index, T expected) {
        return StageRunner.removeSameElement(list, index, expected);
    }

    static void stepActiveStages(MinecraftServer server, EngineServerState st, long now) {
        StageRunner.stepAll(server, st, now);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onIncomingDamageStatModifiers(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living)
                || !(living.level() instanceof ServerLevel sl)
                || !(event.getAmount() > 0.0f)
                || event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return;
        }
        EngineServerState st = state(sl);
        long now = sl.getGameTime();
        double dealt = (event.getSource().getEntity() instanceof LivingEntity attacker)
                ? st.status.damageDealtMultiplier(attacker.getUUID(), now)
                : 1.0;
        double taken = st.status.damageTakenMultiplier(living.getUUID(), now);
        double mult = dealt * taken;
        if (Math.abs(mult - 1.0) > 1.0e-6) {
            event.setAmount((float) Math.max(0.0, event.getAmount() * mult));
        }
    }

    @SubscribeEvent
    public static void onLivingHeal(LivingHealEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living)
                || !(living.level() instanceof ServerLevel sl)
                || !(event.getAmount() > 0.0f)) {
            return;
        }
        EngineServerState st = state(sl);
        long now = sl.getGameTime();
        double mult = st.status.healReceivedMultiplier(living.getUUID(), now);
        if (Math.abs(mult - 1.0) > 1.0e-6) {
            float scaled = (float) Math.max(0.0, event.getAmount() * mult);
            if (scaled <= 0.0f) {
                event.setAmount(0.0f);
                event.setCanceled(true);
            } else {
                event.setAmount(scaled);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel sl)) return;
        DamageImmunityService.onIncomingDamage(state(sl), event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDamageBeforeHealthLoss(LivingDamageEvent.Pre event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !(living.level() instanceof ServerLevel sl)) return;
        EngineServerState st = state(sl);
        if (living instanceof ServerPlayer) {
            DamageImmunityService.onDamageBeforeHealthLoss(st, event);
        }
        if (event.getNewDamage() > 0.0f) {
            st.pushPreHitHp(living.getUUID(), living.getHealth() + living.getAbsorptionAmount(),
                    sl.getGameTime(), event.getSource());
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !(living.level() instanceof ServerLevel sl)) return;
        EngineServerState st = state(sl);
        long now = sl.getGameTime();
        double hpBeforeHit = st.popMatchingPreHitHp(living.getUUID(), now, event.getSource());
        double absorbed = Math.max(0.0f, event.getReduction(DamageContainer.Reduction.ABSORPTION));
        double finalApplied = Math.max(0.0, event.getHealthDamage()) + absorbed;
        if (finalApplied > 0 && st.suppressDamageOnHitDepth == 0) st.casterEchoes.onLandedMelee(event.getSource(), living, now);

        if (living instanceof ServerPlayer player && event.getHealthDamage() > 0) {
            var held = st.charges.held(player.getUUID());
            if (held != null) {
                SkillSpec spec = SkillCatalog.get(held.skillId());
                if (spec != null && event.getHealthDamage() >= spec.interruptDamage()) {
                    st.charges.forceClearHold(player.getUUID());
                    VfxServerRuntime.stop(held.vfxInstanceId());
                    EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.interrupted", 0L);
                }
            }
            var windup = st.pendingWindups.get(player.getUUID());
            var sus = st.sustains.active(player.getUUID());
            boolean lockedByNonCancelableWindup = windup != null && !windup.cancelable()
                    && sus != null && windup.sustainSessionId() == sus.sessionId();
            if (sus != null && !lockedByNonCancelableWindup
                    && sus.spec().interruptOn().contains(SustainSpec.InterruptCondition.DAMAGE)) {
                SkillSpec spec = SkillCatalog.get(sus.skillId());
                if (spec != null && event.getHealthDamage() >= spec.interruptDamage()) {
                    CastCoordinator.stopSustain(st, player, spec, SustainTracker.StopReason.INTERRUPTED, now);
                    EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.interrupted", 0L);
                }
            }
            if (windup != null && windup.cancelable() && event.getHealthDamage() >= windup.spec().interruptDamage()) {
                CastCoordinator.cancelWindupOnCc(st, player);
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.interrupted", 0L);
            }
        }

        if (!event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            LivingEntity attacker = event.getSource().getEntity() instanceof LivingEntity ae ? ae : null;
            if (event.getHealthDamage() > 0.0f && living instanceof ServerPlayer victimPlayer) {
                LivingEntity nonSelfAttacker = (attacker != null && !attacker.getUUID().equals(victimPlayer.getUUID()))
                        ? attacker : null;
                PassiveService.fireOnDamaged(st, sl, victimPlayer, nonSelfAttacker, finalApplied, now);
            }
            if (finalApplied > 0.0 && attacker instanceof ServerPlayer atkPlayer
                    && !atkPlayer.getUUID().equals(living.getUUID())) {
                if (st.suppressDamageOnHitDepth == 0) {
                    PassiveService.fireOnHit(
                            st, sl, atkPlayer, living, null, 0,
                            living.getBoundingBox().getCenter(), finalApplied, now);
                }
                if (!living.isAlive()) {
                    PassiveService.fireOnKill(st, sl, atkPlayer, living, now);
                    double overkill = hpBeforeHit >= 0.0 ? Math.max(0.0, finalApplied - hpBeforeHit) : 0.0;
                    if (overkill >= 0.5) {
                        PassiveService.fireOnOverkill(st, sl, atkPlayer, living, overkill, now);
                    }
                }
            }
        }
        if (!living.isAlive() || living.isRemoved()) {
            st.clearPreHitHp(living.getUUID());
            if (!(living instanceof ServerPlayer)) {
                st.triggers.clearActor(living.getUUID());
            }
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        EngineServerState st = state(player);
        UUID deathId = player.getUUID();
        long now = player.level().getGameTime();
        st.immunity.endWindows(deathId);
        st.recasts.clearCaster(deathId);
        st.pendingSalvos.removeIf(p -> deathId.equals(p.casterUuid()));
        st.forcedMotions.remove(deathId);
        CastCoordinator.clearPlayerCastState(st, player, now);
        CombatResolver.clearStatusTarget(st, deathId);
        TargetLockService.clearLock(st, player);
        var held = st.charges.forceClearHold(deathId);
        if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
        EngineHudSync.syncHud(st, player, "");
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel sl && event.getEntity() instanceof LivingEntity living) {
            EngineServerState st = state(sl);
            st.clearPreHitHp(living.getUUID());
            if (living instanceof ServerPlayer) {
                st.casterEchoes.remove(living.getUUID());
            } else {
                st.triggers.clearActor(living.getUUID());
                st.sentEntityStatusMasks.remove(living.getUUID());
            }
        }
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer watcher && event.getTarget() instanceof LivingEntity target
                && target.level() instanceof ServerLevel sl) {
            CombatResolver.sendStatusVisualToTracker(state(sl), watcher, target);
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        EngineServerState st = state(player);
        st.knownPlayers.put(player.getUUID(), new WeakReference<>(player));
        GrantedPassivesSavedData.ensureLoaded(player.level().getServer(), st);
        st.energy.unfreeze(player.getUUID(), player.level().getGameTime());
        st.sentPreviews.remove(player.getUUID());
        st.sentHuds.remove(player.getUUID());
        st.sentDocks.remove(player.getUUID());
        var held = st.charges.forceClearHold(player.getUUID());
        if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
        EngineHudSync.syncCatalog(player);
        EngineHudSync.syncHud(st, player, "");
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        EngineServerState st = state(player);
        st.energy.freeze(player.getUUID(), player.level().getGameTime());
        st.immunity.endWindows(player.getUUID());
        st.triggers.clearActor(player.getUUID());
        st.recasts.clearCaster(player.getUUID());
        UUID logoutId = player.getUUID();
        st.casterEchoes.remove(logoutId);
        st.pendingSalvos.removeIf(p -> logoutId.equals(p.casterUuid()));
        st.forcedMotions.remove(logoutId);
        st.clearPreHitHp(logoutId);
        st.knownPlayers.remove(logoutId);
        CastCoordinator.clearPlayerCastState(st, player, player.level().getGameTime());
        CombatResolver.clearStatusTarget(st, player.getUUID());
        st.lockedTargets.remove(player.getUUID());
        st.sentPreviews.remove(player.getUUID());
        st.sentHuds.remove(player.getUUID());
        st.sentDocks.remove(player.getUUID());
        st.selectedSkills.remove(player.getUUID());
        var held = st.charges.forceClearHold(player.getUUID());
        if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        EngineServerState st = state(player);
        st.immunity.endWindows(player.getUUID());
        st.triggers.clearActor(player.getUUID());
        st.recasts.clearCaster(player.getUUID());
        UUID respawnId = player.getUUID();
        st.casterEchoes.remove(respawnId);
        st.pendingSalvos.removeIf(p -> respawnId.equals(p.casterUuid()));
        st.forcedMotions.remove(respawnId);
        CastCoordinator.clearPlayerCastState(st, player, player.level().getGameTime());
        CombatResolver.clearStatusTarget(st, player.getUUID());
        st.sentPreviews.remove(player.getUUID());
        st.sentHuds.remove(player.getUUID());
        st.sentDocks.remove(player.getUUID());
        TargetLockService.clearLock(st, player);
        var held = st.charges.forceClearHold(player.getUUID());
        if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
        EngineHudSync.syncCatalog(player);
        EngineHudSync.syncHud(st, player, "");
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            EngineServerState st = state(player);
            st.immunity.endWindows(player.getUUID());
            UUID dimId = player.getUUID();
            st.casterEchoes.remove(dimId);
            st.pendingSalvos.removeIf(p -> dimId.equals(p.casterUuid()));
            st.forcedMotions.remove(dimId);
            CastCoordinator.clearPlayerCastState(st, player, player.level().getGameTime());
            CombatResolver.clearStatusTarget(st, player.getUUID());
            st.sentPreviews.remove(player.getUUID());
            st.sentHuds.remove(player.getUUID());
            TargetLockService.clearLock(st, player);
            var held = st.charges.forceClearHold(player.getUUID());
            if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
            EngineHudSync.syncHud(st, player, "");
        }
    }

    @SubscribeEvent
    public static void onServerStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        lastActiveServer = server;
        SESSIONS.remove(server);
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        EngineServerState removed = SESSIONS.peek(server);
        if (removed != null) removed.resetAll();
        SESSIONS.remove(server);
        EngineServerState detached = SESSIONS.peek(null);
        if (detached != null) {
            detached.resetAll();
            SESSIONS.remove(null);
        }
        if (lastActiveServer == server) {
            lastActiveServer = null;
        }
    }
}
