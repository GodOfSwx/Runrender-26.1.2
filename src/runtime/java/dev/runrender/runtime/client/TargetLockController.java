package dev.runrender.runtime.client;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.TargetingRules;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

/** Resolves automatic crosshair soft-target locally; keeps explicit server lock API for compatibility. */
final class TargetLockController {
    private static final double SOFT_TARGET_MIN_COS = Math.cos(Math.toRadians(14.0));
    private static int cachedSoftTargetId = -1;

    private TargetLockController() {}

    static void clearSoftTarget() {
        cachedSoftTargetId = -1;
    }

    static void toggle(Minecraft game) {
        if (EngineClientState.isAimLocked()) return;
        if (EngineClientState.lockedEntityId() >= 0) {
            ClientPacketDistributor.sendToServer(new EnginePayloads.SetLockTarget(-1));
            return;
        }
        AimPreviewSpec spec = EngineClientState.activePreview();
        if (spec == null || !spec.allowLockOn() || game.player == null || game.level == null) return;

        long sample = VfxPerfMonitor.beginSample();
        int target;
        try {
            target = pickTarget(game, TargetingRules.selectRange(spec.range()), spec.targetFilter(), TargetingRules.MIN_LOCK_COS);
        } finally {
            VfxPerfMonitor.endTargetTick(sample);
        }
        if (target >= 0) ClientPacketDistributor.sendToServer(new EnginePayloads.SetLockTarget(target));
    }

    static LivingEntity confirmedTarget(Minecraft game, TargetFilter filter) {
        if (game.player == null || game.level == null || EngineClientState.lockedEntityId() < 0) return null;
        Entity target = game.level.getEntity(EngineClientState.lockedEntityId());
        return SkillAimQueries.canTarget(game.player, target, filter) ? (LivingEntity) target : null;
    }

    /** Updates and returns the confirmed lock or automatic crosshair soft-target (20 Hz). */
    static LivingEntity updateAndGetActiveTarget(Minecraft game, AimPreviewSpec spec) {
        LivingEntity locked = confirmedTarget(game, spec == null ? null : spec.targetFilter());
        if (locked != null) {
            cachedSoftTargetId = -1;
            return locked;
        }
        if (spec == null || !spec.allowLockOn() || game.player == null || game.level == null) {
            cachedSoftTargetId = -1;
            return null;
        }
        double effectiveRange = spec.range() > 1.0 ? spec.range() : 18.0;
        long sample = VfxPerfMonitor.beginSample();
        try {
            cachedSoftTargetId = pickTarget(game, effectiveRange, spec.targetFilter(), SOFT_TARGET_MIN_COS);
        } finally {
            VfxPerfMonitor.endTargetTick(sample);
        }
        return cachedSoftTarget(game, spec.targetFilter());
    }

    static LivingEntity activeTarget(Minecraft game, AimPreviewSpec spec) {
        LivingEntity locked = confirmedTarget(game, spec == null ? null : spec.targetFilter());
        if (locked != null) return locked;
        if (spec == null || !spec.allowLockOn()) return null;
        return cachedSoftTarget(game, spec.targetFilter());
    }

    private static LivingEntity cachedSoftTarget(Minecraft game, TargetFilter filter) {
        if (game.player == null || game.level == null || cachedSoftTargetId < 0) return null;
        Entity target = game.level.getEntity(cachedSoftTargetId);
        return SkillAimQueries.canTarget(game.player, target, filter) ? (LivingEntity) target : null;
    }

    static LivingEntity targetForPreview(Minecraft game, AimPreviewSpec spec, Vec3 eyes, LivingEntity target) {
        if (!spec.allowLockOn() || target == null) return null;
        double effectiveRange = spec.range() > 1.0 ? spec.range() : 18.0;
        Vec3 center = target.getBoundingBox().getCenter();
        return eyes.distanceToSqr(center) <= effectiveRange * effectiveRange
                && SkillAimQueries.hasLineOfSight(game.level, eyes, center) ? target : null;
    }

    private static int pickTarget(Minecraft game, double range, TargetFilter filter, double minCos) {
        var player = game.player;
        Vec3 eyes = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        var nearby = game.level.getEntities(player, player.getBoundingBox().inflate(range),
                candidate -> SkillAimQueries.canTarget(player, candidate, filter));
        double bestScore = Double.POSITIVE_INFINITY;
        double bestDistance = Double.POSITIVE_INFINITY;
        int bestId = -1;
        double maxDistSq = range * range;
        for (Entity candidate : nearby) {
            Vec3 center = candidate.getBoundingBox().getCenter();
            double dx = center.x - eyes.x;
            double dy = center.y - eyes.y;
            double dz = center.z - eyes.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (!(distSq > 1e-12) || distSq > maxDistSq) continue;
            double invLen = 1.0 / Math.sqrt(distSq);
            double cos = (dx * look.x + dy * look.y + dz * look.z) * invLen;
            if (cos < minCos) continue;
            double score = 1.0 - Math.min(1.0, cos);
            if (score > bestScore) continue;
            if (score == bestScore && (distSq > bestDistance
                    || (distSq == bestDistance && candidate.getId() >= bestId))) continue;
            if (!SkillAimQueries.hasLineOfSight(game.level, eyes, center)) continue;
            bestScore = score;
            bestDistance = distSq;
            bestId = candidate.getId();
        }
        return bestId;
    }
}
