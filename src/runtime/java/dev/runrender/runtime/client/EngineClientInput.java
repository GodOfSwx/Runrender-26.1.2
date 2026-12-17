package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ComputeFovModifierEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

/** Handles skill casting ([K]), the skill wheel ([G]) and optional explicit target lock. */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class EngineClientInput {
    private static final Identifier CAST_LOCK_MOVE_MODIFIER_ID =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "cast_lock_move_scale");
    private static final KeyMapping.Category ENGINE_CATEGORY =
            new KeyMapping.Category(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine"));
    public static final KeyMapping CAST_SKILL_KEY =
            new KeyMapping("key.runrender.cast_skill", InputConstants.KEY_K, ENGINE_CATEGORY);
    public static final KeyMapping CYCLE_SKILL_KEY =
            new KeyMapping("key.runrender.cycle_skill", InputConstants.KEY_G, ENGINE_CATEGORY);
    public static final KeyMapping LOCK_TARGET_KEY =
            new KeyMapping("key.runrender.lock_target", InputConstants.UNKNOWN.getValue(), ENGINE_CATEGORY);

    private static boolean holding;
    private static String holdingSkillId = "";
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
        // Drain before all early returns: blocked clicks must not carry into gameplay.
        boolean toggleLock = consumeLockClicks();
        if (mc.player == null || mc.level == null) {
            clearLocalHold(false);
            return;
        }
        EngineClientState.tickClientState(mc.level.getGameTime());
        if (mc.screen != null || !mc.isWindowActive() || mc.player.isSpectator() || !mc.player.isAlive()) {
            clearLocalHold(true);
            while (CAST_SKILL_KEY.consumeClick()) {}
            while (CYCLE_SKILL_KEY.consumeClick()) {}
            return;
        }

        while (CYCLE_SKILL_KEY.consumeClick()) {
            clearLocalHold(true);
            mc.setScreen(new SkillWheelScreen(CYCLE_SKILL_KEY.isDown() || isWheelKeyPhysicallyDown(mc)));
        }

        // The wheel can open in this same tick.
        if (toggleLock && mc.screen == null) TargetLockController.toggle(mc);

        while (CAST_SKILL_KEY.consumeClick()) {
            var press = beginPress();
            if (press != null) ClientPacketDistributor.sendToServer(press);
        }

        boolean keyDown = CAST_SKILL_KEY.isDown();
        if (holding && !keyDown) {
            var release = endPress(false);
            if (release != null) ClientPacketDistributor.sendToServer(release);
        } else if (!holding && !keyDown && EngineClientState.inputSkillId().equals(EngineClientState.current().activeSkillId())
                && (EngineClientState.current().charging() || EngineClientState.current().channeling())) {
            String activeSkill = EngineClientState.current().activeSkillId();
            if (!activeSkill.isEmpty()) {
                ClientPacketDistributor.sendToServer(new EnginePayloads.SkillInput(
                        activeSkill, EnginePayloads.InputAction.RELEASE, activeCorrelationId));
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
    public static void onComputeFovModifier(ComputeFovModifierEvent event) {
        var player = event.getPlayer();
        var moveAttr = player.getAttribute(Attributes.MOVEMENT_SPEED);
        boolean hasCastLock = moveAttr != null && moveAttr.hasModifier(CAST_LOCK_MOVE_MODIFIER_ID);
        if (hasCastLock || EngineClientState.isMoveLocked()) {
            // Suppress vanilla FOV zoom caused by cast-phase MOVEMENT_SPEED=-100% lock.
            event.setNewFovModifier(1.0F);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        consumeLockClicks();
        clearLocalHold(false);
        EngineClientState.clear();
        EngineTelegraphRenderer.clear();
    }

    private static boolean consumeLockClicks() {
        // Until the server confirms, repeated toggles would all send the same request.
        boolean clicked = false;
        while (LOCK_TARGET_KEY.consumeClick()) clicked = true;
        return clicked && !InputConstants.UNKNOWN.equals(LOCK_TARGET_KEY.getKey());
    }

    static void onServerHoldEnded(String skillId) {
        if (!holdingSkillId.isEmpty() && !holdingSkillId.equals(skillId)) return;
        holding = false;
        holdingSkillId = "";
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

    static EnginePayloads.SkillInput beginPress() {
        if (holding) return null;
        holding = true;
        activeCorrelationId = nextCorrelationId++;
        holdingSkillId = EngineClientState.inputSkillId();
        return new EnginePayloads.SkillInput(holdingSkillId, EnginePayloads.InputAction.PRESS, activeCorrelationId);
    }

    static EnginePayloads.SkillInput endPress(boolean cancel) {
        if (!holding) return null;
        holding = false;
        String skill = holdingSkillId.isEmpty() ? EngineClientState.current().activeSkillId() : holdingSkillId;
        holdingSkillId = "";
        if (!cancel && !EngineClientState.shouldSendReleaseOnKeyUp(skill)) return null;
        return new EnginePayloads.SkillInput(skill, cancel ? EnginePayloads.InputAction.CANCEL
                : EnginePayloads.InputAction.RELEASE, activeCorrelationId);
    }

    private static void clearLocalHold(boolean sendCancel) {
        var cancel = endPress(true);
        if (sendCancel && cancel != null && Minecraft.getInstance().getConnection() != null) {
            ClientPacketDistributor.sendToServer(cancel);
        }
    }
}
