package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Dispatches data-driven {@link SkillAnimationSpec} presentation cues from server-authoritative
 * cast lifecycle transitions to tracking clients (and the caster).
 */
final class SkillPoseSync {
    private SkillPoseSync() {}

    static void sendWindup(ServerPlayer caster, SkillSpec spec) {
        if (caster == null || spec == null) return;
        SkillAnimationSpec anim = spec.animation();
        if (anim.hasWindup()) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                    caster, SkillPosePayload.play(caster.getId(), anim.windupClip()));
        }
    }

    static void sendActive(ServerPlayer caster, SkillSpec spec) {
        if (caster == null || spec == null) return;
        SkillAnimationSpec anim = spec.animation();
        if (anim.hasActive()) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                    caster, SkillPosePayload.play(caster.getId(), anim.activeClip()));
        }
    }

    static void sendCancel(ServerPlayer caster, SkillSpec spec) {
        if (caster == null || spec == null) return;
        SkillAnimationSpec anim = spec.animation();
        if (anim.hasAny() && anim.cancelOnInterrupt()) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                    caster, SkillPosePayload.stop(caster.getId()));
        }
    }
}
