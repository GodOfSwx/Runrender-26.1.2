package dev.runrender.runtime.network;

import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.client.SkillPoseClient;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Server-to-client presentation cues only. PAL never controls skill damage or cancellation. */
public record SkillPosePayload(int playerId, Phase phase) implements CustomPacketPayload {
    public enum Phase { WINDUP, IMPACT, CANCEL }

    public static final Type<SkillPosePayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "ground_slam_pose"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SkillPosePayload> STREAM_CODEC =
            StreamCodec.of((buf, msg) -> {
                buf.writeVarInt(msg.playerId());
                buf.writeEnum(msg.phase());
            }, buf -> new SkillPosePayload(buf.readVarInt(), buf.readEnum(Phase.class)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    static void register(PayloadRegistrar registrar) {
        registrar.playToClient(TYPE, STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> SkillPoseClient.apply(msg)));
    }
}
