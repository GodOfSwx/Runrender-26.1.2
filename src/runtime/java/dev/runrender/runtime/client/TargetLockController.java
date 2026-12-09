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

/** Chooses a request locally. The server owns the confirmed lock. */
final class TargetLockController {
    private TargetLockController() {}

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
            target = pickTarget(game, TargetingRules.selectRange(spec.range()), spec.targetFilter());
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

    static LivingEntity targetForPreview(Minecraft game, AimPreviewSpec spec, Vec3 eyes, LivingEntity target) {
        if (!spec.allowLockOn() || target == null) return null;
        Vec3 center = target.getBoundingBox().getCenter();
        return eyes.distanceToSqr(center) <= spec.range() * spec.range()
                && SkillAimQueries.hasLineOfSight(game.level, eyes, center) ? target : null;
    }

    private static int pickTarget(Minecraft game, double range, TargetFilter filter) {
        var player = game.player;
        Vec3 eyes = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        var nearby = game.level.getEntities(player, player.getBoundingBox().inflate(range),
                candidate -> SkillAimQueries.canTarget(player, candidate, filter));
        double bestScore = Double.POSITIVE_INFINITY;
        double bestDistance = Double.POSITIVE_INFINITY;
        int bestId = -1;
        for (Entity candidate : nearby) {
            Vec3 center = candidate.getBoundingBox().getCenter();
            double score = TargetingRules.scoreCandidate(center.x - eyes.x, center.y - eyes.y, center.z - eyes.z,
                    look.x, look.y, look.z, range);
            if (score < 0.0 || score > bestScore) continue;
            double distance = eyes.distanceToSqr(center);
            if (score == bestScore && (distance > bestDistance
                    || (distance == bestDistance && candidate.getId() >= bestId))) continue;
            if (!SkillAimQueries.hasLineOfSight(game.level, eyes, center)) continue;
            bestScore = score;
            bestDistance = distance;
            bestId = candidate.getId();
        }
        return bestId;
    }
}
