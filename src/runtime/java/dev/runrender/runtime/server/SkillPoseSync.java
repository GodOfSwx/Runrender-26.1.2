package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.UUID;

/**
 * Dispatches data-driven {@link SkillAnimationSpec} presentation cues from server-authoritative
 * cast lifecycle transitions to tracking clients (and the caster).
 */
final class SkillPoseSync {
    /** The PAL layer is shared: track the last cast that actually sent a PLAY. */
    record PoseOwner(long sessionId, EngineServerState.PendingWindup windup, boolean cancelOnInterrupt,
                     String sustainedActiveClip, long windupToken) {
        PoseOwner(long sessionId, EngineServerState.PendingWindup windup, boolean cancelOnInterrupt,
                  String sustainedActiveClip) {
            this(sessionId, windup, cancelOnInterrupt, sustainedActiveClip, 0L);
        }
    }

    private SkillPoseSync() {}

    static void sendWindup(EngineServerState st, ServerPlayer caster, EngineServerState.PendingWindup windup) {
        SkillAnimationSpec anim = windup.spec().animation();
        if (!anim.hasWindup()) return;
        long sessionId = windup.sustainSessionId();
        long token = anim.hasActive() ? st.nextWindupPoseToken++ : 0L;
        var owner = new PoseOwner(sessionId, windup, anim.cancelOnInterrupt(), null, token);
        SkillPosePayload.Windup cue = token == 0L ? null : new SkillPosePayload.Windup(
                caster.getId(), caster.getUUID(), token, SkillPosePayload.Windup.Phase.BEGIN, anim.windupClip());
        play(st, caster, anim.windupClip(), owner, cue);
    }

    static void sendActive(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId) {
        sendActive(st, caster, spec, sessionId, null);
    }

    static void sendActive(EngineServerState st, ServerPlayer caster, SkillSpec spec, long sessionId,
                           EngineServerState.PendingWindup finishedWindup) {
        SkillAnimationSpec anim = spec.animation();
        if (!anim.hasActive()) {
            // A sustained looping windup must not outlive the preparation phase.
            if (sessionId > 0) stopSustain(st, caster.getUUID(), caster, sessionId, false);
            return;
        }
        var owner = sessionId > 0 ? new PoseOwner(sessionId, null, anim.cancelOnInterrupt(), anim.activeClip()) : null;
        var cue = windupActivation(st, caster.getUUID(), caster.getId(), finishedWindup, anim.activeClip());
        play(st, caster, anim.activeClip(), owner, cue);
    }

    static SkillPosePayload.Windup windupActivation(EngineServerState st, UUID casterId, int entityId,
                                                   EngineServerState.PendingWindup finishedWindup, String activeClip) {
        if (finishedWindup == null) return null;
        var owner = st.skillPoses.get(casterId);
        if (owner == null || owner.windup() != finishedWindup || owner.windupToken() == 0L) return null;
        return new SkillPosePayload.Windup(entityId, casterId, owner.windupToken(),
                SkillPosePayload.Windup.Phase.ACTIVATE, activeClip);
    }

    private static void play(EngineServerState st, ServerPlayer caster, String clip, PoseOwner owner,
                             SkillPosePayload.Windup cue) {
        if (owner != null) st.skillPoses.put(caster.getUUID(), owner);
        else st.skillPoses.remove(caster.getUUID());
        var legacy = SkillPosePayload.play(caster.getId(), clip);
        if (cue == null) {
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, legacy);
            return;
        }
        for (var watcher : caster.level().getChunkSource().chunkMap.getPlayersWatching(caster)) {
            if (watcher != caster) sendWindupCue(watcher, cue, legacy);
        }
        sendWindupCue(caster, cue, legacy);
    }

    private static void sendWindupCue(ServerPlayer recipient, SkillPosePayload.Windup cue, SkillPosePayload legacy) {
        var connection = recipient.connection;
        if (connection == null || !connection.getConnection().isConnected()) return;
        PacketDistributor.sendToPlayer(recipient, windupPlayback(cue, legacy, connection.hasChannel(SkillPosePayload.Windup.TYPE)));
    }

    static CustomPacketPayload windupPlayback(SkillPosePayload.Windup cue, SkillPosePayload legacy, boolean supportsCue) {
        return supportsCue ? cue : legacy;
    }

    static void sendToNewWatcher(EngineServerState st, ServerPlayer watcher, ServerPlayer caster) {
        if (watcher == caster || !caster.isAlive() || watcher.level() != caster.level()) return;
        var resume = trackingPose(st, caster.getUUID(), caster.getId(), caster.level().getGameTime());
        if (resume == null) return;
        var connection = watcher.connection;
        // Fake players can have a packet listener but no Netty channel to negotiate.
        if (connection == null || !connection.getConnection().isConnected()
                || !connection.hasChannel(SkillPosePayload.Resume.TYPE)) return;
        PacketDistributor.sendToPlayer(watcher, resume);
    }

    static SkillPosePayload.Resume trackingPose(EngineServerState st, UUID casterId, int entityId, long now) {
        var owner = st.skillPoses.get(casterId);
        if (owner == null || owner.sustainedActiveClip() == null) return null;
        var sustain = st.sustains.active(casterId);
        if (sustain == null || sustain.sessionId() != owner.sessionId() || sustain.isPreparing()
                || now < sustain.startedTick() || now >= sustain.expiresTick()) return null;
        return new SkillPosePayload.Resume(entityId, casterId, owner.sustainedActiveClip(), now - sustain.startedTick());
    }

    static void cancelWindup(EngineServerState st, ServerPlayer caster, EngineServerState.PendingWindup windup) {
        UUID id = windup.casterUuid();
        if (windup.sustainSessionId() > 0) {
            stopSustain(st, id, caster, windup.sustainSessionId(), true);
            return;
        }
        var owner = takeOrdinaryWindupPose(st, windup);
        if (caster != null && owner != null && owner.cancelOnInterrupt()) sendStop(caster);
    }

    static void finishWindup(EngineServerState st, ServerPlayer caster, EngineServerState.PendingWindup windup) {
        var cue = finishWindupPose(st, windup, caster.getId());
        if (cue != null) PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster, cue);
    }

    static SkillPosePayload finishWindupPose(EngineServerState st, EngineServerState.PendingWindup windup, int entityId) {
        // Active PLAY has already replaced this owner; only a surviving windup-only pose needs STOP.
        return takeOrdinaryWindupPose(st, windup) == null ? null : SkillPosePayload.stop(entityId);
    }

    private static PoseOwner takeOrdinaryWindupPose(EngineServerState st, EngineServerState.PendingWindup windup) {
        UUID id = windup.casterUuid();
        var owner = st.skillPoses.get(id);
        // An active-only cast never owned a pose; and an older windup cannot stop a newer PLAY.
        if (owner == null || owner.sessionId() != 0L || owner.windup() != windup) return null;
        st.skillPoses.remove(id);
        return owner;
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
