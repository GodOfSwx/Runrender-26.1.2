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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class SkillPoseClient {
    private static final Identifier LAYER = id("skill_pose");
    private static final Identifier WINDUP = id("ground_slam_windup");
    private static final Identifier IMPACT = id("ground_slam_impact");

    private SkillPoseClient() {}

    @SubscribeEvent
    public static void registerLayer(FMLClientSetupEvent event) {
        event.enqueueWork(() -> PlayerAnimationFactory.ANIMATION_DATA_FACTORY.registerFactory(
                LAYER, 1500, player -> new PlayerAnimationController(player,
                        (controller, state, setter) -> PlayState.STOP)));
    }

    public static void apply(SkillPosePayload msg) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(msg.playerId()) instanceof AbstractClientPlayer player)) return;
        if (!(PlayerAnimationAccess.getPlayerAnimationLayer(player, LAYER) instanceof PlayerAnimationController controller)) return;
        switch (msg.phase()) {
            case WINDUP -> controller.triggerAnimation(WINDUP);
            case IMPACT -> controller.triggerAnimation(IMPACT);
            case CANCEL -> controller.stop();
        }
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(RunRenderMod.ID, path);
    }
}
