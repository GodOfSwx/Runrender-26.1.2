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
    private static final double SOFT_TARGET_MIN_COS = Math.cos(Math.toRadians(14.0));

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
                    if (player.connection != null) {
                        PacketDistributor.sendToPlayer(player, new EnginePayloads.LockTargetAck(entityId));
                    }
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
        if (!spec.allowLockOn() || player == null) return null;
        double range = castRange(spec);
        var lockState = st.lockedTargets.get(player.getUUID());
        LivingEntity explicit = lockState == null ? null : lockState.resolve(player, spec.targetFilter());
        if (explicit != null) {
            return inRangeAndVisible(player, eyes, explicit, range) ? explicit : null;
        }
        if (!spec.usesTargetLock()) return null;
        return pickCrosshairSoftTarget(player, spec, eyes, range);
    }

    /** Validate the original target of a delayed cast without consulting the current lock or soft-targeting. */
    static LivingEntity resolvePinnedTargetForCast(ServerPlayer player, SkillSpec spec, Vec3 eyes, LivingEntity pinned) {
        if (pinned == null || !spec.allowLockOn() || pinned.level() != player.level()
                || !SkillAimQueries.canTarget(player, pinned, spec.targetFilter())) return null;
        return inRangeAndVisible(player, eyes, pinned, castRange(spec)) ? pinned : null;
    }

    private static double castRange(SkillSpec spec) {
        double range = spec.summaryRange();
        return range > 1.0 ? range : 18.0;
    }

    private static boolean inRangeAndVisible(ServerPlayer player, Vec3 eyes, LivingEntity target, double range) {
        Vec3 center = target.getBoundingBox().getCenter();
        return eyes.distanceToSqr(center) <= range * range && SkillAimQueries.hasLineOfSight(player.level(), eyes, center);
    }

    /** Automatic crosshair soft-target within a tight 14-degree reticle cone and line of sight. */
    private static LivingEntity pickCrosshairSoftTarget(
            ServerPlayer player, SkillSpec spec, Vec3 eyes, double range
    ) {
        Vec3 look = player.getLookAngle();
        var nearby = player.level().getEntities(player, player.getBoundingBox().inflate(range),
                candidate -> SkillAimQueries.canTarget(player, player.getUUID(), candidate, spec.targetFilter()));
        double maxDistSq = range * range;
        double bestScore = Double.POSITIVE_INFINITY;
        double bestDistSq = Double.POSITIVE_INFINITY;
        LivingEntity best = null;
        for (int i = 0; i < nearby.size(); i++) {
            Entity candidate = nearby.get(i);
            if (!(candidate instanceof LivingEntity living)) continue;
            Vec3 center = living.getBoundingBox().getCenter();
            double dx = center.x - eyes.x;
            double dy = center.y - eyes.y;
            double dz = center.z - eyes.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (!(distSq > 1e-12) || distSq > maxDistSq) continue;
            double cos = (dx * look.x + dy * look.y + dz * look.z) / Math.sqrt(distSq);
            if (cos < SOFT_TARGET_MIN_COS) continue;
            double score = 1.0 - Math.min(1.0, cos);
            if (score > bestScore || (score == bestScore && distSq >= bestDistSq)) continue;
            if (!SkillAimQueries.hasLineOfSight(player.level(), eyes, center)) continue;
            bestScore = score;
            bestDistSq = distSq;
            best = living;
        }
        return best;
    }
}
