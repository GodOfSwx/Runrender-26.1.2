package dev.runrender.runtime.client;

import com.zigythebird.playeranim.animation.PlayerAnimationController;
import com.zigythebird.playeranim.api.PlayerAnimationAccess;
import com.zigythebird.playeranim.api.PlayerAnimationFactory;
import com.zigythebird.playeranimcore.enums.PlayState;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.Identifier;

/**
 * Isolated Player Animation Library (PAL) adapter. Loaded only when
 * {@code player_animation_library} is present on the client so RunRender runs cleanly without PAL.
 */
final class PalAnimationBridge {
    private static final Identifier LAYER = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_pose");
    private static final int LAYER_PRIORITY = 1500;

    private PalAnimationBridge() {}

    static void registerLayer() {
        PlayerAnimationFactory.ANIMATION_DATA_FACTORY.registerFactory(
                LAYER, LAYER_PRIORITY, player -> new PlayerAnimationController(player,
                        (controller, state, setter) -> PlayState.STOP));
    }

    static void apply(SkillPosePayload msg) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(msg.playerId()) instanceof AbstractClientPlayer player)) return;
        if (!(PlayerAnimationAccess.getPlayerAnimationLayer(player, LAYER) instanceof PlayerAnimationController controller)) {
            return;
        }
        switch (msg.action()) {
            case PLAY -> {
                Identifier clipId = Identifier.tryParse(msg.clipId());
                if (clipId != null) {
                    controller.triggerAnimation(clipId);
                }
            }
            case STOP -> controller.stop();
        }
    }
}
