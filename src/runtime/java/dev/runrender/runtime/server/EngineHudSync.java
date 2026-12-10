package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Coordinates skill selection, eligibility checks, asset ID caching, periodic resource
 * settlement, and HUD synchronization snapshots for players.
 */
final class EngineHudSync {
    private EngineHudSync() {}

    static boolean canCast(ServerPlayer player) {
        return player != null && player.isAlive() && !player.isRemoved() && !player.isSpectator();
    }

    static String getSelectedSkillId(EngineServerState st, UUID playerUuid) {
        String id = playerUuid == null ? null : st.selectedSkills.get(playerUuid);
        if (id != null && SkillCatalog.get(id) != null) return id;
        SkillSpec def = SkillCatalog.defaultSkill();
        return def != null ? def.id() : SkillCatalog.config().defaultSkill();
    }

    static boolean selectSkill(EngineServerState st, ServerPlayer player, String skillId) {
        SkillSpec spec = SkillCatalog.get(skillId);
        if (spec == null || player == null) return false;
        var held = st.charges.forceClearHold(player.getUUID());
        if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
        st.bufferedPresses.remove(player.getUUID());
        CastCoordinator.cancelWindupOnSwitch(st, player);
        CastCoordinator.stopChannelOnSwitch(st, player, player.level().getGameTime());
        st.selectedSkills.put(player.getUUID(), spec.id());
        if (!spec.allowLockOn()) TargetLockService.clearLock(st, player);
        syncHud(st, player, "");
        return true;
    }

    static boolean cycleSkill(EngineServerState st, ServerPlayer player, int delta) {
        if (player == null) return false;
        List<String> order = SkillCatalog.orderedIds();
        if (order.isEmpty()) return false;
        String currentId = getSelectedSkillId(st, player.getUUID());
        int idx = Math.max(0, order.indexOf(currentId));
        int step = delta == 0 ? 1 : delta;
        int next = Math.floorMod(idx + step, order.size());
        return selectSkill(st, player, order.get(next));
    }

    static void notifyRejection(EngineServerState st, ServerPlayer player, String key, long cooldownRem) {
        if (st.trace != null && st.trace.dispatching && st.trace.owner.equals(player.getUUID())) {
            st.trace.event(player.level().getGameTime(), "denied " + key + (cooldownRem > 0 ? " remaining=" + cooldownRem + "t" : ""));
        }
        syncHud(st, player, key);
        if ("skill.runrender.feedback.cooldown".equals(key)) {
            String cooldown = String.format(Locale.ROOT, "%.1fs", cooldownRem / ThreeBeatEnvelope.TICKS_PER_SECOND);
            player.sendOverlayMessage(Component.translatable(key, cooldown));
        } else {
            player.sendOverlayMessage(Component.translatable(key));
        }
    }

    static Identifier resolveAssetId(EngineServerState st, Logger logger, String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        boolean alreadyInvalid = st.invalidAssets.contains(trimmed);
        Identifier resolved = st.resolveAssetId(trimmed);
        if (resolved == null && !alreadyInvalid && logger != null) {
            logger.warn("Ignoring invalid RunRender asset ID '{}'", raw);
        }
        return resolved;
    }

    static void settleResources(MinecraftServer server, EngineServerState st, long now) {
        st.skillCharges.tick(now, st.rechargeSyncScratch);
        if (!st.rechargeSyncScratch.isEmpty()) {
            for (int i = 0; i < st.rechargeSyncScratch.size(); i++) {
                ServerPlayer p = server.getPlayerList().getPlayer(st.rechargeSyncScratch.get(i));
                if (p != null) syncHud(st, p, "");
            }
        }
        List<UUID> energyChanged = st.energy.tick(now);
        if (!energyChanged.isEmpty() && (now % 2L == 0L)) {
            for (UUID uid : energyChanged) {
                ServerPlayer p = server.getPlayerList().getPlayer(uid);
                if (p != null) syncHud(st, p, "");
            }
        }
    }

    static void syncHud(EngineServerState st, ServerPlayer player, String feedbackKey) {
        if (player == null || player.connection == null) return;
        long now = player.level().getGameTime();
        String skillId = getSelectedSkillId(st, player.getUUID());
        List<String> order = SkillCatalog.orderedIds();
        int idx = order.isEmpty() ? 0 : (Math.max(0, order.indexOf(skillId)) + 1);
        int total = order.size();

        SkillSpec spec = SkillCatalog.get(skillId);
        String displayName = spec != null ? spec.displayName() : skillId;
        int maxCharges = spec != null ? spec.maxCharges() : 1;
        var activeCombo = st.combos.active(player.getUUID(), now);
        int comboStep = (activeCombo != null && activeCombo.skillId().equals(skillId))
                ? activeCombo.nextStepIndex() : 0;
        int cdTot = spec != null ? EngineExprSupport.evalCooldownTicks(st, spec, player, comboStep, now) : 0;
        int chargesAvail = st.skillCharges.availableCharges(player.getUUID(), skillId, maxCharges, cdTot, now);
        int cdRem = (int) Math.min(Integer.MAX_VALUE,
                st.skillCharges.rechargeRemainingTicks(player.getUUID(), skillId, maxCharges, cdTot, now));
        int recastRem = st.recasts.remainingTicks(player.getUUID(), skillId, now);

        var held = st.charges.held(player.getUUID());
        boolean charging = held != null && held.skillId().equals(skillId);
        int heldTicks = charging ? (int) Math.max(0L, now - held.pressTick()) : 0;
        int minTicks = spec != null ? spec.charge().minTicks() : 0;
        int maxTicks = spec != null ? spec.charge().maxTicks() : 0;

        UUID playerId = player.getUUID();
        long comboExpiresTick = (activeCombo != null && activeCombo.skillId().equals(skillId))
                ? activeCombo.windowExpiresTick() : 0L;
        var activeSustain = st.sustains.active(playerId);
        String activeSustainId = activeSustain != null ? activeSustain.skillId() : "";
        boolean channeling = activeSustain != null && activeSustain.spec().isChannel();
        var lock = st.controlLocks.get(playerId);
        boolean lockActive = lock != null && !lock.isExpired(now);
        int lockMask = lockActive ? lock.lockMask() : 0;
        long lockExpiresTick = lockActive ? lock.expiresTick() : 0L;
        int lockDurTicks = lockActive ? lock.durationTicks() : 0;

        String feedback = feedbackKey == null ? "" : feedbackKey;
        var hud = new EnginePayloads.HudSync(
                skillId, displayName, cdRem, cdTot, heldTicks, minTicks, maxTicks,
                charging, st.energy.current(playerId, now), st.energy.maxEnergy(), feedback, idx, total,
                chargesAvail, maxCharges, recastRem, st.status.shieldPotency(playerId, now),
                comboStep, comboExpiresTick, activeSustainId, channeling,
                lockMask, lockExpiresTick, lockDurTicks);
        if (shouldSendHud(st, playerId, hud)) {
            PacketDistributor.sendToPlayer(player, hud);
        }
        if (!st.sentPreviews.containsKey(playerId) || st.sentPreviews.get(playerId) != spec) {
            st.sentPreviews.put(playerId, spec);
            PacketDistributor.sendToPlayer(player, new EnginePayloads.SkillPreviewSync(
                    spec == null ? null : spec.toAimPreviewSpec()));
        }
    }

    static void syncCatalog(ServerPlayer player) {
        if (player == null || player.connection == null) return;
        List<String> order = SkillCatalog.orderedIds();
        var options = new java.util.ArrayList<EnginePayloads.SkillOption>(order.size());
        for (int i = 0; i < order.size(); i++) {
            SkillSpec spec = SkillCatalog.get(order.get(i));
            if (spec == null) continue;
            boolean requiresHold = spec.charge().requiresHold() || spec.sustain().isChannel();
            options.add(new EnginePayloads.SkillOption(
                    spec.id(), spec.displayName(), spec.energyCost(), spec.cooldownTicks(), spec.maxCharges(), requiresHold));
        }
        PacketDistributor.sendToPlayer(player, new EnginePayloads.SkillCatalogSync(options));
    }

    static boolean shouldSendHud(EngineServerState st, UUID playerId, EnginePayloads.HudSync hud) {
        if (!hud.feedbackKey().isEmpty() || !hud.equals(st.sentHuds.get(playerId))) {
            st.sentHuds.put(playerId, hud);
            return true;
        }
        return false;
    }
}
