package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.TargetingRules;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Manages server-authoritative target locks, LOS hysteresis pruning, and cast target resolution.
 */
final class TargetLockService {
    private TargetLockService() {}

    static void setLockTarget(EngineServerState st, ServerPlayer player, int entityId) {
        if (player == null) return;
        SkillSpec selected = SkillCatalog.get(EngineHudSync.getSelectedSkillId(st, player.getUUID()));
        if (entityId >= 0 && EngineHudSync.canCast(player) && selected != null && selected.allowLockOn()) {
            Entity entity = player.level().getEntity(entityId);
            if (SkillAimQueries.canTarget(player, entity, selected.targetFilter())) {
                Vec3 eyes = player.getEyePosition();
                Vec3 look = player.getLookAngle();
                Vec3 center = entity.getBoundingBox().getCenter();
                if (TargetingRules.scoreCandidate(center.x - eyes.x, center.y - eyes.y, center.z - eyes.z,
                        look.x, look.y, look.z, TargetingRules.selectRange(selected.summaryRange())) >= 0
                        && SkillAimQueries.hasLineOfSight(player.level(), eyes, center)) {
                    st.lockedTargets.put(player.getUUID(), new EngineServerRuntime.LockedTarget((LivingEntity) entity));
                    PacketDistributor.sendToPlayer(player, new EnginePayloads.LockTargetAck(entityId));
                    return;
                }
            }
        }
        st.lockedTargets.remove(player.getUUID());
        if (player.connection != null) {
            PacketDistributor.sendToPlayer(player, new EnginePayloads.LockTargetAck(-1));
        }
    }

    static void clearLock(EngineServerState st, ServerPlayer player) {
        if (player == null) return;
        if (st.lockedTargets.remove(player.getUUID()) != null && player.connection != null) {
            PacketDistributor.sendToPlayer(player, new EnginePayloads.LockTargetAck(-1));
        }
    }

    static void tickLocks(MinecraftServer server, EngineServerState st) {
        var iterator = st.lockedTargets.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            var lockState = entry.getValue();
            SkillSpec selected = SkillCatalog.get(EngineHudSync.getSelectedSkillId(st, entry.getKey()));
            LivingEntity target = (player == null || selected == null) ? null : lockState.resolve(player, selected.targetFilter());
            if (player != null && EngineHudSync.canCast(player) && target != null && selected.allowLockOn()) {
                Vec3 eyes = player.getEyePosition();
                Vec3 center = target.getBoundingBox().getCenter();
                lockState.lostLosTicks = SkillAimQueries.hasLineOfSight(player.level(), eyes, center) ? 0 : lockState.lostLosTicks + 1;
                if (!TargetingRules.shouldDropLock(eyes.distanceToSqr(center),
                        TargetingRules.keepRange(selected.summaryRange()), lockState.lostLosTicks)) continue;
            }
            iterator.remove();
            if (player != null && player.connection != null) {
                PacketDistributor.sendToPlayer(player, new EnginePayloads.LockTargetAck(-1));
            }
        }
    }

    static LivingEntity resolveLockedTargetForCast(EngineServerState st, ServerPlayer player, SkillSpec spec, Vec3 eyes) {
        if (!spec.allowLockOn()) return null;
        var lockState = st.lockedTargets.get(player.getUUID());
        LivingEntity target = lockState == null ? null : lockState.resolve(player, spec.targetFilter());
        if (target == null) return null;
        Vec3 center = target.getBoundingBox().getCenter();
        double range = spec.summaryRange();
        return eyes.distanceToSqr(center) <= range * range && SkillAimQueries.hasLineOfSight(player.level(), eyes, center)
                ? target : null;
    }
}
