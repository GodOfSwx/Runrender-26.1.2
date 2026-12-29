package dev.runrender.runtime.network;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.client.SkillPoseClient;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.Objects;
import java.util.UUID;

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

    /** An optional exact windup marker/transition; clients without this channel receive PLAY. */
    @EventBusSubscriber(modid = RunRenderMod.ID)
    public record Windup(int playerId, UUID playerUuid, long token, Phase phase, String clipId) implements CustomPacketPayload {
        public enum Phase { BEGIN, ACTIVATE }

        public static final Type<Windup> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_pose_windup"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Windup> STREAM_CODEC =
                StreamCodec.of(Windup::encode, Windup::decode);

        public Windup {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(phase, "phase");
            if (token <= 0L) throw new IllegalArgumentException("windup token must be positive");
            clipId = clipId == null ? "" : clipId.trim();
            if (clipId.length() > MAX_CLIP_ID_CHARS) clipId = clipId.substring(0, MAX_CLIP_ID_CHARS);
        }

        private static void encode(RegistryFriendlyByteBuf buf, Windup msg) {
            buf.writeVarInt(msg.playerId);
            buf.writeUUID(msg.playerUuid);
            buf.writeVarLong(msg.token);
            buf.writeEnum(msg.phase);
            buf.writeUtf(msg.clipId, MAX_CLIP_ID_CHARS);
        }

        private static Windup decode(RegistryFriendlyByteBuf buf) {
            return new Windup(buf.readVarInt(), buf.readUUID(), buf.readVarLong(), buf.readEnum(Phase.class),
                    buf.readUtf(MAX_CLIP_ID_CHARS));
        }

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("1").optional().playToClient(TYPE, STREAM_CODEC,
                    (msg, ctx) -> ctx.enqueueWork(() -> SkillPoseClient.applyWindup(msg)));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** A timed pose snapshot only for a client that just began tracking the caster. */
    @EventBusSubscriber(modid = RunRenderMod.ID)
    public record Resume(int playerId, UUID playerUuid, String clipId, long elapsedTicks) implements CustomPacketPayload {
        public static final Type<Resume> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_pose_resume"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Resume> STREAM_CODEC =
                StreamCodec.of(Resume::encode, Resume::decode);

        public Resume {
            Objects.requireNonNull(playerUuid, "playerUuid");
            clipId = clipId == null ? "" : clipId.trim();
            if (clipId.length() > MAX_CLIP_ID_CHARS) clipId = clipId.substring(0, MAX_CLIP_ID_CHARS);
            elapsedTicks = Math.max(0L, elapsedTicks);
        }

        private static void encode(RegistryFriendlyByteBuf buf, Resume msg) {
            buf.writeVarInt(msg.playerId);
            buf.writeUUID(msg.playerUuid);
            buf.writeUtf(msg.clipId, MAX_CLIP_ID_CHARS);
            buf.writeVarLong(msg.elapsedTicks);
        }

        private static Resume decode(RegistryFriendlyByteBuf buf) {
            return new Resume(buf.readVarInt(), buf.readUUID(), buf.readUtf(MAX_CLIP_ID_CHARS), buf.readVarLong());
        }

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            // Separate optional channel: the existing PLAY/STOP format and negotiation are unchanged.
            event.registrar("1").optional().playToClient(TYPE, STREAM_CODEC,
                    (msg, ctx) -> ctx.enqueueWork(() -> SkillPoseClient.resume(msg)));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
