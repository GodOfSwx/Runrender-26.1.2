package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

/** Handles hold-and-release skill casting ([K]) and quick skill cycling ([G]) with correlation IDs. */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class EngineClientInput {
    private static final KeyMapping.Category ENGINE_CATEGORY =
            new KeyMapping.Category(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine"));
    public static final KeyMapping CAST_SKILL_KEY =
            new KeyMapping("key.runrender.cast_skill", InputConstants.KEY_K, ENGINE_CATEGORY);
    public static final KeyMapping CYCLE_SKILL_KEY =
            new KeyMapping("key.runrender.cycle_skill", InputConstants.KEY_G, ENGINE_CATEGORY);
    public static final KeyMapping LOCK_TARGET_KEY =
            new KeyMapping("key.runrender.lock_target", InputConstants.KEY_R, ENGINE_CATEGORY);

    private static boolean holding;
    private static int activeCorrelationId;
    private static int nextCorrelationId = 1;

    private EngineClientInput() {}

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.registerCategory(ENGINE_CATEGORY);
        event.register(CAST_SKILL_KEY);
        event.register(CYCLE_SKILL_KEY);
        event.register(LOCK_TARGET_KEY);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            clearLocalHold(false);
            return;
        }
        EngineClientState.tickClientState(mc.level.getGameTime());
        if (mc.screen != null || !mc.isWindowActive() || mc.player.isSpectator() || !mc.player.isAlive()) {
            clearLocalHold(true);
            while (CAST_SKILL_KEY.consumeClick()) {}
            while (CYCLE_SKILL_KEY.consumeClick()) {}
            while (LOCK_TARGET_KEY.consumeClick()) {}
            return;
        }

        while (CYCLE_SKILL_KEY.consumeClick()) {
            clearLocalHold(true);
            mc.setScreen(new SkillWheelScreen(CYCLE_SKILL_KEY.isDown() || isWheelKeyPhysicallyDown(mc)));
        }

        while (LOCK_TARGET_KEY.consumeClick()) {
            TargetLockController.toggle(mc);
        }

        while (CAST_SKILL_KEY.consumeClick()) {
            if (!holding) {
                holding = true;
                activeCorrelationId = nextCorrelationId++;
                String skillId = EngineClientState.current().activeSkillId();
                ClientPacketDistributor.sendToServer(new EnginePayloads.SkillInput(
                        skillId, EnginePayloads.InputAction.PRESS, activeCorrelationId));
            }
        }

        if (holding && !CAST_SKILL_KEY.isDown()) {
            holding = false;
            if (EngineClientState.shouldSendReleaseOnKeyUp()) {
                String skillId = EngineClientState.current().activeSkillId();
                ClientPacketDistributor.sendToServer(new EnginePayloads.SkillInput(
                        skillId, EnginePayloads.InputAction.RELEASE, activeCorrelationId));
            }
        }
    }

    @SubscribeEvent
    public static void onMovementInputUpdate(MovementInputUpdateEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && event.getEntity() == mc.player && EngineClientState.isMoveLocked()) {
            event.getInput().keyPresses = Input.EMPTY;
            event.getInput().moveVector = Vec2.ZERO;
        }
    }

    @SubscribeEvent
    public static void onCalculatePlayerTurn(CalculatePlayerTurnEvent event) {
        if (EngineClientState.isAimLocked()) {
            event.setMouseSensitivity(-1.0 / 3.0);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        clearLocalHold(false);
        EngineClientState.clear();
        EngineTelegraphRenderer.clear();
    }

    static void onServerHoldEnded() {
        holding = false;
    }

    static boolean isWheelKeyPhysicallyDown(Minecraft mc) {
        if (mc == null || mc.getWindow() == null || !mc.isWindowActive()) return false;
        var key = CYCLE_SKILL_KEY.getKey();
        return switch (key.getType()) {
            case KEYSYM -> InputConstants.isKeyDown(mc.getWindow(), key.getValue());
            case MOUSE -> org.lwjgl.glfw.GLFW.glfwGetMouseButton(
                    mc.getWindow().handle(), key.getValue()) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
            case SCANCODE -> true; // SCANCODE release is handled by Screen.keyReleased
        };
    }

    private static void clearLocalHold(boolean sendCancel) {
        if (!holding) return;
        holding = false;
        if (sendCancel && Minecraft.getInstance().getConnection() != null) {
            ClientPacketDistributor.sendToServer(new EnginePayloads.SkillInput(
                    EngineClientState.current().activeSkillId(),
                    EnginePayloads.InputAction.CANCEL,
                    activeCorrelationId));
        }
    }
}
