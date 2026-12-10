package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * Universal articulated status overlay layer attached to all {@code LivingEntityRenderer}s and
 * {@code AvatarRenderer}s. Renders active combat statuses directly across the entity's animated
 * limbs and body using vanilla {@link RenderTypes#energySwirl}.
 */
final class EntityStatusOverlayLayer<S extends LivingEntityRenderState, M extends EntityModel<? super S>>
        extends RenderLayer<S, M> {

    private static final float OVERLAY_SCALE = 1.035f;
    private static final float PIVOT_Y = 0.75f;
    private static final int FULL_BRIGHT_LIGHT = 0x00F000F0;

    EntityStatusOverlayLayer(RenderLayerParent<S, M> parent) {
        super(parent);
    }

    @Override
    public void submit(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            S state,
            float yRot,
            float xRot
    ) {
        Integer maskObj = state.getRenderData(ClientEntityStatusVisuals.STATUS_VISUAL_MASK);
        if (maskObj == null) return;
        int mask = maskObj;
        if (mask == 0) return;

        ClientEntityStatusVisuals.ensureTexturesRegistered();
        float age = state.ageInTicks;
        M model = getParentModel();

        int renderedLayers = 0;
        if ((mask & EnginePayloads.VISUAL_SHIELD_BIT) != 0) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_SHIELD,
                    (age * 0.014f) % 1.0f, (age * 0.008f) % 1.0f, 0xFF5EE8FF, renderedLayers++);
        }
        if ((mask & EnginePayloads.VISUAL_FROST_BIT) != 0 && renderedLayers < 2) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_FROST,
                    (age * 0.006f) % 1.0f, (age * 0.004f) % 1.0f, 0xFF90ECFF, renderedLayers++);
        }
        if ((mask & EnginePayloads.VISUAL_SHOCK_BIT) != 0 && renderedLayers < 2) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_SHOCK,
                    (age * 0.048f) % 1.0f, (-age * 0.036f) % 1.0f, 0xFFBAE8FF, renderedLayers++);
        }
        if ((mask & EnginePayloads.VISUAL_BURN_BIT) != 0 && renderedLayers < 2) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_BURN,
                    (age * 0.012f) % 1.0f, (age * 0.032f) % 1.0f, 0xFFFF9A42, renderedLayers++);
        }
        if ((mask & EnginePayloads.VISUAL_STUN_BIT) != 0 && renderedLayers < 2) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_STUN,
                    (age * 0.025f) % 1.0f, 0.0f, 0xFFFFDA6B, renderedLayers++);
        }
        if ((mask & EnginePayloads.VISUAL_MARK_BIT) != 0 && renderedLayers < 2) {
            submitShell(poseStack, collector, model, state, ClientEntityStatusVisuals.TEX_MARK,
                    (age * 0.018f) % 1.0f, (age * 0.018f) % 1.0f, 0xFFFF6E7A, renderedLayers);
        }
    }

    private void submitShell(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            M model,
            S state,
            Identifier texture,
            float scrollU,
            float scrollV,
            int tintArgb,
            int layerIndex
    ) {
        float scale = OVERLAY_SCALE + layerIndex * 0.022f;
        poseStack.pushPose();
        poseStack.translate(0.0f, PIVOT_Y, 0.0f);
        poseStack.scale(scale, scale, scale);
        poseStack.translate(0.0f, -PIVOT_Y, 0.0f);
        collector.order(1 + layerIndex).submitModel(
                model,
                state,
                poseStack,
                RenderTypes.energySwirl(texture, scrollU, scrollV),
                FULL_BRIGHT_LIGHT,
                OverlayTexture.NO_OVERLAY,
                tintArgb,
                null,
                state.outlineColor,
                null
        );
        poseStack.popPose();
    }
}
