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
    /** The PAL layer is shared: track the last cast that actually sent a PLAY. */
    record PoseOwner(long sessionId, EngineServerState.PendingWindup windup, boolean cancelOnInterrupt) {}

    private SkillPoseSync() {}

    static void sendWindup(EngineServerState st, ServerPlayer caster, EngineServerState.PendingWindup windup) {
        SkillAnimationSpec anim = windup.spec().animation();
        if (!anim.hasWindup()) return;
        long sessionId = windup.sustainSessionId();
        var owner = new PoseOwner(sessionId, sessionId > 0 ? null : windup, anim.cancelOnInterrupt());
        play(st, caster, anim.windupClip(), owner);
    }

    static void sendActive(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId) {
        SkillAnimationSpec anim = spec.animation();
        if (!anim.hasActive()) {
            // A sustained looping windup must not outlive the preparation phase.
            if (sessionId > 0) stopSustain(st, caster.getUUID(), caster, sessionId, false);
            return;
        }
        var owner = sessionId > 0 ? new PoseOwner(sessionId, null, anim.cancelOnInterrupt()) : null;
        play(st, caster, anim.activeClip(), owner);
    }

    private static void play(EngineServerState st, ServerPlayer caster, String clip, PoseOwner owner) {
        if (owner != null) st.skillPoses.put(caster.getUUID(), owner);
        else st.skillPoses.remove(caster.getUUID());
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, SkillPosePayload.play(caster.getId(), clip));
    }

    static void cancelWindup(EngineServerState st, ServerPlayer caster, EngineServerState.PendingWindup windup) {
        UUID id = windup.casterUuid();
        if (windup.sustainSessionId() > 0) {
            stopSustain(st, id, caster, windup.sustainSessionId(), true);
            return;
        }
        var owner = st.skillPoses.get(id);
        // An active-only cast never owned a pose; and an older windup cannot stop a newer PLAY.
        if (owner == null || owner.windup() != windup) return;
        st.skillPoses.remove(id);
        if (caster != null && owner.cancelOnInterrupt()) sendStop(caster);
    }

    static void finishWindup(EngineServerState st, EngineServerState.PendingWindup windup) {
        var owner = st.skillPoses.get(windup.casterUuid());
        if (owner != null && owner.windup() == windup) st.skillPoses.remove(windup.casterUuid());
    }

    static void stopSustain(EngineServerState st, UUID casterId, ServerPlayer caster,
                            long sessionId, boolean interrupted) {
        var owner = st.skillPoses.get(casterId);
        if (owner == null || owner.sessionId() != sessionId) return;
        st.skillPoses.remove(casterId);
        if (caster != null && (!interrupted || owner.cancelOnInterrupt())) sendStop(caster);
    }

    private static void sendStop(ServerPlayer caster) {
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, SkillPosePayload.stop(caster.getId()));
    }
}
