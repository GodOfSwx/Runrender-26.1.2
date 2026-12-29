package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.SkillPosePayload;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import org.slf4j.Logger;

/**
 * Client-side entry point for optional player skill animations.
 * Keeps all PAL class references isolated inside {@link PalAnimationBridge} so clients without
 * {@code player_animation_library} run cleanly without missing-class errors.
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class SkillPoseClient {
    static final String PAL_MOD_ID = "player_animation_library";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile boolean palAvailable;

    private SkillPoseClient() {}

    @SubscribeEvent
    public static void registerLayer(FMLClientSetupEvent event) {
        if (!ModList.get().isLoaded(PAL_MOD_ID)) {
            palAvailable = false;
            return;
        }
        event.enqueueWork(() -> {
            try {
                PalAnimationBridge.registerLayer();
                palAvailable = true;
                LOGGER.info("Registered RunRender PAL skill pose animation layer");
            } catch (Throwable ex) {
                palAvailable = false;
                LOGGER.warn("Failed to initialize optional PAL animation layer; disabling player skill poses", ex);
            }
        });
    }

    public static boolean isPalAvailable() {
        return palAvailable;
    }

    public static void apply(SkillPosePayload msg) {
        if (!palAvailable || msg == null) return;
        try {
            PalAnimationBridge.apply(msg);
        } catch (Throwable ex) {
            palAvailable = false;
            LOGGER.warn("Disabling optional PAL animation playback after unexpected error", ex);
        }
    }

    public static void applyWindup(SkillPosePayload.Windup msg) {
        if (!palAvailable || msg == null) return;
        try {
            PalAnimationBridge.applyWindup(msg);
        } catch (RuntimeException | LinkageError ex) {
            LOGGER.warn("Could not apply optional PAL windup transition", ex);
        }
    }

    public static void resume(SkillPosePayload.Resume msg) {
        if (!palAvailable || msg == null) return;
        try {
            PalAnimationBridge.resume(msg);
        } catch (RuntimeException | LinkageError ex) {
            LOGGER.warn("Could not resume optional PAL skill pose", ex);
        }
    }
}
