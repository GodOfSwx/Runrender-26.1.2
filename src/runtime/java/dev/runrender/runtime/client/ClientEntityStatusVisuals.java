package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.EnginePayloads;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.PlayerModelType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.renderstate.AvatarRenderStateModifier;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

/**
 * Client cache and NeoForge 26.1.2 render-state/layer wiring for articulated entity status overlays
 * (FROST, SHOCK, SHIELD, BURN, STUN, MARK). Uses vanilla {@code RenderTypes.energySwirl} over the
 * entity's live {@link EntityModel} for full Iris / shader pack compatibility.
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class ClientEntityStatusVisuals {
    static final ContextKey<Integer> STATUS_VISUAL_MASK =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "status_visual_mask"));

    static final Identifier TEX_FROST = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_frost");
    static final Identifier TEX_SHOCK = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_shock");
    static final Identifier TEX_SHIELD = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_shield");
    static final Identifier TEX_BURN = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_burn");
    static final Identifier TEX_STUN = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_stun");
    static final Identifier TEX_MARK = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/status_overlay_mark");

    private static final Int2IntOpenHashMap ENTITY_MASKS = new Int2IntOpenHashMap();
    private static boolean texturesRegistered;

    static {
        ENTITY_MASKS.defaultReturnValue(0);
    }

    private ClientEntityStatusVisuals() {}

    public static void apply(int entityId, int mask) {
        if (mask <= 0) {
            ENTITY_MASKS.remove(entityId);
        } else {
            ENTITY_MASKS.put(entityId, mask);
        }
    }

    static int getMask(int entityId) {
        return ENTITY_MASKS.get(entityId);
    }

    static void clear() {
        ENTITY_MASKS.clear();
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        // Out-of-range clients miss status expiry. Tracking resumes with only nonzero masks.
        if (event.getLevel() instanceof ClientLevel) ENTITY_MASKS.remove(event.getEntity().getId());
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        // A dimension swap can replace the whole entity table without individual leave events.
        if (event.getLevel() instanceof ClientLevel) clear();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
        releaseTextures();
    }

    @SubscribeEvent
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void registerRenderStateModifiers(RegisterRenderStateModifiersEvent event) {
        event.registerEntityModifier((Class) LivingEntityRenderer.class, (entity, state) -> {
            if (entity instanceof LivingEntity living && state instanceof LivingEntityRenderState lrs) {
                int mask = ENTITY_MASKS.get(living.getId());
                if (mask != 0) {
                    lrs.setRenderData(STATUS_VISUAL_MASK, mask);
                }
            }
        });
        event.registerAvatarEntityModifier(new AvatarRenderStateModifier() {
            @Override
            public <T extends Avatar & net.minecraft.client.entity.ClientAvatarEntity> void accept(
                    T avatar, AvatarRenderState state
            ) {
                int mask = ENTITY_MASKS.get(avatar.getId());
                if (mask != 0) {
                    state.setRenderData(STATUS_VISUAL_MASK, mask);
                }
            }
        });
    }

    @SubscribeEvent
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void addLayers(EntityRenderersEvent.AddLayers event) {
        for (PlayerModelType skin : event.getSkins()) {
            AvatarRenderer<?> playerRenderer = event.getPlayerRenderer(skin);
            if (playerRenderer != null) {
                playerRenderer.addLayer(new EntityStatusOverlayLayer(playerRenderer));
            }
        }
        for (EntityType<?> type : event.getEntityTypes()) {
            EntityRenderer<?, ?> renderer = event.getRenderer(type);
            if (renderer instanceof LivingEntityRenderer livingRenderer) {
                livingRenderer.addLayer(new EntityStatusOverlayLayer(livingRenderer));
            }
        }
    }

    static void ensureTexturesRegistered() {
        if (texturesRegistered) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) return;
        var tm = mc.getTextureManager();
        tm.register(TEX_FROST, new DynamicTexture(() -> "runrender_status_frost", generateOverlayTexture(EnginePayloads.VISUAL_FROST_BIT)));
        tm.register(TEX_SHOCK, new DynamicTexture(() -> "runrender_status_shock", generateOverlayTexture(EnginePayloads.VISUAL_SHOCK_BIT)));
        tm.register(TEX_SHIELD, new DynamicTexture(() -> "runrender_status_shield", generateOverlayTexture(EnginePayloads.VISUAL_SHIELD_BIT)));
        tm.register(TEX_BURN, new DynamicTexture(() -> "runrender_status_burn", generateOverlayTexture(EnginePayloads.VISUAL_BURN_BIT)));
        tm.register(TEX_STUN, new DynamicTexture(() -> "runrender_status_stun", generateOverlayTexture(EnginePayloads.VISUAL_STUN_BIT)));
        tm.register(TEX_MARK, new DynamicTexture(() -> "runrender_status_mark", generateOverlayTexture(EnginePayloads.VISUAL_MARK_BIT)));
        texturesRegistered = true;
    }

    static void releaseTextures() {
        if (!texturesRegistered) return;
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && mc.getTextureManager() != null) {
            var tm = mc.getTextureManager();
            tm.release(TEX_FROST);
            tm.release(TEX_SHOCK);
            tm.release(TEX_SHIELD);
            tm.release(TEX_BURN);
            tm.release(TEX_STUN);
            tm.release(TEX_MARK);
        }
        texturesRegistered = false;
    }

    /** Generates a 64x64 seamless tileable energy-swirl texture tailored to each status archetype. */
    private static NativeImage generateOverlayTexture(int bit) {
        int size = 64;
        NativeImage img = new NativeImage(size, size, false);
        for (int y = 0; y < size; y++) {
            double v = y / (double) size;
            for (int x = 0; x < size; x++) {
                double u = x / (double) size;
                double intensity = switch (bit) {
                    case EnginePayloads.VISUAL_FROST_BIT -> {
                        // Crystalline diagonal ice facets + frost veins
                        double d1 = Math.abs(Math.sin((u * 4.0 + v * 4.0) * Math.PI));
                        double d2 = Math.abs(Math.sin((u * 4.0 - v * 4.0) * Math.PI));
                        double vein = Math.pow(1.0 - Math.min(d1, d2), 4.0);
                        double shimmer = 0.22 + 0.16 * Math.sin((u * 6.0 + v * 2.0) * Math.TAU);
                        yield Math.clamp(shimmer + vein * 0.85, 0.0, 1.0);
                    }
                    case EnginePayloads.VISUAL_SHOCK_BIT -> {
                        // Crackling jagged lightning arcs across tile
                        double jitter = 0.08 * Math.sin(v * Math.TAU * 6.0) + 0.04 * Math.cos(v * Math.TAU * 13.0);
                        double bolt1 = Math.abs(Math.sin(((u + jitter) * 3.0 - v * 2.0) * Math.PI));
                        double bolt2 = Math.abs(Math.sin(((u - jitter) * 2.0 + v * 3.0) * Math.PI));
                        double arc = Math.pow(1.0 - Math.min(bolt1, bolt2), 7.0);
                        yield Math.clamp(arc * 1.15, 0.0, 1.0);
                    }
                    case EnginePayloads.VISUAL_SHIELD_BIT -> {
                        // Hex/diamond arcane barrier grid
                        double gx = Math.abs(Math.sin(u * Math.PI * 6.0));
                        double gy = Math.abs(Math.sin((v + 0.5 * Math.floor(u * 6.0)) * Math.PI * 6.0));
                        double edge = Math.pow(1.0 - Math.min(gx, gy), 5.0);
                        yield Math.clamp(0.16 + edge * 0.88, 0.0, 1.0);
                    }
                    case EnginePayloads.VISUAL_BURN_BIT -> {
                        // Rising wavy flame streaks
                        double wave = Math.sin((u * 5.0 + 0.35 * Math.sin(v * Math.TAU * 2.0)) * Math.TAU);
                        double tongue = Math.pow(0.5 + 0.5 * wave, 3.0) * (0.55 + 0.45 * Math.sin(v * Math.TAU * 2.0));
                        yield Math.clamp(tongue, 0.0, 1.0);
                    }
                    case EnginePayloads.VISUAL_STUN_BIT -> {
                        // Horizontal golden rune rings
                        double band = Math.pow(1.0 - Math.abs(Math.sin(v * Math.PI * 4.0)), 4.0);
                        double dash = 0.55 + 0.45 * Math.sin(u * Math.TAU * 6.0);
                        yield Math.clamp(0.14 + band * dash * 0.90, 0.0, 1.0);
                    }
                    default -> {
                        // Crimson mark lattice
                        double diag = Math.pow(1.0 - Math.abs(Math.sin((u * 3.0 + v * 3.0) * Math.PI)), 5.0);
                        yield Math.clamp(0.12 + diag * 0.88, 0.0, 1.0);
                    }
                };
                int lum = Math.clamp((int) Math.round(intensity * 255.0), 0, 255);
                // energySwirl uses additive blending on RGB; keep monochrome white scaled by intensity so tint controls exact hue
                int argb = (lum << 24) | (lum << 16) | (lum << 8) | lum;
                img.setPixel(x, y, argb);
            }
        }
        return img;
    }
}
