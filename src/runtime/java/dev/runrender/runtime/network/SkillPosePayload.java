package dev.runrender.runtime.network;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Server-to-client presentation cue for optional player animation playback (e.g. PAL).
 * Purely visual; never drives skill timing, damage, or cancellation.
 */
public record SkillPosePayload(int playerId, Action action, String clipId) implements CustomPacketPayload {
    public enum Action { PLAY, STOP }

    public static final int MAX_CLIP_ID_CHARS = SkillAnimationSpec.MAX_CLIP_ID_CHARS;

    public static final Type<SkillPosePayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_pose"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SkillPosePayload> STREAM_CODEC =
            StreamCodec.of(SkillPosePayload::encode, SkillPosePayload::decode);

    public SkillPosePayload {
        if (action == null) action = Action.STOP;
        if (action == Action.STOP || clipId == null) {
            clipId = "";
        } else {
            String trimmed = clipId.trim();
            clipId = trimmed.length() <= MAX_CLIP_ID_CHARS ? trimmed : trimmed.substring(0, MAX_CLIP_ID_CHARS);
        }
    }

    public static SkillPosePayload play(int playerId, String clipId) {
        return new SkillPosePayload(playerId, Action.PLAY, clipId);
    }

    public static SkillPosePayload stop(int playerId) {
        return new SkillPosePayload(playerId, Action.STOP, "");
    }

    private static void encode(RegistryFriendlyByteBuf buf, SkillPosePayload msg) {
        buf.writeVarInt(msg.playerId);
        buf.writeEnum(msg.action);
        if (msg.action == Action.PLAY) {
            buf.writeUtf(msg.clipId, MAX_CLIP_ID_CHARS);
        }
    }

    private static SkillPosePayload decode(RegistryFriendlyByteBuf buf) {
        int id = buf.readVarInt();
        Action act = buf.readEnum(Action.class);
        String clip = act == Action.PLAY ? buf.readUtf(MAX_CLIP_ID_CHARS) : "";
        return new SkillPosePayload(id, act, clip);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
