package dev.runrender.runtime.client;

import dev.runrender.runtime.network.SkillPosePayload;
import dev.runrender.runtime.network.VfxPayloads;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Bridges network thread payload reception onto the Minecraft client thread. */
public final class ClientPacketHandler {
    private ClientPacketHandler() {}

    public static void handleStart(VfxPayloads.Start payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> ClientVfxManager.handleSyncedStart(payload));
    }

    public static void handleControl(VfxPayloads.Control payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> ClientVfxManager.handleSyncedControl(payload));
    }

    public static void handleSkillPose(SkillPosePayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> SkillPoseClient.apply(payload));
    }
}
