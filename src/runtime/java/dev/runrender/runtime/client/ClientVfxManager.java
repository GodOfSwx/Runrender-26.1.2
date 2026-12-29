package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.VfxPayloads;
import dev.runrender.runtime.server.SkillCatalog;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/** Central client VFX coordinator handling server-synced effects, local Workbench previews, /vdf commands, and F8 UI. */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class ClientVfxManager {
    public static final ContextKey<List<VfxGeometry>> GEOMETRY =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx_geometry"));
    public static final ContextKey<VfxGeometry> MARKER =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx_marker"));
    public static final ContextKey<VfxGeometry> TELEGRAPH =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_telegraph"));
    public static final ContextKey<VfxGeometry> TERRAIN_FX =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "terrain_vfx"));
    public static final ContextKey<VfxGeometry> ATTACHED_FX =
            new ContextKey<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "entity_attached_vfx"));

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final VfxGeometry WORKBENCH_MARKER = new VfxGeometry(0L);
    private static final VfxFrameBudget FRAME_BUDGET = new VfxFrameBudget();
    private static final int FRAME_GEOMETRY_RING_SIZE = 4;
    private static final VfxGeometry.FrameList[] FRAME_GEOMETRIES_RING = createFrameGeometryRing();
    private static int frameGeometrySlot = 0;
    private static int slotsToRetire;

    private static VfxGeometry.FrameList[] createFrameGeometryRing() {
        var ring = new VfxGeometry.FrameList[FRAME_GEOMETRY_RING_SIZE];
        for (int i = 0; i < ring.length; i++) {
            ring[i] = new VfxGeometry.FrameList();
        }
        return ring;
    }

    static List<VfxGeometry> acquireFrameGeometryList() {
        List<VfxGeometry> slot = FRAME_GEOMETRIES_RING[frameGeometrySlot];
        frameGeometrySlot = (frameGeometrySlot + 1) & (FRAME_GEOMETRY_RING_SIZE - 1);
        slot.clear();
        return slot;
    }
    private static final double PREVIEW_DISTANCE = 8.2;
    private static final int MAX_LOCAL = 16;
    // Cosmetic admission only: reserve headroom for nearby/player-attached effects.
    // An admitted effect is never evicted to make room for an unrelated start.
    private static final int MAX_SYNCED = 64;
    private static final SyncedVfxBudget SYNCED_BUDGET = new SyncedVfxBudget(MAX_SYNCED, 8, 8, 2);
    private static final PlaybackFrustum FRUSTUM = new PlaybackFrustum();
    // Test-branch A/B switch. Only the GPU path participates.
    private static final boolean FAIR_PARTICLE_MESH = Boolean.parseBoolean(
            System.getProperty("runrender.fairParticleMesh", "true"));
    private static final ParticleMeshPlan PARTICLE_MESHES =
            new ParticleMeshPlan(MAX_SYNCED + MAX_LOCAL, FRUSTUM);
    private static final VfxPlayback[] NEAREST_FIRST = new VfxPlayback[MAX_SYNCED + MAX_LOCAL];
    private static final double PRIORITY_DISTANCE_SQ = 16.0 * 16.0;

    private static final KeyMapping.Category KEY_CATEGORY =
            new KeyMapping.Category(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx"));
    static final KeyMapping WORKBENCH_KEY =
            new KeyMapping("key.runrender.workbench", InputConstants.KEY_F8, KEY_CATEGORY);

    private static final Map<Long, VfxPlayback> SYNCED = new LinkedHashMap<>();
    private static final Map<Integer, VfxPlayback> LOCAL = new LinkedHashMap<>();
    private static VfxPlayback[] activeScratch = new VfxPlayback[16];
    private static final Map<Identifier, Map<String, Double>> workbenchParams = new HashMap<>();
    private static final WorkbenchParamPresets<Identifier> PRESETS = new WorkbenchParamPresets<>();
    private static ClientLevel activeWorld;
    private static ClientLevel markerWorld;
    private static WorkbenchAnchor lastFixedMarkerAnchor;
    private static int nextLocalId = 1;
    private static int selectedLocalId = -1;
    private static Identifier selectedAsset;
    private static String selectedPhaseFilter = null;
    private static String searchText = "";
    private static boolean stackMode = false;
    private static boolean singleClickPlay = true;
    private static boolean attachToMe = false;
    private static boolean attachFromEyes = false;
    private static boolean markerEnabled = false;
    private static boolean transformOpen = false;
    private static boolean loopPhaseMode = true;
    private static final Set<Identifier> PINNED = new LinkedHashSet<>();
    private static long pinnedGeneration = 0L;
    private static double wbOffX = 0.0, wbOffY = 0.0, wbOffZ = 0.0, wbYawDeg = 0.0;

    private ClientVfxManager() {}

    @SubscribeEvent
    public static void registerReloadListeners(AddClientReloadListenersEvent event) {
        SkillCatalog.setPostReloadAuditHook(SkillVdfContractAudit::auditLoadedCatalogs);
        event.addListener(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vdf"),
                VdfAssetCatalog.createReloadListener());
    }

    @SubscribeEvent
    public static void registerPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(VfxGeometry.ADDITIVE_COLOR_PIPELINE);
        event.registerPipeline(VfxGeometry.ADDITIVE_CAPSULE_PIPELINE);
        event.registerPipeline(VfxGeometry.ALPHA_CAPSULE_PIPELINE);
        event.registerPipeline(VfxGeometry.MESH_SOLID_PIPELINE);
        event.registerPipeline(VfxGeometry.MESH_TEXTURED_SOLID_PIPELINE);
        event.registerPipeline(VfxGeometry.MESH_TEXTURED_ADDITIVE_PIPELINE);
        GpuMeshCache.registerPipelines(event);
        VolumeRaymarchPipeline.registerPipelines(event);
        SoftVolumePipeline.registerPipelines(event);
        DistortionPipeline.registerPipelines(event);
    }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.registerCategory(KEY_CATEGORY);
        event.register(WORKBENCH_KEY);
    }

    @SubscribeEvent
    public static void registerCommands(RegisterClientCommandsEvent event) {
        var play = Commands.literal("play").then(Commands.argument("effect", IdentifierArgument.id())
                .executes(context -> playLocal(context.getSource(), IdentifierArgument.getId(context, "effect"))));
        var phase = Commands.literal("phase").then(Commands.argument("effect", IdentifierArgument.id())
                .then(Commands.argument("phaseId", StringArgumentType.word())
                        .executes(context -> playLocal(context.getSource(), PREVIEW_DISTANCE,
                                List.of(new Spawn(IdentifierArgument.getId(context, "effect"), 0)),
                                StringArgumentType.getString(context, "phaseId"), true))));
        var signal = Commands.literal("signal").then(Commands.argument("name", StringArgumentType.word())
                .executes(context -> signalLocal(StringArgumentType.getString(context, "name"))));
        var ui = Commands.literal("ui").executes(context -> openWorkbench());
        var stop = Commands.literal("stop").executes(context -> stopAllLocal())
                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .executes(context -> stopLocal(context.getSource(), IntegerArgumentType.getInteger(context, "id"))));
        var perf = Commands.literal("perf")
                .executes(context -> perfCommand(context.getSource(), "toggle"))
                .then(Commands.literal("on").executes(context -> perfCommand(context.getSource(), "on")))
                .then(Commands.literal("off").executes(context -> perfCommand(context.getSource(), "off")))
                .then(Commands.literal("reset").executes(context -> perfCommand(context.getSource(), "reset")))
                .then(Commands.literal("vertices")
                        .executes(ctx -> vertexPerfCommand(ctx.getSource(), null))
                        .then(Commands.literal("on").executes(ctx -> vertexPerfCommand(ctx.getSource(), true)))
                        .then(Commands.literal("off").executes(ctx -> vertexPerfCommand(ctx.getSource(), false))))
                .then(Commands.literal("trail-lod")
                        .executes(ctx -> trailLodCommand(ctx.getSource(), null))
                        .then(Commands.literal("on").executes(ctx -> trailLodCommand(ctx.getSource(), true)))
                        .then(Commands.literal("off").executes(ctx -> trailLodCommand(ctx.getSource(), false))))
                .then(Commands.literal("capture")
                        .executes(ctx -> capturePerfCommand(ctx.getSource(), "status"))
                        .then(Commands.literal("start")
                                .executes(ctx -> capturePerfCommand(ctx.getSource(), "start"))
                                .then(Commands.literal("volume")
                                        .executes(ctx -> capturePerfCommand(ctx.getSource(), "start-volume")))
                                .then(Commands.literal("geometry")
                                        .executes(ctx -> capturePerfCommand(ctx.getSource(), "start-geometry"))))
                        .then(Commands.literal("save").executes(ctx -> capturePerfCommand(ctx.getSource(), "save")))
                        .then(Commands.literal("discard").executes(ctx -> capturePerfCommand(ctx.getSource(), "discard"))));
        var preview = Commands.literal("preview")
                .executes(context -> previewCommand(context.getSource(), !EngineClientState.alwaysPreview()))
                .then(Commands.literal("toggle").executes(context -> previewCommand(
                        context.getSource(), !EngineClientState.alwaysPreview())))
                .then(Commands.literal("on").executes(context -> previewCommand(context.getSource(), true)))
                .then(Commands.literal("off").executes(context -> previewCommand(context.getSource(), false)));
        var shaders = Commands.literal("shaders")
                .executes(context -> shadersCommand(context.getSource(), null))
                .then(Commands.literal("auto").executes(context -> shadersCommand(context.getSource(), ShaderPackCompat.Mode.AUTO)))
                .then(Commands.literal("gpu").executes(context -> shadersCommand(context.getSource(), ShaderPackCompat.Mode.FORCE_GPU)))
                .then(Commands.literal("vanilla").executes(context -> shadersCommand(context.getSource(), ShaderPackCompat.Mode.FORCE_VANILLA)))
                .then(Commands.literal("off").executes(context -> shadersCommand(context.getSource(), ShaderPackCompat.Mode.FORCE_VANILLA)));
        var juice = Commands.literal("juice")
                .executes(context -> juiceCommand(context.getSource(), "toggle"))
                .then(Commands.literal("on").executes(context -> juiceCommand(context.getSource(), "on")))
                .then(Commands.literal("off").executes(context -> juiceCommand(context.getSource(), "off")))
                .then(Commands.literal("toggle").executes(context -> juiceCommand(context.getSource(), "toggle")));
        event.getDispatcher().register(Commands.literal("vdf").then(play).then(phase).then(signal).then(ui)
                .then(stop).then(perf).then(preview).then(shaders).then(juice)
                .then(VfxRenderToggle.VOLUME.command())
                .then(VfxRenderToggle.LIGHT_POOL.command())
                .then(VfxRenderToggle.MINIMAL.command()));
    }

    private static int juiceCommand(CommandSourceStack source, String action) {
        switch (action) {
            case "on" -> ClientScreenJuice.setEnabled(true);
            case "off" -> ClientScreenJuice.setEnabled(false);
            default -> ClientScreenJuice.toggle();
        }
        String status = ClientScreenJuice.isEnabled()
                ? "Screen Juice (Vignette/Impact Flash): BẬT (dùng /vdf juice off để tắt)."
                : "Screen Juice (Vignette/Impact Flash): TẮT.";
        source.sendSuccess(() -> Component.literal(status), false);
        return 1;
    }

    private static int shadersCommand(CommandSourceStack source, ShaderPackCompat.Mode next) {
        if (next != null) {
            ShaderPackCompat.setMode(next);
        }
        String msg = "VFX Shader Mode: " + ShaderPackCompat.mode()
                + " | iris=" + ShaderPackCompat.isIrisPresent()
                + " | shaderPackActive=" + ShaderPackCompat.isShaderPackActive()
                + " | " + VfxRenderToggle.status();
        source.sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int previewCommand(CommandSourceStack source, boolean always) {
        EngineClientState.setAlwaysPreview(always);
        source.sendSuccess(() -> Component.translatable(always
                ? "commands.runrender.telegraph.always" : "commands.runrender.telegraph.charging"), false);
        return 1;
    }

    private static int perfCommand(CommandSourceStack source, String action) {
        switch (action) {
            case "on" -> VfxPerfMonitor.setEnabled(true);
            case "off" -> VfxPerfMonitor.setEnabled(false);
            case "reset" -> VfxPerfMonitor.resetStats();
            default -> VfxPerfMonitor.toggle();
        }
        String status = switch (action) {
            case "reset" -> VfxPerfMonitor.isEnabled()
                    ? "Đã reset bộ đếm VFX Perf (đang BẬT)."
                    : "Đã reset bộ đếm VFX Perf (đang TẮT).";
            default -> VfxPerfMonitor.isEnabled()
                    ? "VFX Perf HUD: BẬT (dùng /vdf perf off để tắt)."
                    : "VFX Perf HUD: TẮT.";
        };
        source.sendSuccess(() -> Component.literal(status), false);
        return 1;
    }

    private static int vertexPerfCommand(CommandSourceStack source, Boolean enabled) {
        if (enabled != null && !VfxPerfMonitor.setVertexTiming(enabled)) {
            source.sendFailure(Component.literal("Đang ghi CSV. Lưu hoặc hủy lượt đo trước khi đổi bộ đo vertex."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("QuadBatch.render CPU timing: "
                + (VfxPerfMonitor.isVertexTiming() ? "ON" : "OFF")), false);
        return 1;
    }

    private static int trailLodCommand(CommandSourceStack source, Boolean enabled) {
        if (enabled != null && !VfxPerfMonitor.setTrailLodEnabled(enabled)) {
            source.sendFailure(Component.literal("Hãy lưu CSV trước khi đổi chế độ vệt."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Trial trail LOD: "
                + (VfxPerfMonitor.isTrailLodEnabled() ? "ON" : "OFF (full detail)")), false);
        return 1;
    }

    private static int capturePerfCommand(CommandSourceStack source, String action) {
        switch (action) {
            case "start", "start-volume", "start-geometry" -> {
                boolean volume = action.equals("start-volume");
                boolean geometry = action.equals("start-geometry");
                if (!VfxPerfMonitor.startCapture(volume, geometry)) {
                    source.sendFailure(Component.literal("Bật /vdf perf on và lưu hoặc hủy lượt CSV trước khi bắt đầu."));
                    return 0;
                }
                source.sendSuccess(() -> Component.literal((geometry ? "Đang ghi CSV chi tiết geometry và volume."
                        : volume ? "Đang ghi CSV chi tiết volume."
                        : "Đang ghi frame CSV.") + " Dùng /vdf perf capture save để lưu."), false);
            }
            case "save" -> {
                int frames = VfxPerfMonitor.captureSize();
                if (frames == 0) {
                    source.sendFailure(Component.literal("Chưa có khung hình nào để lưu."));
                    return 0;
                }
                try {
                    var dir = Minecraft.getInstance().gameDirectory.toPath().resolve("runrender-perf");
                    var file = VfxPerfMonitor.saveCapture(dir);
                    source.sendSuccess(() -> Component.literal("Đã lưu " + frames + " khung: " + file.toAbsolutePath()), false);
                } catch (IOException e) {
                    LOGGER.warn("Could not save RunRender frame capture", e);
                    source.sendFailure(Component.literal("Không lưu được CSV; dữ liệu vẫn giữ trong phiên để thử lại."));
                    return 0;
                }
            }
            case "discard" -> {
                VfxPerfMonitor.discardCapture();
                source.sendSuccess(() -> Component.literal("Đã bỏ dữ liệu CSV chưa lưu."), false);
            }
            default -> source.sendSuccess(() -> Component.literal("Frame CSV: " + VfxPerfMonitor.captureSize()
                    + " khung (" + (VfxPerfMonitor.isCaptureRecording() ? "đang ghi"
                    : VfxPerfMonitor.isCaptureFull() ? "đầy, dùng capture save" : "đã dừng") + ")."), false);
        }
        return 1;
    }

    static int openWorkbench() {
        var game = Minecraft.getInstance();
        if (game.level == null || game.player == null) return 0;
        game.execute(() -> {
            if (game.screen instanceof VdfWorkbenchScreen) {
                game.setScreen(null);
            } else {
                lastFixedMarkerAnchor = null;
                game.setScreen(new VdfWorkbenchScreen());
            }
        });
        return 1;
    }

    static boolean isStackMode() { return stackMode; }
    static void setStackMode(boolean v) { stackMode = v; }
    static boolean isSingleClickPlay() { return singleClickPlay; }
    static void toggleSingleClickPlay() { singleClickPlay = !singleClickPlay; }
    static boolean isAttachToMe() { return attachToMe; }
    static void setAttachToMe(boolean v) {
        if (attachToMe != v) lastFixedMarkerAnchor = null;
        attachToMe = v;
    }
    static boolean isAttachFromEyes() { return attachFromEyes; }
    static void toggleAttachPoint() { attachFromEyes = !attachFromEyes; }
    static boolean isMarkerEnabled() { return markerEnabled; }
    static void setMarkerEnabled(boolean v) { markerEnabled = v; }
    static boolean isTransformOpen() { return transformOpen; }
    static void toggleTransformOpen() { transformOpen = !transformOpen; }
    static void setTransformOpenIfNeeded(boolean v) { transformOpen = v; }
    static boolean isLockPhaseMode() { return selectedPhaseFilter != null; }
    static boolean isLoopPhaseMode() { return loopPhaseMode; }
    static void setLoopPhaseMode(boolean v) { loopPhaseMode = v; }
    static String getSearchText() { return searchText; }
    static void setSearchText(String s) { searchText = s == null ? "" : s; }
    static Identifier getSelectedAsset() { return selectedAsset; }
    static void setSelectedAsset(Identifier id) {
        if (!Objects.equals(selectedAsset, id)) {
            lastFixedMarkerAnchor = null;
            selectedAsset = id;
            var match = selectedPlayback();
            selectedLocalId = match == null ? -1 : Math.toIntExact(match.id());
            selectedPhaseFilter = match != null && match.isPhaseLocked() ? match.currentPhase() : null;
        }
    }
    static String getSelectedPhaseFilter() { return selectedPhaseFilter; }
    static void setSelectedPhaseFilter(String p) { selectedPhaseFilter = p; }
    static boolean isPinned(Identifier id) { return id != null && PINNED.contains(id); }
    static long pinnedGeneration() { return pinnedGeneration; }
    static void togglePin(Identifier id) {
        if (id == null) return;
        if (!PINNED.add(id)) PINNED.remove(id);
        pinnedGeneration++;
    }

    static boolean isAssetRunning(Identifier id) {
        if (id == null) return false;
        for (VfxPlayback p : LOCAL.values()) {
            if (p.asset().equals(id)) return true;
        }
        return false;
    }

    static String workbenchKeyName() {
        return WORKBENCH_KEY.getTranslatedKeyMessage().getString();
    }

    // The last edit seeds an unplayed asset. A live preview always owns all four of its axes.
    static double wbOffX() { var pb = selectedPlayback(); return pb == null ? wbOffX : pb.offsetX(); }
    static double wbOffY() { var pb = selectedPlayback(); return pb == null ? wbOffY : pb.offsetY(); }
    static double wbOffZ() { var pb = selectedPlayback(); return pb == null ? wbOffZ : pb.offsetZ(); }
    static double wbYawDeg() { var pb = selectedPlayback(); return pb == null ? wbYawDeg : pb.yawOffsetDeg(); }

    static void setWorkbenchTransform(double dx, double dy, double dz, double yawDeg) {
        wbOffX = dx;
        wbOffY = dy;
        wbOffZ = dz;
        wbYawDeg = yawDeg;
        VfxPlayback pb = selectedPlayback();
        if (pb != null) pb.setTransform(dx, dy, dz, yawDeg);
    }

    static void resetWorkbenchTransform() {
        setWorkbenchTransform(0.0, 0.0, 0.0, 0.0);
    }

    static boolean hasActiveLocal() {
        return !LOCAL.isEmpty();
    }

    static List<VfxPlayback> activeLocalList() {
        return List.copyOf(LOCAL.values());
    }

    /** Transport, transforms and marker all use the same local instance, never a different asset. */
    static VfxPlayback selectedPlayback() {
        VfxPlayback direct = LOCAL.get(selectedLocalId);
        if (direct != null && (selectedAsset == null || selectedAsset.equals(direct.asset()))) return direct;
        // LOCAL is in spawn order. A reload replaces an instance under the same ID, not a new selection.
        VfxPlayback match = null;
        for (VfxPlayback pb : LOCAL.values()) {
            if (selectedAsset == null || selectedAsset.equals(pb.asset())) match = pb;
        }
        return match;
    }

    // Defer the drawer choice until F8 opens: a short-lived command may already have ended.
    static void rememberCommandPreview(int id) {
        selectedLocalId = id;
    }

    static void selectWorkbenchPreview() {
        // A later drawer click replaces the command ID or clears it for an unplayed selection.
        VfxPlayback preview = LOCAL.get(selectedLocalId);
        if (preview == null) preview = selectedPlayback();
        if (preview != null) selectLocal(Math.toIntExact(preview.id()));
    }

    static void selectLocal(int id) {
        var preview = LOCAL.get(id);
        if (preview == null) return;
        if (selectedLocalId != id) lastFixedMarkerAnchor = null;
        selectedLocalId = id;
        setSelectedAsset(preview.asset());
        selectedPhaseFilter = preview.isPhaseLocked() ? preview.currentPhase() : null;
    }

    static boolean reloadPreview(VfxPlayback current, SkillDefinition edited) {
        return replacePreview(current, edited.withBoundParameters(previewOverrides(current.asset(), edited)));
    }

    private static Map<String, Double> previewOverrides(Identifier asset, SkillDefinition definition) {
        var overrides = new HashMap<>(workbenchParams.getOrDefault(asset, Map.of()));
        overrides.keySet().retainAll(definition.params().keySet());
        return overrides;
    }

    static double workbenchParamValue(Identifier asset, SkillDefinition definition, SkillDefinition.ParamSpec spec) {
        return spec.clamp(workbenchParams.getOrDefault(asset, Map.of()).getOrDefault(spec.name(),
                WorkbenchParamPresets.baseValue(definition, spec)));
    }

    static VfxPlayback localPreview(long id) {
        return LOCAL.get(Math.toIntExact(id));
    }

    static boolean applyWorkbenchParam(Identifier asset, SkillDefinition definition, VfxPlayback current,
                                       String name, double value) {
        var spec = definition.params().get(name);
        if (spec == null || !Double.isFinite(value) || value < spec.min() || value > spec.max()) return false;
        var overrides = previewOverrides(asset, definition);
        if (value == WorkbenchParamPresets.baseValue(definition, spec)) overrides.remove(name);
        else overrides.put(name, value);
        return applyOverrides(asset, definition, current, overrides, false);
    }

    static void saveWorkbenchPreset(Identifier asset, SkillDefinition definition, WorkbenchParamPresets.Slot slot) {
        PRESETS.save(asset, slot, definition, workbenchParams.getOrDefault(asset, Map.of()));
    }

    static boolean hasWorkbenchPreset(Identifier asset, WorkbenchParamPresets.Slot slot) {
        return PRESETS.has(asset, slot);
    }

    static boolean applyWorkbenchPreset(Identifier asset, SkillDefinition definition, VfxPlayback current,
                                        WorkbenchParamPresets.Slot slot) {
        var overrides = PRESETS.overrides(asset, slot, definition);
        return overrides != null && applyOverrides(asset, definition, current, overrides, true);
    }

    private static boolean applyOverrides(Identifier asset, SkillDefinition definition, VfxPlayback current,
                                          Map<String, Double> overrides, boolean preserveCursor) {
        if (current != null && (!asset.equals(current.asset())
                || !replacePreview(current, definition.withBoundParameters(overrides), preserveCursor))) return false;
        if (overrides.isEmpty()) workbenchParams.remove(asset);
        else workbenchParams.put(asset, overrides);
        return true;
    }

    private static boolean replacePreview(VfxPlayback current, SkillDefinition edited) {
        return replacePreview(current, edited, false);
    }

    private static boolean replacePreview(VfxPlayback current, SkillDefinition edited, boolean preserveCursor) {
        int id = Math.toIntExact(current.id());
        if (LOCAL.get(id) != current) return false;
        try {
            var updated = current.reloadedPreview(edited);
            if (updated == null) return false;
            if (preserveCursor && Math.abs(current.phaseTime() - updated.phaseTime()) > 1.0e-6) {
                updated.stop();
                return false;
            }
            LOCAL.put(id, updated);
            current.stop();
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("Could not restore preview for {}", current.asset(), failure);
            return false;
        }
    }

    static VfxPlayback spawnFromWorkbench(Identifier asset, String isolatedPhase, boolean lock, boolean loop) {
        var game = Minecraft.getInstance();
        if (game.level == null || game.player == null) return null;
        if (activeWorld != game.level) clearAll();
        float yaw = game.player.getYRot(), pitch = game.player.getXRot();
        boolean useEyeAim = attachToMe && attachFromEyes;
        Vec3 origin = playerMarkerAnchor(game.player.position(), game.player.getEyePosition(),
                yaw, useEyeAim ? pitch : 0.0f, attachToMe, attachFromEyes).origin();
        var placement = useEyeAim
                ? VfxPlayback.Placement.fromYawPitch(yaw, pitch)
                : VfxPlayback.Placement.horizontal(yaw);
        int entityId = attachToMe ? game.player.getId() : -1;

        VfxPlayback preview = spawnFromWorkbench(asset, isolatedPhase, lock, loop,
                game.getResourceManager(), origin, placement, entityId);
        if (preview != null) activeWorld = game.level;
        return preview;
    }

    static VfxPlayback spawnFromWorkbench(Identifier asset, String isolatedPhase, boolean lock, boolean loop,
                                          ResourceManager resources, Vec3 origin, VfxPlayback.Placement placement,
                                          int entityId) {
        // Prepare at t=0 while the current preview still owns its transform and local ID.
        int id = nextLocalId;
        VfxPlayback candidate;
        try {
            SkillDefinition def = VdfAssetCatalog.loadOrReload(resources, asset);
            def = def.withBoundParameters(previewOverrides(asset, def));
            boolean startAtPhase = isolatedPhase != null && !isolatedPhase.isBlank();
            if (startAtPhase && !def.phases().containsKey(isolatedPhase)) {
                throw new IllegalArgumentException("Unknown Workbench phase: " + isolatedPhase);
            }
            candidate = new VfxPlayback(
                    id, asset, def, lock ? isolatedPhase : null, loop,
                    entityId, attachFromEyes, origin, placement, Map.of());
            candidate.setTransform(wbOffX(), wbOffY(), wbOffZ(), wbYawDeg());
            if (!lock && startAtPhase) candidate.isolatePhase(isolatedPhase, false, loop);
            // Initial expression failures are captured by SkillSession, not thrown by its constructor.
            candidate.throwIfFailed();
        } catch (IOException | RuntimeException ex) {
            LOGGER.error("Workbench failed to start {}", asset, ex);
            return null;
        }

        if (!stackMode) {
            stopAllLocal();
        } else if (LOCAL.size() >= MAX_LOCAL) {
            var it = LOCAL.values().iterator();
            it.next().stop();
            it.remove();
        }
        nextLocalId++;
        LOCAL.put(id, candidate);
        selectLocal(id);
        return candidate;
    }

    static void handleSyncedStart(VfxPayloads.Start msg) {
        var game = Minecraft.getInstance();
        if (game.level == null) return;
        if (activeWorld != game.level) clearAll();
        long now = game.level.getGameTime();
        VfxPlayback existing = SYNCED.get(msg.instanceId());
        if (now >= msg.expiresAtGameTime()) {
            if (existing != null) {
                existing.stop();
                SYNCED.remove(msg.instanceId());
            }
            return;
        }
        int priorityEntity = msg.anchorMode() == VfxPayloads.ANCHOR_WORLD ? -1 : msg.anchorEntityId();
        double px = msg.x(), py = msg.y(), pz = msg.z();
        for (int i = msg.history().size() - 1; i >= 0; i--) {
            var input = msg.history().get(i);
            if (input.motion() == null) continue;
            priorityEntity = input.motion().entityId();
            px = input.targetPoint().x; py = input.targetPoint().y; pz = input.targetPoint().z;
            break;
        }
        boolean priority = game.player != null && (priorityEntity == game.player.getId()
                || game.player.distanceToSqr(px, py, pz) <= PRIORITY_DISTANCE_SQ);
        if (!SYNCED_BUDGET.tryStart(SYNCED.size(), existing != null, priority)) return;

        try {
            SkillDefinition def = VdfAssetCatalog.getOrLoad(game.getResourceManager(), msg.asset());
            Vec3 origin = new Vec3(msg.x(), msg.y(), msg.z());
            boolean eyes = msg.anchorMode() == VfxPayloads.ANCHOR_ENTITY_EYES;
            var placement = eyes || msg.anchorMode() == VfxPayloads.ANCHOR_WORLD
                    ? VfxPlayback.Placement.fromYawPitch(msg.yawDeg(), msg.pitchDeg())
                    : VfxPlayback.Placement.horizontal(msg.yawDeg());
            int entityId = msg.anchorMode() == VfxPayloads.ANCHOR_WORLD ? -1 : msg.anchorEntityId();
            String phase = msg.isolatedPhase().isBlank() ? null : msg.isolatedPhase();
            VfxPlayback pb = new VfxPlayback(
                    msg.instanceId(), msg.asset(), def, phase, msg.loopIsolated(),
                    entityId, eyes, origin, placement, msg.params());
            if (msg.anchorMode() == VfxPayloads.ANCHOR_ENTITY_FIXED_YAW) pb.useFixedEntityYaw(msg.yawDeg());
            if (msg.anchorMode() == VfxPayloads.ANCHOR_ENTITY_HAND || msg.anchorMode() == VfxPayloads.ANCHOR_ENTITY_OFFHAND) {
                pb.useHandAnchor(msg.anchorMode() == VfxPayloads.ANCHOR_ENTITY_OFFHAND);
            }
            if (msg.orbit() != null) pb.configureOrbit(msg.orbit(), origin);
            pb.syncAnchor(game.level, msg.rightOffset(), msg.upOffset(), msg.forwardOffset());
            pb.beginSynced(msg, now, existing);
            if (existing != null) existing.stop();
            SYNCED.put(msg.instanceId(), pb);
            activeWorld = game.level;
            pb.playStartCueIfDue(now, game.player == null ? null : game.player.position());
        } catch (IOException | RuntimeException ex) {
            LOGGER.error("Failed to start synced VFX #{} ({})", msg.instanceId(), msg.asset(), ex);
        }
    }

    static void handleSyncedControl(VfxPayloads.Control msg) {
        if (msg.instanceId() == 0L && msg.action() == VfxPayloads.ControlAction.STOP) {
            SYNCED.values().forEach(VfxPlayback::stop);
            SYNCED.clear();
            return;
        }
        VfxPlayback pb = SYNCED.get(msg.instanceId());
        if (pb == null) return;
        switch (msg.action()) {
            case SIGNAL, SET_PARAM, ANCHOR_POSE, WORLD_POSITION, REDIRECT, MOTION -> {
                pb.acceptSyncedInput(msg);
                if (msg.action() == VfxPayloads.ControlAction.SIGNAL
                        && "hit".equals(msg.textArg())
                        && msg.targetPoint() != null) {
                    var player = Minecraft.getInstance().player;
                    if (player != null) {
                        ClientCameraShake.onVfxImpact(
                                msg.targetPoint().x, msg.targetPoint().y, msg.targetPoint().z,
                                player.getX(), player.getY(), player.getZ());
                        ClientScreenJuice.onCloseImpact(
                                msg.targetPoint().x, msg.targetPoint().y, msg.targetPoint().z,
                                player.getX(), player.getY(), player.getZ());
                    }
                }
            }
            case EXTEND -> pb.extendServerExpiry(msg.gameTime());
            case STOP -> {
                pb.stop();
                SYNCED.remove(msg.instanceId());
            }
        }
    }

    private static int playLocal(CommandSourceStack source, Identifier asset) {
        return playLocal(source, PREVIEW_DISTANCE, List.of(new Spawn(asset, 0)), null, false);
    }

    static VfxPlayback playLocalDefinition(Identifier asset, SkillDefinition def) {
        var game = Minecraft.getInstance();
        if (game.level == null || game.player == null) return null;
        if (activeWorld != game.level) clearAll();
        while (LOCAL.size() >= MAX_LOCAL) {
            var it = LOCAL.entrySet().iterator();
            if (!it.hasNext()) break;
            var oldest = it.next();
            oldest.getValue().stop();
            it.remove();
        }
        var placement = VfxPlayback.Placement.horizontal(game.player.getYRot());
        Vec3 center = game.player.getEyePosition().add(placement.forward().scale(PREVIEW_DISTANCE));
        int id = nextLocalId++;
        VfxPlayback pb = new VfxPlayback(
                id, asset, def, null, false, -1, false, center, placement, Map.of());
        LOCAL.put(id, pb);
        rememberCommandPreview(id);
        activeWorld = game.level;
        return pb;
    }

    private static int playLocal(CommandSourceStack source, double distance, List<Spawn> spawns,
                                 String isolatedPhase, boolean loopIsolated) {
        var game = Minecraft.getInstance();
        if (game.level == null || game.player == null) return 0;
        if (activeWorld != game.level) clearAll();
        if (LOCAL.size() + spawns.size() > MAX_LOCAL) {
            source.sendFailure(Component.translatable("commands.runrender.preview.limit", MAX_LOCAL));
            return 0;
        }

        var placement = VfxPlayback.Placement.horizontal(game.player.getYRot());
        Vec3 center = game.player.getEyePosition().add(placement.forward().scale(distance));
        LinkedHashMap<Integer, VfxPlayback> started;
        try {
            started = startCommandPreviews(game.getResourceManager(), center, placement, spawns, isolatedPhase, loopIsolated);
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("Could not load a RunRender preview", failure);
            source.sendFailure(Component.translatable("commands.runrender.demo.failed"));
            return 0;
        }

        activeWorld = game.level;
        String ids = started.keySet().stream().map(String::valueOf).collect(Collectors.joining(", "));
        source.sendSuccess(() -> Component.translatable("commands.runrender.preview.started", ids), false);
        return started.firstEntry().getKey();
    }

    static LinkedHashMap<Integer, VfxPlayback> startCommandPreviews(
            ResourceManager resources, Vec3 center, VfxPlayback.Placement placement, List<Spawn> spawns,
            String isolatedPhase, boolean loopIsolated
    ) throws IOException {
        Vec3 screenRight = new Vec3(-placement.forward().z, 0.0, placement.forward().x);
        var pending = new LinkedHashMap<Integer, VfxPlayback>();
        try {
            for (Spawn spawn : spawns) {
                int id = nextLocalId + pending.size();
                Vec3 origin = center.add(screenRight.scale(spawn.sideways()));
                SkillDefinition def = VdfAssetCatalog.loadOrReload(resources, spawn.asset());
                var candidate = new VfxPlayback(
                        id, spawn.asset(), def, isolatedPhase, loopIsolated,
                        -1, false, origin, placement, Map.of());
                // START can record a failure without throwing. Include the candidate in rollback first.
                pending.put(id, candidate);
                candidate.throwIfFailed();
            }
        } catch (IOException | RuntimeException failure) {
            pending.values().forEach(VfxPlayback::stop);
            throw failure;
        }

        nextLocalId += pending.size();
        LOCAL.putAll(pending);
        rememberCommandPreview(nextLocalId - 1);
        return pending;
    }

    private static int signalLocal(String signalName) {
        int triggered = 0;
        for (VfxPlayback pb : LOCAL.values()) {
            if (pb.signal(signalName)) triggered++;
        }
        return triggered;
    }

    static int stopLocal(int id) {
        VfxPlayback pb = LOCAL.remove(id);
        if (pb == null) return 0;
        pb.stop();
        if (LOCAL.isEmpty() && SYNCED.isEmpty()) activeWorld = null;
        return 1;
    }

    private static int stopLocal(CommandSourceStack source, int id) {
        if (stopLocal(id) == 0) {
            source.sendFailure(Component.translatable("commands.runrender.preview.missing", id));
            return 0;
        }
        return 1;
    }

    static int stopAllLocal() {
        int count = LOCAL.size();
        LOCAL.values().forEach(VfxPlayback::stop);
        LOCAL.clear();
        selectedLocalId = -1;
        if (SYNCED.isEmpty()) activeWorld = null;
        return count;
    }

    private static void clearAll() {
        stopAllLocal();
        SYNCED.values().forEach(VfxPlayback::stop);
        SYNCED.clear();
        SYNCED_BUDGET.nextTick();
        activeWorld = null;
        ClientCameraShake.reset();
    }

    @SubscribeEvent
    public static void computeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        var game = Minecraft.getInstance();
        boolean active = game.level != null && game.player != null && !game.isPaused();
        ClientCameraShake.stepFrame(System.nanoTime(), active);
        if (!active || ClientCameraShake.trauma() <= 1e-4F) return;
        event.setYaw(event.getYaw() + ClientCameraShake.yawOffset());
        event.setPitch(event.getPitch() + ClientCameraShake.pitchOffset());
        event.setRoll(event.getRoll() + ClientCameraShake.rollOffset());
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof ClientLevel level)) return;
        // Either pool can own a level without any playback, and extraction can precede its next tick.
        ClientTerrainEffects.clearForLevel(level);
        ClientEntityAttachedVfx.clearForLevel(level);
        // STOP/leave can empty both maps. Keep the owner for same-tick admission, not past unload.
        if (activeWorld == level) clearAll();
        // A hidden Workbench marker can outlive its preview and own a different level.
        if (markerWorld == level) {
            markerWorld = null;
            lastFixedMarkerAnchor = null;
        }
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (activeWorld == null || event.getLevel() != activeWorld || SYNCED.isEmpty()) return;
        // Former trackers can miss STOP. A later StartTracking sends a new authoritative Start.
        int entityId = event.getEntity().getId();
        var it = SYNCED.values().iterator();
        while (it.hasNext()) {
            VfxPlayback pb = it.next();
            if (!pb.stopsWithTrackedEntity(entityId)) continue;
            pb.stop();
            it.remove();
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        SYNCED_BUDGET.nextTick();
        var game = Minecraft.getInstance();
        RibbonTextures.releaseOutside(game.level);
        while (WORKBENCH_KEY.consumeClick()) {
            openWorkbench();
        }
        EngineTelegraphRenderer.tick(game);
        if (!game.isPaused()) {
            ClientTerrainEffects.tick(game.level);
            ClientEntityAttachedVfx.tick(game.level);
        }
        if (!game.isPaused() && EngineClientState.current().charging() && EngineClientState.current().maxChargeTicks() > 0) {
            float frac = Math.clamp(
                    (float) EngineClientState.current().chargeHeldTicks() / EngineClientState.current().maxChargeTicks(),
                    0.0F, 1.0F);
            ClientCameraShake.rumble(0.05F + 0.14F * frac, 0.05F);
        } else if (!game.isPaused() && EngineClientState.current().channeling()) {
            ClientCameraShake.rumble(0.06F, 0.04F);
        }
        if (LOCAL.isEmpty() && SYNCED.isEmpty()) return;
        if (game.level != activeWorld || game.player == null) {
            clearAll();
            return;
        }
        if (game.isPaused()) return;
        long perfStart = VfxPerfMonitor.beginSample();
        long heapStart = VfxPerfMonitor.beginHeapSample();
        VfxPlayback timelinePreview = game.screen instanceof VdfWorkbenchScreen
                ? selectedPlayback() : null;
        tickMap(LOCAL, game.level, true, null, timelinePreview);
        tickMap(SYNCED, game.level, false, game.player.position(), null);
        VfxPerfMonitor.HeapStage.TICK.finish(heapStart);
        VfxPerfMonitor.endTick(perfStart);
        if (LOCAL.isEmpty() && SYNCED.isEmpty()) activeWorld = null;
    }

    private static int copyActive(Map<?, VfxPlayback> map) {
        int size = map.size();
        if (size > activeScratch.length) activeScratch = new VfxPlayback[Math.max(size, activeScratch.length * 2)];
        map.values().toArray(activeScratch);
        return size;
    }

    private static void tickMap(Map<?, VfxPlayback> map, ClientLevel level, boolean local, Vec3 listener,
                                VfxPlayback timelinePreview) {
        int count = copyActive(map);
        long now = level.getGameTime();
        for (int i = 0; i < count; i++) {
            VfxPlayback pb = activeScratch[i];
            activeScratch[i] = null;
            try {
                // A completed selected preview remains seekable while its editor is open.
                if (pb == timelinePreview && pb.state() == SkillSession.State.COMPLETED) continue;
                if (pb.tick(level)) {
                    if (!local) pb.playStartCueIfDue(now, listener);
                    continue;
                }
                if (pb == timelinePreview && pb.state() == SkillSession.State.COMPLETED) continue;
                pb.stop();
            } catch (RuntimeException failure) {
                LOGGER.error("Removing {} RunRender effect {} ({}) after tick failure",
                        local ? "local" : "synced", pb.id(), pb.asset(), failure);
            }
            if (local) LOCAL.remove(Math.toIntExact(pb.id()), pb);
            else SYNCED.remove(pb.id(), pb);
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        clearAll();
        SYNCED_BUDGET.nextTick();
        workbenchParams.clear();
        PRESETS.clear();
        VdfAssetCatalog.releaseRenderResources();
        ClientTerrainEffects.clearStateOnly();
        ClientEntityAttachedVfx.clear();
        EngineTelegraphRenderer.clear();
        for (List<VfxGeometry> slot : FRAME_GEOMETRIES_RING) slot.clear();
        slotsToRetire = 0;
        VfxPerfMonitor.releaseGpuResources();
        markerWorld = null;
        lastFixedMarkerAnchor = null;
    }

    static WorkbenchAnchor playerMarkerAnchor(Vec3 feet, Vec3 eyes, float yawDeg, float pitchDeg,
                                               boolean followsPlayer, boolean fromEyes) {
        double yaw = Math.toRadians(yawDeg);
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        if (followsPlayer) return new WorkbenchAnchor(fromEyes ? eyes : feet, fx, fz);
        double pitch = Math.toRadians(pitchDeg);
        double horizontal = Math.cos(pitch) * PREVIEW_DISTANCE;
        return new WorkbenchAnchor(eyes.add(fx * horizontal, -Math.sin(pitch) * PREVIEW_DISTANCE, fz * horizontal), fx, fz);
    }

    static WorkbenchAnchor fixedMarkerAnchor(VfxPlayback selected) {
        if (selected != null) lastFixedMarkerAnchor = selected.editingAnchor();
        return lastFixedMarkerAnchor;
    }

    @SubscribeEvent
    public static void extract(ExtractLevelRenderStateEvent event) {
        FRAME_BUDGET.reset();
        var state = event.getRenderState();
        var game = Minecraft.getInstance();
        float fraction = Math.clamp(event.getDeltaTracker().getGameTimeDeltaPartialTick(false), 0, 1);
        long telegraphStart = VfxPerfMonitor.beginSample();
        VfxGeometry telegraph = event.getLevel() == game.level
                ? EngineTelegraphRenderer.extract(game, state.cameraRenderState, fraction, FRAME_BUDGET) : null;
        state.setRenderData(TELEGRAPH, telegraph);
        VfxPerfMonitor.endTelegraphExtract(telegraphStart, telegraph);
        long attachedStart = VfxPerfMonitor.beginSample();
        long attachedHeapStart = VfxPerfMonitor.beginHeapSample();
        VfxGeometry attachedFx = event.getLevel() == game.level
                ? ClientEntityAttachedVfx.extract(game.level, state.cameraRenderState, fraction, FRAME_BUDGET) : null;
        state.setRenderData(ATTACHED_FX, attachedFx);
        VfxPerfMonitor.HeapStage.EXTRACT.finish(attachedHeapStart);
        VfxPerfMonitor.endAuxiliaryExtract(attachedStart, attachedFx, false);
        boolean showMarker = markerEnabled && game.screen instanceof VdfWorkbenchScreen
                && game.player != null && event.getLevel() == game.level;
        if (showMarker) {
            if (markerWorld != event.getLevel()) {
                markerWorld = event.getLevel();
                lastFixedMarkerAnchor = null;
            }
            VfxPlayback sel = selectedPlayback();
            boolean followsPlayer = sel == null ? attachToMe : sel.isEntityAnchored();
            WorkbenchAnchor anchor = followsPlayer ? null : fixedMarkerAnchor(sel);
            if (anchor == null) {
                var player = game.player;
                float frame = Math.clamp(event.getDeltaTracker().getGameTimeDeltaPartialTick(true), 0, 1);
                Vec3 feet = player.getPosition(frame);
                Vec3 eyes = game.getCameraEntity() == player && game.options.getCameraType().isFirstPerson()
                        ? state.cameraRenderState.pos : player.getEyePosition(frame);
                boolean fromEyes = sel == null ? attachFromEyes : sel.isFromEyes();
                anchor = playerMarkerAnchor(feet, eyes, player.getViewYRot(frame),
                        (followsPlayer && fromEyes) ? player.getViewXRot(frame) : 0.0f,
                        followsPlayer, fromEyes);
            }
            WORKBENCH_MARKER.begin(state.cameraRenderState, FRAME_BUDGET);
            anchor.appendMarker(WORKBENCH_MARKER, sel == null ? wbOffX : sel.offsetX(), sel == null ? wbOffY : sel.offsetY(),
                    sel == null ? wbOffZ : sel.offsetZ(), sel == null ? wbYawDeg : sel.yawOffsetDeg());
            state.setRenderData(MARKER, WORKBENCH_MARKER.hasGeometry() ? WORKBENCH_MARKER : null);
        } else {
            state.setRenderData(MARKER, null);
        }

        List<VfxGeometry> frameGeometries = null;
        if (activeWorld == event.getLevel() && (!LOCAL.isEmpty() || !SYNCED.isEmpty())) {
            long perfStart = VfxPerfMonitor.beginSample();
            long heapStart = VfxPerfMonitor.beginHeapSample();
            frameGeometries = acquireFrameGeometryList();
            slotsToRetire = FRAME_GEOMETRY_RING_SIZE;
            int activeCount = extractPlaybacks(SYNCED, LOCAL, state.cameraRenderState, fraction, frameGeometries, FRAME_BUDGET);
            state.setRenderData(GEOMETRY, frameGeometries);
            VfxPerfMonitor.HeapStage.EXTRACT.finish(heapStart);
            VfxPerfMonitor.endExtract(perfStart, activeCount, frameGeometries);
        } else {
            // Retire the old buffers at the usual pace even after the last effect expires.
            if (slotsToRetire > 0) {
                acquireFrameGeometryList();
                slotsToRetire--;
            }
            state.setRenderData(GEOMETRY, null);
        }
        long terrainStart = VfxPerfMonitor.beginSample();
        long terrainHeapStart = VfxPerfMonitor.beginHeapSample();
        VfxGeometry terrainFx = event.getLevel() == game.level
                ? ClientTerrainEffects.extract(game.level, state.cameraRenderState, fraction, frameGeometries, FRAME_BUDGET) : null;
        state.setRenderData(TERRAIN_FX, terrainFx);
        VfxPerfMonitor.HeapStage.EXTRACT.finish(terrainHeapStart);
        VfxPerfMonitor.endAuxiliaryExtract(terrainStart, terrainFx, true);
        VfxPerfMonitor.endBudget(FRAME_BUDGET);
    }

    /** Zero-allocation insertion sort ordering VFX geometries far-to-near for proper vanilla translucent layering. */
    static void sortBackToFront(List<VfxGeometry> list) {
        int n = list.size();
        for (int i = 1; i < n; i++) {
            VfxGeometry cur = list.get(i);
            double curDist = cur.cameraSortDistanceSq();
            int j = i - 1;
            while (j >= 0 && list.get(j).cameraSortDistanceSq() < curDist) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, cur);
        }
    }

    /** Spend the budget near-to-far, then draw far-to-near. Both sorts preserve equal-distance ties. */
    static int extractPlaybacks(Map<?, VfxPlayback> synced, Map<?, VfxPlayback> local,
                                CameraRenderState camera, float fraction, List<VfxGeometry> out, VfxFrameBudget frame) {
        return extractPlaybacks(synced, local, camera, fraction, out, frame,
                GpuMeshCache.isGpuAvailable(), FAIR_PARTICLE_MESH);
    }

    // Exercise real extraction and budget accounting in headless tests without submitting GPU work.
    static int extractPlaybacks(Map<?, VfxPlayback> synced, Map<?, VfxPlayback> local,
                                CameraRenderState camera, float fraction, List<VfxGeometry> out, VfxFrameBudget frame,
                                boolean gpu, boolean fairMeshes) {
        FRUSTUM.prepare(camera);
        int visible = collectVisible(synced, camera, 0);
        visible = collectVisible(local, camera, visible);
        try {
            int radialEstimate = 0;
            int threshold = VfxFrameBudget.FULL_DETAIL_RADIALS * 2 + 1;
            for (int i = 0; i < visible && radialEstimate < threshold; i++) {
                radialEstimate += NEAREST_FIRST[i].estimateRadials();
            }
            frame.planRadials(radialEstimate);
            // Resolve ordinary GPU mesh and other shared-vertex costs before allocating
            // to particle meshes. Counting particle candidates before extraction misses
            // pressure introduced by ordinary meshes from later playbacks.
            // Keep the same lifetime ranking even with a single playback. An unrelated
            // plane entering the frustum must not switch a saturated group from FIFO to ranked.
            if (gpu && fairMeshes && visible > 0) {
                frame.particleMeshes = PARTICLE_MESHES;
                PARTICLE_MESHES.beginFrame(NEAREST_FIRST, visible, frame);
            }
            int processed = 0;
            while (processed < visible && frame.fits(4)) {
                if (frame.particleMeshes != null) PARTICLE_MESHES.beginGroup(processed);
                NEAREST_FIRST[processed++].extract(camera, fraction, gpu, frame);
            }
            if (frame.particleMeshes != null) {
                PARTICLE_MESHES.finish(NEAREST_FIRST, processed, frame);
            }
            for (int i = 0; i < processed; i++) {
                VfxGeometry g = NEAREST_FIRST[i].geometry();
                if (g.hasGeometry() || g.hasDynamicLight() || g.droppedQuads() != 0) out.add(g);
            }
            sortBackToFront(out);
            return visible;
        } finally {
            frame.particleMeshes = null;
            PARTICLE_MESHES.clear();
            Arrays.fill(NEAREST_FIRST, 0, visible, null);
        }
    }

    private static int collectVisible(Map<?, VfxPlayback> map, CameraRenderState camera, int visible) {
        int count = copyActive(map);
        for (int i = 0; i < count; i++) {
            VfxPlayback pb = activeScratch[i];
            activeScratch[i] = null;
            if (!pb.isRenderable() || !pb.inView(FRUSTUM)) continue;
            double distance = pb.cameraDistanceSq(camera);
            pb.geometry().setCameraSortDistanceSq(distance);
            int j = visible;
            while (j > 0 && NEAREST_FIRST[j - 1].geometry().cameraSortDistanceSq() > distance) {
                NEAREST_FIRST[j] = NEAREST_FIRST[j - 1];
                j--;
            }
            NEAREST_FIRST[j] = pb;
            visible++;
        }
        return visible;
    }

    @SubscribeEvent
    public static void submit(SubmitCustomGeometryEvent event) {
        long perfStart = VfxPerfMonitor.beginSample();
        long heapStart = VfxPerfMonitor.beginHeapSample();
        var batches = event.getLevelRenderState().getRenderData(GEOMETRY);
        if (batches instanceof VfxGeometry.FrameList frame) {
            frame.submit(event);
        } else if (batches != null) {
            for (int i = 0; i < batches.size(); i++) batches.get(i).submit(event);
        }
        var marker = event.getLevelRenderState().getRenderData(MARKER);
        if (marker != null) marker.submit(event);
        var telegraph = event.getLevelRenderState().getRenderData(TELEGRAPH);
        if (telegraph != null) telegraph.submit(event);
        var terrainFx = event.getLevelRenderState().getRenderData(TERRAIN_FX);
        if (terrainFx != null) terrainFx.submit(event);
        var attachedFx = event.getLevelRenderState().getRenderData(ATTACHED_FX);
        if (attachedFx != null) attachedFx.submit(event);
        VfxPerfMonitor.HeapStage.SUBMIT.finish(heapStart);
        VfxPerfMonitor.endSubmit(perfStart);
    }

    @SubscribeEvent
    public static void renderGpuMeshes(RenderLevelStageEvent.AfterTranslucentFeatures event) {
        var batches = event.getLevelRenderState().getRenderData(GEOMETRY);
        if (batches != null) {
            long perfStart = VfxPerfMonitor.beginSample();
            long heapStart = VfxPerfMonitor.beginHeapSample();
            GpuMeshCache.renderAll(batches, event.getModelViewMatrix());
            VolumeRaymarchPipeline.renderAll(batches, event.getModelViewMatrix());
            SoftVolumePipeline.renderAll(batches, event.getModelViewMatrix());
            VfxPerfMonitor.HeapStage.DRAW.finish(heapStart);
            VfxPerfMonitor.endGpuMeshPassCpu(perfStart);
        }
    }

    @SubscribeEvent
    public static void renderDistortionWaves(RenderLevelStageEvent.AfterTranslucentParticles event) {
        var batches = event.getLevelRenderState().getRenderData(GEOMETRY);
        if (batches != null) {
            long perfStart = VfxPerfMonitor.beginSample();
            long heapStart = VfxPerfMonitor.beginHeapSample();
            DistortionPipeline.renderAll(batches, event.getModelViewMatrix());
            VfxPerfMonitor.HeapStage.DRAW.finish(heapStart);
            VfxPerfMonitor.endDistortionPassCpu(perfStart);
        }
    }

    record Spawn(Identifier asset, double sideways) {}
}
