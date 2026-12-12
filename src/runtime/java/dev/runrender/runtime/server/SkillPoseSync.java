package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.UUID;

/**
 * Dispatches data-driven {@link SkillAnimationSpec} presentation cues from server-authoritative
 * cast lifecycle transitions to tracking clients (and the caster).
 */
final class SkillPoseSync {
    record SustainPose(long sessionId, boolean cancelOnInterrupt) {}

    private SkillPoseSync() {}

    static void sendWindup(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId) {
        play(st, caster, spec.animation().windupClip(), sessionId, spec.animation().cancelOnInterrupt());
    }

    static void sendActive(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId) {
        SkillAnimationSpec anim = spec.animation();
        if (sessionId > 0 && !anim.hasActive()) {
            // A looping windup must not outlive the preparation phase.
            stopSustain(st, caster.getUUID(), caster, sessionId, false);
        } else {
            play(st, caster, anim.activeClip(), sessionId, anim.cancelOnInterrupt());
        }
    }

    private static void play(EngineServerState st, ServerPlayer caster, String clip, long sessionId, boolean cancel) {
        if (clip.isEmpty()) return;
        if (sessionId > 0) {
            st.sustainPoses.put(caster.getUUID(), new SustainPose(sessionId, cancel));
        } else {
            // The PAL layer is shared. The old sustain no longer owns its contents.
            st.sustainPoses.remove(caster.getUUID());
        }
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, SkillPosePayload.play(caster.getId(), clip));
    }

    static void sendCancel(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId) {
        if (sessionId > 0) {
            if (caster != null) stopSustain(st, caster.getUUID(), caster, sessionId, true);
        } else if (caster != null && spec.animation().hasAny() && spec.animation().cancelOnInterrupt()) {
            st.sustainPoses.remove(caster.getUUID());
            sendStop(caster);
        }
    }

    static void stopSustain(EngineServerState st, UUID casterId, ServerPlayer caster,
                            long sessionId, boolean interrupted) {
        var pose = st.sustainPoses.get(casterId);
        if (pose == null || pose.sessionId() != sessionId) return;
        st.sustainPoses.remove(casterId);
        if (caster != null && (!interrupted || pose.cancelOnInterrupt())) sendStop(caster);
    }

    private static void sendStop(ServerPlayer caster) {
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, SkillPosePayload.stop(caster.getId()));
    }
}
