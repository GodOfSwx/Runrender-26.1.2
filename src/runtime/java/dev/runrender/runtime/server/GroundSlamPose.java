package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Prototype: only the opt-in demo skill participates. */
final class GroundSlamPose {
    private static final String SKILL_ID = "runrender:demo_ground_slam";

    private GroundSlamPose() {}

    static void signal(ServerPlayer caster, SkillSpec spec, SkillPosePayload.Phase phase) {
        if (caster != null && SKILL_ID.equals(spec.id())) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, new SkillPosePayload(caster.getId(), phase));
        }
    }
}
