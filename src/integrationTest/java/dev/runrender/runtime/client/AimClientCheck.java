package dev.runrender.runtime.client;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Map;
import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import org.lwjgl.opengl.GL11C;

@EventBusSubscriber(modid = "runrender", value = Dist.CLIENT)
public final class AimClientCheck {
    private static final Path SHARED = Path.of("..").toAbsolutePath().normalize();
    private static final EnumSet<AimPreviewSpec.PreviewTrajectory> SHOWN =
            EnumSet.noneOf(AimPreviewSpec.PreviewTrajectory.class);
    private static final Field SYNCED = field(ClientVfxManager.class, "SYNCED");
    private static final Field LOCAL = field(ClientVfxManager.class, "LOCAL");
    private static boolean fitted;
    private static boolean connect;
    private static boolean lockRequested;
    private static boolean fired;
    private static boolean witnessed;
    private static boolean captureLock;
    private static boolean perfPreview;
    private static boolean pullPreview;
    private static boolean followingEyes;
    private static int globalTicks;
    private static int worldTicks;
    private static boolean seenWorld;
    private static AimPreviewSpec.PreviewTrajectory capturePreview;

    private static Field field(Class<?> type, String name) {
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }

    // This dedicated test runs two real windows. Mouse focus changes must not steer the caster
    // out of the test cone. Apply the scripted view before LocalPlayer sends its rotation.
    @SubscribeEvent
    public static void aim(ClientTickEvent.Pre event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || followingEyes || !mc.getUser().getName().equals("AimCaster")) return;
        mc.player.setYRot(pullPreview && Files.exists(SHARED.resolve("check-free")) ? -90.0F : 0.0F);
        mc.player.setXRot(0.0F);
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) throws Exception {
        var mc = Minecraft.getInstance();
        if (++globalTicks > 2000) {
            LogUtils.getLogger().error("AIM_CLIENT_FAIL timeout");
            mc.stop();
            return;
        }
        boolean observer = mc.getUser().getName().equals("AimWatcher");
        if (observer && !connect && mc.screen instanceof TitleScreen && Files.exists(SHARED.resolve("late-beam"))) {
            String address = "127.0.0.1:" + System.getProperty("runrender.aimTestPort");
            ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(address),
                    new ServerData("Aim check", address, ServerData.Type.OTHER), false, null);
            connect = true;
        }
        if (mc.player == null || mc.level == null || mc.screen != null) {
            if (seenWorld && mc.level == null) mc.stop();
            return;
        }
        seenWorld = true;
        worldTicks++;
        if (!fitted && worldTicks >= 12) {
            mc.getWindow().setWidth(1920);
            mc.getWindow().setHeight(1080);
            mc.getMainRenderTarget().resize(1920, 1080);
            mc.resizeGui();
            VfxPerfMonitor.setEnabled(true);
            if (!observer) EngineClientState.setAlwaysPreview(true);
            fitted = true;
        }
        if (!fitted) return;
        if (witnessed) {
            if (!observer) checkAfterBeam(mc);
            return;
        }
        String stats = VfxPerfMonitor.hudLine2();
        if (!observer && !perfPreview && stats.matches(".*E0 .*T[1-9][0-9]*$")) {
            perfPreview = true;
            var target = mc.getMainRenderTarget();
            LogUtils.getLogger().info("AIM_PERF_VISIBLE gpu={} size={}x{} shaderPack={} {} {}",
                    GL11C.glGetString(GL11C.GL_RENDERER), target.width, target.height,
                    shaderPack(), VfxPerfMonitor.hudLine1(), stats);
        }
        if (!observer && !lockRequested && Files.exists(SHARED.resolve("ready-lock"))) {
            var spec = EngineClientState.activePreview();
            if (spec != null && spec.skillId().equals("aimcheck:beam")) {
                if (!perfPreview) throw new IllegalStateException("Missing standalone preview measurement");
                if (SHOWN.size() != 4) throw new IllegalStateException("Missing preview kinds " + SHOWN);
                if (!spec.allowLockOn()) throw new IllegalStateException("Beam fixture must support target lock");
                LogUtils.getLogger().info("AIM_LOCK_REQUEST yaw={} pitch={} position={}",
                        mc.player.getYRot(), mc.player.getXRot(), mc.player.position());
                TargetLockController.toggle(mc);
                lockRequested = true;
            }
        }
        if (!observer && lockRequested && !fired && EngineClientState.lockedEntityId() >= 0) {
            int expected = Integer.parseInt(Files.readString(SHARED.resolve("ready-lock")));
            if (EngineClientState.lockedEntityId() != expected) throw new IllegalStateException("Wrong confirmed lock");
            captureLock = true;
            ClientPacketDistributor.sendToServer(new EnginePayloads.SkillInput("aimcheck:beam",
                    EnginePayloads.InputAction.PRESS, 81));
            fired = true;
        }
        if (!observer && !fired) return;
        for (Object item : ((Map<?, ?>) SYNCED.get(null)).values()) {
            if (!(item instanceof VfxPlayback beam) || !beam.asset().toString().equals("aimcheck:beam")) continue;
            var muzzle = beam.worldAnchorPosition();
            double len = beam.paramValue("fixture_len");
            if (muzzle.x <= 0.7 || Math.abs(len - 12) > 0.01) continue;
            LogUtils.getLogger().info("AIM_BEAM_WITNESS role={} muzzle={} len={} gameTime={}",
                    observer ? "late-observer" : "caster", muzzle, len, mc.level.getGameTime());
            if (observer) Files.writeString(SHARED.resolve("observer-pass"), muzzle.toString());
            else Files.writeString(SHARED.resolve("caster-pass"), muzzle.toString());
            witnessed = true;
            break;
        }
    }

    private static void checkAfterBeam(Minecraft mc) throws Exception {
        if (!pullPreview && Files.exists(SHARED.resolve("check-pull"))) {
            var current = field(EngineTelegraphRenderer.class, "current").get(null);
            var type = current.getClass();
            var spec = (dev.runrender.engine.model.AimPreviewSpec) field(type, "spec").get(current);
            if (spec != null && spec.skillId().equals("aimcheck:pull") && field(type, "target").getInt(current) >= 0) {
                double x = field(type, "x").getDouble(current);
                double y = field(type, "y").getDouble(current);
                double z = field(type, "z").getDouble(current);
                LogUtils.getLogger().info("AIM_PULL_PREVIEW center=({}, {}, {})", x, y, z);
                Files.writeString(SHARED.resolve("pull-client"), x + " " + y + " " + z);
                pullPreview = true;
            }
        }
        if (followingEyes || !Files.exists(SHARED.resolve("check-free"))
                || EngineClientState.lockedEntityId() >= 0 || Math.abs(mc.player.getYRot() + 90) > 0.01F) return;
        for (Object item : ((Map<?, ?>) SYNCED.get(null)).values()) {
            if (!(item instanceof VfxPlayback beam) || !beam.asset().toString().equals("aimcheck:beam")) continue;
            var muzzle = mc.player.getEyePosition().add(mc.player.getLookAngle().scale(1.45));
            if (beam.worldAnchorPosition().distanceToSqr(muzzle) > 1e-6) continue;
            LogUtils.getLogger().info("AIM_FREE_EYES pass=true muzzle={}", muzzle);
            Files.writeString(SHARED.resolve("free-client"), "ok");
            followingEyes = true;
            break;
        }
    }

    @SubscribeEvent
    public static void renderLevel(RenderLevelStageEvent.AfterTranslucentFeatures event) {
        if (!fitted) return;
        var spec = EngineClientState.activePreview();
        var geometry = event.getLevelRenderState().getRenderData(ClientVfxManager.TELEGRAPH);
        if (!EngineClientState.alwaysPreview() || capturePreview != null || spec == null
                || !spec.skillId().startsWith("aimcheck:") || geometry == null || SHOWN.contains(spec.trajectory())) return;
        if (spec.trajectory() == AimPreviewSpec.PreviewTrajectory.STRAIGHT) {
            if (!((Map<?, ?>) read(SYNCED)).isEmpty() || !((Map<?, ?>) read(LOCAL)).isEmpty()) {
                throw new IllegalStateException("Expected a telegraph with both playback collections empty");
            }
            LogUtils.getLogger().info("AIM_PREVIEW_WITHOUT_EFFECTS pass=true quads={}", geometry.radialQuads + geometry.ribbonQuads);
        }
        SHOWN.add(spec.trajectory());
        capturePreview = spec.trajectory();
    }

    private static Object read(Field field) {
        try { return field.get(null); }
        catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }

    @SubscribeEvent
    public static void frame(RenderFrameEvent.Post event) {
        if (capturePreview == null && !captureLock) return;
        var mc = Minecraft.getInstance();
        var target = mc.getMainRenderTarget();
        String label = capturePreview != null ? capturePreview.name().toLowerCase(java.util.Locale.ROOT) : "locked";
        capturePreview = null;
        captureLock = false;
        LogUtils.getLogger().info("AIM_VISUAL case={} gpu={} size={}x{} shaderPack={} {} {}",
                label, GL11C.glGetString(GL11C.GL_RENDERER), target.width, target.height,
                shaderPack(), VfxPerfMonitor.hudLine1(), VfxPerfMonitor.hudLine2());
        Screenshot.grab(mc.gameDirectory, "aim-" + label + ".png", target, 1, ignored -> {});
    }

    private static String shaderPack() {
        if (!ModList.get().isLoaded("iris")) return "off";
        // Iris is optional. Query the live renderer because configured packs can fail to compile.
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            var instance = api.getMethod("getInstance").invoke(null);
            if (!(boolean) api.getMethod("isShaderPackInUse").invoke(instance)) return "off";
        } catch (ReflectiveOperationException | LinkageError failure) {
            LogUtils.getLogger().warn("Cannot read active Iris shader status", failure);
            return "unknown";
        }
        try {
            var iris = Class.forName("net.irisshaders.iris.Iris");
            var name = (String) iris.getMethod("getCurrentPackName").invoke(null);
            if (name != null && !name.isBlank()) return "on (" + name + ")";
        } catch (ReflectiveOperationException | LinkageError failure) {
            LogUtils.getLogger().warn("Cannot read active Iris shader pack name", failure);
        }
        return "on (name unknown)";
    }
}


