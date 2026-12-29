package dev.runrender.runtime.server;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.CatalogIds;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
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
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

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

    /** Resolves VDF references using the same default namespace as SkillVdfContracts/PackLint. */
    static Identifier resolveAssetId(EngineServerState st, Logger logger, String raw) {
        return resolveId(st, logger, CatalogIds.qualify(raw), raw);
    }

    /** Registry references (e.g. damage tags) keep Minecraft's default namespace. */
    static Identifier resolveRegistryId(EngineServerState st, Logger logger, String raw) {
        return resolveId(st, logger, raw, raw);
    }

    private static Identifier resolveId(EngineServerState st, Logger logger, String id, String raw) {
        if (id == null || id.isBlank()) return null;
        String trimmed = id.trim();
        boolean alreadyInvalid = st.invalidAssets.contains(trimmed);
        Identifier resolved = st.resolveAssetId(trimmed);
        if (resolved == null && !alreadyInvalid && logger != null) {
            logger.warn("Ignoring invalid RunRender asset ID '{}'", raw);
        }
        return resolved;
    }

    static void settleResources(MinecraftServer server, EngineServerState st, long now) {
        settleResources(server, st, now, (s, id) -> s.getPlayerList().getPlayer(id));
    }

    static void settleResources(MinecraftServer server, EngineServerState st, long now,
                                BiFunction<MinecraftServer, UUID, ServerPlayer> findPlayer) {
        var recipients = st.resourceSyncScratch;
        var fullHud = st.fullHudSyncScratch;
        fullHud.clear();
        // tick clears the list and emits each recharging caster once, even for multiple skills.
        st.skillCharges.tick(now, recipients);
        for (int i = 0; i < recipients.size(); i++) fullHud.add(recipients.get(i));
        List<UUID> energyChanged = tickEnergyHud(st, now);
        for (int i = 0; i < energyChanged.size(); i++) {
            UUID id = energyChanged.get(i);
            if (fullHud.add(id)) recipients.add(id);
        }

        if (now % 4L == 0L && !st.sentDocks.isEmpty()) {
            for (var entry : st.sentDocks.entrySet()) {
                UUID id = entry.getKey();
                if (fullHud.contains(id)) continue; // A full snapshot also refreshes the selected preview.
                if (dockNeedsPeriodicTick(entry.getValue(), now)) {
                    fullHud.add(id);
                } else {
                    var sent = st.sentPreviews.get(id);
                    if ((sent == null || !sent.dynamic())
                            && !idleQuotesNeedPoll(entry.getValue(), SkillCatalog.all(),
                                    st.status.cooldownHaste(id, now) != 0.0)) continue;
                }
                recipients.add(id);
            }
        }
        // Only publish after both trackers have settled and after iteration of sentDocks is complete.
        for (int i = 0; i < recipients.size(); i++) {
            UUID id = recipients.get(i);
            ServerPlayer p = findPlayer.apply(server, id);
            if (p != null && p.connection != null) syncPeriodic(st, p, fullHud.contains(id), now);
        }
    }

    // Armed recasts and active combos already have timers and take the full-HUD path.
    // While idle, only the first combo price is relevant, not a later step or the root cost.
    private static boolean idleCostVaries(SkillSpec skill) {
        var chain = skill.comboChain();
        var cost = chain.enabled() ? chain.step(0).energyCostExpr() : skill.energyCostExpr();
        return !cost.isConstant();
    }

    static boolean idleQuotesNeedPoll(EnginePayloads.DockSync dock, Map<String, SkillSpec> skills, boolean haste) {
        var slots = dock.activeSlots();
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            var skill = skills.get(slot.skillId());
            if (skill == null) continue;
            if (idleCostVaries(skill) || !skill.cooldownExpr().isConstant()) return true;
            // Haste can modify a fixed cooldown. Also catch the first poll after haste ends.
            if (slot.cooldownTotalTicks() != skill.cooldownTicks() || (haste && skill.cooldownTicks() > 0)) return true;
        }
        return false;
    }

    private static void syncPeriodic(EngineServerState st, ServerPlayer player, boolean fullHud, long now) {
        if (fullHud) {
            syncHud(st, player, "");
            return;
        }
        UUID id = player.getUUID();
        var dock = st.sentDocks.get(id);
        // Compare primitives before rebuilding any snapshots. A dock-only price change must
        // not publish an empty-feedback HUD in response to a previous cast rejection.
        boolean dockChanged = false;
        var slots = dock.activeSlots();
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            var skill = SkillCatalog.get(slot.skillId());
            if (skill == null) continue;
            if (slot.cooldownTotalTicks() != EngineExprSupport.evalCooldownTicks(st, skill, player, 0, now)) {
                if (skill.id().equals(getSelectedSkillId(st, id))) {
                    syncHud(st, player, "", now); // Selected cooldown is also part of HudSync.
                    return;
                }
                dockChanged = true;
            } else if (!dockChanged && idleCostVaries(skill)
                    && slot.energyCost() != castEnergyCost(st, player, skill, 0, now)) {
                dockChanged = true;
            }
        }
        if (dockChanged) {
            syncDock(st, player, SkillCatalog.orderedIds(), dock.selectedIndex(), st.combos.active(id, now),
                    st.sustains.active(id), now, statusFlags(st, id, now));
        }
        var sent = st.sentPreviews.get(id);
        if (sent != null && sent.dynamic()) {
            syncPreview(st, player, SkillCatalog.get(getSelectedSkillId(st, id)), now);
        }
    }

    static List<UUID> tickEnergyHud(EngineServerState st, long now) {
        return st.energy.tick(now, now % 2L == 0L);
    }

    static boolean dockNeedsPeriodicTick(EnginePayloads.DockSync dock, long now) {
        if (dock == null) return false;
        if (dock.statusFlags() != 0) return true;
        var slots = dock.activeSlots();
        for (int i = 0; i < slots.size(); i++) {
            var s = slots.get(i);
            if (s.cooldownRemainingTicks() > 0 || s.sustaining()
                    // Poll through the first refresh after expiry, even if it falls between samples.
                    || s.recastExpiresServerTick() > 0L || s.comboExpiresServerTick() > 0L) {
                return true;
            }
        }
        var passives = dock.passives();
        for (int i = 0; i < passives.size(); i++) {
            if (passives.get(i).icdRemainingTicks() > 0) return true;
        }
        return false;
    }

    static int computeWindowOffset(int selectedZeroBased, int totalSkills, int maxVisible) {
        if (totalSkills <= maxVisible || maxVisible <= 0) return 0;
        int half = maxVisible / 2;
        return Math.clamp(selectedZeroBased - half, 0, totalSkills - maxVisible);
    }

    static void sendCombatToast(ServerPlayer player, byte kind, String idOrKey, double numericValue) {
        if (player == null || player.connection == null || idOrKey == null || idOrKey.isBlank()) return;
        PacketDistributor.sendToPlayer(player, new EnginePayloads.CombatToast(kind, idOrKey, numericValue));
    }

    static void syncHud(EngineServerState st, ServerPlayer player, String feedbackKey) {
        if (player == null || player.connection == null) return;
        syncHud(st, player, feedbackKey, player.level().getGameTime());
    }

    private static void syncHud(EngineServerState st, ServerPlayer player, String feedbackKey, long now) {
        String skillId = getSelectedSkillId(st, player.getUUID());
        List<String> order = SkillCatalog.orderedIds();
        int idx = order.isEmpty() ? 0 : (Math.max(0, order.indexOf(skillId)) + 1);
        int total = order.size();

        SkillSpec spec = SkillCatalog.get(skillId);
        String displayName = spec != null ? spec.displayName() : skillId;
        int maxCharges = spec != null ? spec.maxCharges() : 1;
        var activeCombo = st.combos.active(player.getUUID(), now);
        boolean selectedCombo = spec != null && spec.comboChain().enabled()
                && activeCombo != null && activeCombo.skillId().equals(skillId);
        int comboStep = selectedCombo ? activeCombo.nextStepFor(spec.comboChain()) : 0;
        int cdTot = spec != null ? EngineExprSupport.evalCooldownTicks(st, spec, player, comboStep, now) : 0;
        int chargesAvail = st.skillCharges.availableCharges(player.getUUID(), skillId, maxCharges, cdTot, now);
        int cdRem = (int) Math.min(Integer.MAX_VALUE,
                st.skillCharges.rechargeRemainingTicks(player.getUUID(), skillId, maxCharges, cdTot, now));
        int recastRem = recastDisplayTicks(st, player.getUUID(), spec, now);

        var held = st.charges.held(player.getUUID());
        boolean charging = held != null && held.skillId().equals(skillId);
        int heldTicks = charging ? (int) Math.max(0L, now - held.pressTick()) : 0;
        int minTicks = spec != null ? spec.charge().minTicks() : 0;
        int maxTicks = spec != null ? spec.charge().maxTicks() : 0;

        UUID playerId = player.getUUID();
        long comboExpiresTick = selectedCombo ? activeCombo.windowExpiresTick() : 0L;
        var activeSustain = st.sustains.active(playerId);
        String activeSustainId = activeSustain != null ? activeSustain.skillId() : "";
        boolean channeling = activeSustain != null && activeSustain.spec().isChannel();
        var lock = st.controlLocks.get(playerId);
        boolean lockActive = lock != null && !lock.isExpired(now);
        int lockMask = lockActive ? lock.lockMask() : 0;
        long lockExpiresTick = lockActive ? lock.expiresTick() : 0L;
        int lockDurTicks = lockActive ? (int) Math.max(0L, lock.expiresTick() - now) : 0;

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
        syncDock(st, player, order, Math.max(0, idx - 1), activeCombo, activeSustain, now, statusFlags(st, playerId, now));
        syncPreview(st, player, spec, now);
    }

    static void syncStatusDockIfChanged(EngineServerState st, ServerPlayer player, long now) {
        if (player.connection == null) return;
        UUID id = player.getUUID();
        int flags = statusFlags(st, id, now);
        var previous = st.sentDocks.get(id);
        if (flags == (previous != null ? previous.statusFlags() : 0)) return;
        List<String> order = SkillCatalog.orderedIds();
        String selected = getSelectedSkillId(st, id);
        int selectedIndex = Math.max(0, order.indexOf(selected));
        var combo = st.combos.active(id, now);
        var lastHud = st.sentHuds.get(id);
        var skill = SkillCatalog.get(selected);
        if (lastHud != null && skill != null && selected.equals(lastHud.activeSkillId())) {
            int step = skill.comboChain().enabled() && combo != null && selected.equals(combo.skillId())
                    ? combo.nextStepFor(skill.comboChain()) : 0;
            if (lastHud.cooldownTotalTicks() != EngineExprSupport.evalCooldownTicks(st, skill, player, step, now)) {
                // A CC status can also change the selected cooldown. Updating only the dock would
                // hide that change from the periodic quote check, which compares against the dock.
                syncHud(st, player, "", now);
                return;
            }
        }
        // Recompute the dock instead of resending old relative cooldowns. Leave HudSync feedback alone.
        syncDock(st, player, order, selectedIndex, combo, st.sustains.active(id), now, flags);
    }

    private static int statusFlags(EngineServerState st, UUID id, long now) {
        int flags = 0;
        if (st.status.isStunned(id, now)) flags |= EnginePayloads.STATUS_STUN_BIT;
        if (st.status.isSilenced(id, now)) flags |= EnginePayloads.STATUS_SILENCE_BIT;
        if (st.status.isRooted(id, now)) flags |= EnginePayloads.STATUS_ROOT_BIT;
        return flags;
    }

    private static void syncPreview(EngineServerState st, ServerPlayer player, SkillSpec spec, long now) {
        var update = previewUpdate(st, player.getUUID(), player, spec, now);
        if (update != null) PacketDistributor.sendToPlayer(player, update);
    }

    record SentPreview(SkillSpec skill, SkillStageSpec stage, double radius, AimPreviewSpec preview) {
        boolean dynamic() {
            return usesDynamicRadius(stage);
        }
    }

    private static boolean usesDynamicRadius(SkillStageSpec stage) {
        if (stage == null || stage.detector().radiusExpr().isConstant()) return false;
        // Beam, cone, wall and tether previews use motion-specific dimensions, not detector.radius.
        return !(stage.motion() instanceof SkillMotionSpec.CasterAttached
                || stage.motion() instanceof SkillMotionSpec.WallFrame
                || stage.motion() instanceof SkillMotionSpec.LinkedTether);
    }

    static EnginePayloads.SkillPreviewSync previewUpdate(
            EngineServerState st, UUID playerId, ServerPlayer player, SkillSpec spec, long now
    ) {
        var previous = st.sentPreviews.get(playerId);
        int step = 0;
        SkillStageSpec stage = spec == null ? null : spec.entryStage();
        if (spec != null && spec.comboChain().enabled()) {
            var combo = st.combos.active(playerId, now);
            if (combo != null && spec.id().equals(combo.skillId())) step = combo.nextStepFor(spec.comboChain());
            stage = spec.findStage(spec.comboChain().step(step).stageId());
        }
        double radius = stage == null ? 0.0 : stage.detector().radius();
        if (usesDynamicRadius(stage)) {
            // Snapshot current caster state, not future windup, costs, or post-launch interactions.
            var held = st.charges.held(playerId);
            int ticks = held != null && spec.id().equals(held.skillId())
                    ? (int) Math.max(0L, now - held.pressTick()) : 0;
            double ratio = spec.charge().ratioForHeldTicks(ticks); // Also 1.0 for instant casts.
            radius = EngineExprSupport.evalDetectorRadius(st, spec, stage, player, step,
                    ratio, 1.0, 1.0, 1.0, now);
        }
        if (previous != null && previous.skill() == spec && previous.stage() == stage
                && previous.radius() == radius) return null;
        var preview = spec == null ? null : spec.toAimPreviewSpec(stage, radius);
        st.sentPreviews.put(playerId, new SentPreview(spec, stage, radius, preview));
        // A changed source (e.g. an orbit below its minimum outline) need not change the wire image.
        if (previous != null && java.util.Objects.equals(previous.preview(), preview)) return null;
        return new EnginePayloads.SkillPreviewSync(preview);
    }

    private static void syncDock(
            EngineServerState st,
            ServerPlayer player,
            List<String> order,
            int selectedZeroBased,
            dev.runrender.engine.rules.ComboChainTracker.ActiveCombo activeCombo,
            dev.runrender.engine.rules.SustainTracker.ActiveSustain activeSustain,
            long now,
            int statusFlags
    ) {
        UUID playerId = player.getUUID();
        int total = order.size();
        int maxVis = EnginePayloads.MAX_DOCK_ACTIVE_SLOTS;
        int winOffset = computeWindowOffset(selectedZeroBased, total, maxVis);
        int count = Math.min(maxVis, Math.max(0, total - winOffset));

        var slots = new java.util.ArrayList<EnginePayloads.ActiveSlotHud>(count);
        for (int i = 0; i < count; i++) {
            String sid = order.get(winOffset + i);
            SkillSpec s = SkillCatalog.get(sid);
            if (s == null) continue;
            slots.add(activeSlot(st, playerId, player, s, activeCombo, activeSustain, now));
        }

        GrantedPassivesSavedData.ensureLoaded(player.level().getServer(), st);
        st.hudPassivesScratch.clear();
        PassiveService.collectActivePassiveIds(st, playerId, st.hudPassivesScratch);
        int pCount = Math.min(EnginePayloads.MAX_DOCK_PASSIVE_SLOTS, st.hudPassivesScratch.size());
        var passives = new java.util.ArrayList<EnginePayloads.PassiveSlotHud>(pCount);
        for (int i = 0; i < pCount; i++) {
            String pid = st.hudPassivesScratch.get(i);
            var pSpec = SkillCatalog.getPassive(pid);
            if (pSpec == null || !pSpec.enabled()) continue;
            int maxRem = 0;
            int maxTot = 0;
            var rules = pSpec.rules();
            for (int r = 0; r < rules.size(); r++) {
                int rIcd = rules.get(r).icdTicks();
                if (rIcd > 0) {
                    long rem = st.triggers.icdRemaining(playerId, "passive:" + pSpec.id() + ":" + r, now);
                    if (rem > maxRem) {
                        maxRem = (int) Math.min(Integer.MAX_VALUE, rem);
                        maxTot = rIcd;
                    }
                }
            }
            passives.add(new EnginePayloads.PassiveSlotHud(pSpec.id(), pSpec.displayName(), maxRem, maxTot));
        }
        st.hudPassivesScratch.clear();

        var dock = new EnginePayloads.DockSync(slots, selectedZeroBased, winOffset, total, passives, statusFlags);
        if (!dock.equals(st.sentDocks.get(playerId))) {
            st.sentDocks.put(playerId, dock);
            PacketDistributor.sendToPlayer(player, dock);
        }
    }

    // Recasts are legal through the expiry tick. The HUD counts the current tick and uses an exclusive end.
    static int recastDisplayTicks(EngineServerState st, UUID playerId, SkillSpec spec, long now) {
        if (spec == null || !spec.recast().enabled() || !st.recasts.isArmed(playerId, spec.id(), now)) return 0;
        return 1 + st.recasts.remainingTicks(playerId, spec.id(), now);
    }

    static EnginePayloads.ActiveSlotHud activeSlot(
            EngineServerState st, UUID playerId, ServerPlayer player, SkillSpec s,
            dev.runrender.engine.rules.ComboChainTracker.ActiveCombo activeCombo,
            dev.runrender.engine.rules.SustainTracker.ActiveSustain activeSustain, long now
    ) {
        String sid = s.id();
        boolean isComboSkill = s.comboChain().enabled() && activeCombo != null && sid.equals(activeCombo.skillId());
        int cStep = isComboSkill ? activeCombo.nextStepFor(s.comboChain()) : 0;
        int cTotal = s.comboChain().stepCount();
        long cExpires = isComboSkill ? activeCombo.windowExpiresTick() : 0L;
        int cdTot = EngineExprSupport.evalCooldownTicks(st, s, player, cStep, now);
        int avail = st.skillCharges.availableCharges(playerId, sid, s.maxCharges(), cdTot, now);
        int cdRem = (int) Math.min(Integer.MAX_VALUE,
                st.skillCharges.rechargeRemainingTicks(playerId, sid, s.maxCharges(), cdTot, now));
        int recastRem = recastDisplayTicks(st, playerId, s, now);
        long recastExpires = 0L;
        double eCost;
        if (recastRem > 0) {
            recastExpires = Math.min(now, Long.MAX_VALUE - recastRem) + recastRem;
            // As in handlePress, the active stage owns the recast rule, even after a catalog reload.
            // TOO_EARLY previews the upcoming recast cost without consuming or bypassing the delay.
            var recast = st.recasts.peek(playerId, sid, now);
            eCost = EngineExprSupport.evalRecastEnergyCost(st, s, recast.spec(), player, now);
        } else {
            eCost = castEnergyCost(st, player, s, cStep, now);
        }
        boolean sustaining = activeSustain != null && sid.equals(activeSustain.skillId());
        byte mode = resolveCastMode(s);
        return new EnginePayloads.ActiveSlotHud(
                sid, s.displayName(), mode, eCost, cdRem, cdTot,
                avail, s.maxCharges(), recastExpires, cStep, cTotal, cExpires, sustaining);
    }

    private static double castEnergyCost(EngineServerState st, ServerPlayer player, SkillSpec skill, int step, long now) {
        return skill.comboChain().enabled()
                ? EngineExprSupport.evalComboStepEnergyCost(st, skill, skill.comboChain().step(step), step, player, now)
                : EngineExprSupport.evalEnergyCost(st, skill, player, 0, now);
    }

    private static byte resolveCastMode(SkillSpec spec) {
        if (spec.sustain().isToggle()) return EnginePayloads.MODE_TOGGLE;
        if (spec.sustain().isChannel()) return EnginePayloads.MODE_CHANNEL;
        if (spec.comboChain().enabled()) return EnginePayloads.MODE_COMBO;
        if (spec.charge().requiresHold()) return EnginePayloads.MODE_CHARGE;
        return EnginePayloads.MODE_INSTANT;
    }

    static void syncCatalog(ServerPlayer player) {
        if (player == null || player.connection == null) return;
        List<String> order = SkillCatalog.orderedIds();
        var options = new java.util.ArrayList<EnginePayloads.SkillOption>(order.size());
        for (int i = 0; i < order.size(); i++) {
            SkillSpec spec = SkillCatalog.get(order.get(i));
            if (spec == null) continue;
            options.add(catalogOption(spec));
        }
        PacketDistributor.sendToPlayer(player, new EnginePayloads.SkillCatalogSync(options));
    }

    static EnginePayloads.SkillOption catalogOption(SkillSpec spec) {
        // The catalog is a static snapshot. Only advertise a fixed combo cost if all steps agree.
        boolean dynamicCost = !spec.energyCostExpr().isConstant();
        double cost = spec.energyCost();
        var chain = spec.comboChain();
        if (chain.enabled()) {
            cost = chain.step(0).energyCost();
            dynamicCost = false;
            for (var step : chain.steps()) {
                if (!step.energyCostExpr().isConstant() || step.energyCost() != cost) {
                    dynamicCost = true;
                    break;
                }
            }
        }
        var recast = spec.recast();
        if (recast.enabled() && (!recast.energyCostExpr().isConstant() || recast.energyCost() != cost)) {
            dynamicCost = true;
        }
        return new EnginePayloads.SkillOption(spec.id(), spec.displayName(), cost, spec.cooldownTicks(),
                spec.maxCharges(), spec.charge().requiresHold() || spec.sustain().isChannel(),
                dynamicCost, !spec.cooldownExpr().isConstant());
    }

    static boolean shouldSendHud(EngineServerState st, UUID playerId, EnginePayloads.HudSync hud) {
        if (!hud.feedbackKey().isEmpty() || !hud.equals(st.sentHuds.get(playerId))) {
            st.sentHuds.put(playerId, hud);
            return true;
        }
        return false;
    }
}
