package dev.runrender.runtime.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.sun.management.ThreadMXBean;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Opt-in runtime profiler for VFX simulation, per-stage CPU times,
 * and per-frame timestamps for the instrumented custom GPU passes, toggled via {@code /vdf perf}.
 */
@EventBusSubscriber(modid = RunRenderMod.ID, value = Dist.CLIENT)
public final class VfxPerfMonitor {
    static final int GPU_PASS_MESH = 0;
    static final int GPU_PASS_DISTORTION = 1;
    static final int GPU_PASS_RAYMARCH = 2;
    static final int GPU_PASS_SOFT_VOLUME = 3;
    private static final int GPU_PASS_COUNT = 4;

    private static final Identifier HUD_LAYER_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx_perf_hud");
    private static final int WINDOW_SAMPLES = 120;
    private static final int QUERY_RING_SIZE = 128; // Preserve the same slack for four passes.
    private static final int FRAME_SLOT_COUNT = 64; // power of 2
    private static final int FRAME_SLOT_MASK = FRAME_SLOT_COUNT - 1;
    private static final long HUD_REFRESH_NS = 200_000_000L;
    private static final long MAX_FRAME_DELTA_NS = 500_000_000L;

    private static volatile boolean enabled;
    private static boolean vertexTiming;
    private static boolean trailLodEnabled; // Experimental quality mode; full detail at startup.
    private static final VfxVolumeFrameSample VOLUME_SAMPLE = new VfxVolumeFrameSample();
    private static final VfxGeometryFrameSample GEOMETRY_SAMPLE = new VfxGeometryFrameSample();
    private static final VfxFrameCapture CAPTURE = new VfxFrameCapture(VfxFrameCapture.CAPACITY);
    private static final VfxTickFrameSample TICK_SAMPLE = new VfxTickFrameSample();
    private static ThreadMXBean heapMeter;

    enum HeapStage {
        TICK, EXTRACT, SUBMIT, DRAW;

        private long bytes, calls;

        void finish(long before) {
            if (before < 0) return;
            long after = heapMeter.getCurrentThreadAllocatedBytes();
            if (after >= before) {
                bytes += after - before;
                calls++;
            }
        }

        String meanBytes() {
            if (calls == 0) return "n/a";
            return bytes > 0 && bytes < calls ? "<1" : Long.toString(bytes / calls);
        }
    }

    static long beginHeapSample() {
        return enabled && heapMeter != null ? heapMeter.getCurrentThreadAllocatedBytes() : -1;
    }
    private static volatile long resetEpoch = 1L;

    // Frame rate tracking from RenderFrameEvent.Pre
    private static long lastFrameNs;
    private static double renderFpsEma;
    private static double frameDeltaEmaMs;

    // Active frame CPU accumulators
    private static long frameExtractSubmitCpuNs;
    private static long framePassCpuNs;
    private static long frameSubmitCpuNs;
    private static long frameVertexCpuNs, framePlainVertices, frameTexturedVertices;
    private static int frameVertexCalls;
    private static long frameTrailLodPoints, frameRibbonLodSegments;
    private static long frameTerrainExtractNs, frameAttachedExtractNs;
    private static boolean frameHadVfx;
    private static int frameActiveEffects;
    private static int frameParticles;
    private static int frameGpuDraws;
    private static int frameQuads;
    private static int frameTelegraphQuads;
    private static int frameDistortions;
    private static int frameDroppedQuads;
    private static int frameBudgetVertices, lastBudgetVertices;
    private static int frameSimplified, lastSimplified;
    private static boolean frameLimited, lastLimited;

    // Rolling histories (fixed arrays -> 0 steady-state allocation)
    private static final PlaybackCpuTiming PLAYBACK_CPU = new PlaybackCpuTiming(WINDOW_SAMPLES);
    private static final long[] CPU_HISTORY = new long[WINDOW_SAMPLES];
    private static final long[] GPU_HISTORY = new long[WINDOW_SAMPLES];
    private static final long[] TICK_HISTORY = new long[WINDOW_SAMPLES];
    private static final long[] SORT_SCRATCH = new long[WINDOW_SAMPLES];
    private static int cpuCursor, cpuCount;
    private static int gpuCursor, gpuCount;
    private static int tickCursor, tickCount;

    private static double cpuEmaMs, cpuP95Ms;
    private static double extractSubmitCpuEmaMs, passCpuEmaMs;
    private static double terrainExtractEmaMs, attachedExtractEmaMs;
    private static final double[] GPU_PASS_EMA_MS = new double[GPU_PASS_COUNT];
    private static double gpuP95Ms;
    private static double tickEmaMs, tickP95Ms;
    private static double targetQueryEmaMs;
    private static int lastTelegraphQuads;
    private static int lastEffects, lastParticles, lastGpuDraws, lastQuads, lastDistortions, lastDroppedQuads;

    // OpenGL timestamp query ring (lazily allocated on render thread when enabled)
    private static final int[] QUERY_FROM = new int[QUERY_RING_SIZE];
    private static final int[] QUERY_TO = new int[QUERY_RING_SIZE];
    private static final long[] QUERY_SEQ = new long[QUERY_RING_SIZE];
    private static final long[] QUERY_EPOCH = new long[QUERY_RING_SIZE];
    private static final int[] QUERY_KIND = new int[QUERY_RING_SIZE];
    private static boolean queriesAllocated;
    private static int queryHead, queryTail;

    // Per-frame GPU query aggregation table (indexed by seq & FRAME_SLOT_MASK)
    private static final long[] FRAME_SEQ = new long[FRAME_SLOT_COUNT];
    private static final long[] FRAME_EPOCH = new long[FRAME_SLOT_COUNT];
    private static final int[] FRAME_SUBMITTED = new int[FRAME_SLOT_COUNT];
    private static final int[] FRAME_COMPLETED = new int[FRAME_SLOT_COUNT];
    private static final int[] FRAME_PASS_MASK = new int[FRAME_SLOT_COUNT];
    private static final boolean[] FRAME_CLOSED = new boolean[FRAME_SLOT_COUNT];
    private static final boolean[] FRAME_DROPPED = new boolean[FRAME_SLOT_COUNT];
    private static final long[][] FRAME_PASS_NS = new long[FRAME_SLOT_COUNT][GPU_PASS_COUNT];
    private static long currentGpuFrameSeq = 1L;
    private static long droppedGpuFrames;

    // Cached formatted lines refreshed at 5 Hz to avoid String churn at high FPS
    private static long lastHudFormatNs;
    private static String line1 = "VFX Perf: chờ khung hình...";
    private static String line2 = "";
    private static String line3 = "";
    private static String line4 = "";

    private VfxPerfMonitor() {}

    public static boolean isEnabled() {
        return enabled;
    }

    public static boolean toggle() {
        setEnabled(!enabled);
        return enabled;
    }

    public static void setEnabled(boolean value) {
        if (enabled == value) return;
        if (value) {
            var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
            heapMeter = meter != null && meter.isThreadAllocatedMemorySupported() && meter.isThreadAllocatedMemoryEnabled()
                    ? meter : null;
        }
        enabled = value;
        resetStats();
        if (!value) {
            CAPTURE.stop();
            releaseGpuResources();
        }
    }

    public static void resetStats() {
        for (var stage : HeapStage.values()) {
            stage.bytes = 0;
            stage.calls = 0;
        }
        resetEpoch++;
        lastFrameNs = 0L;
        renderFpsEma = 0.0;
        frameDeltaEmaMs = 0.0;

        clearCpuFrame();
        TICK_SAMPLE.reset();
        PLAYBACK_CPU.reset();
        line4 = "";
        cpuCursor = 0;
        cpuCount = 0;
        gpuCursor = 0;
        gpuCount = 0;
        tickCursor = 0;
        tickCount = 0;

        cpuEmaMs = 0.0;
        cpuP95Ms = 0.0;
        extractSubmitCpuEmaMs = 0.0;
        passCpuEmaMs = 0.0;
        terrainExtractEmaMs = 0.0;
        attachedExtractEmaMs = 0.0;
        Arrays.fill(GPU_PASS_EMA_MS, 0.0);
        gpuP95Ms = 0.0;
        tickEmaMs = 0.0;
        tickP95Ms = 0.0;
        targetQueryEmaMs = 0.0;
        lastTelegraphQuads = 0;

        lastEffects = 0;
        lastParticles = 0;
        lastGpuDraws = 0;
        lastQuads = 0;
        lastDistortions = 0;
        lastDroppedQuads = 0;
        lastBudgetVertices = 0;
        lastSimplified = 0;
        lastLimited = false;

        invalidateGpuFrameBuckets();
        Arrays.fill(FRAME_EPOCH, 0L);
        Arrays.fill(FRAME_SUBMITTED, 0);
        Arrays.fill(FRAME_COMPLETED, 0);
        Arrays.fill(FRAME_PASS_MASK, 0);
        Arrays.fill(FRAME_CLOSED, false);
        Arrays.fill(FRAME_DROPPED, false);
        for (long[] passes : FRAME_PASS_NS) Arrays.fill(passes, 0L);
        droppedGpuFrames = 0L;

        lastHudFormatNs = 0L;
        line1 = "VFX Perf: đang đo...";
        line2 = "";
        line3 = "";
    }

    @SubscribeEvent
    public static void registerGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.HOTBAR, HUD_LAYER_ID, (g, delta) -> {
            if (!enabled) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
                return;
            }
            drawHudCentered(g, mc.font, g.guiWidth(), 8, Integer.MAX_VALUE, 32);
        });
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        if (CAPTURE.isRecordingTicks()) TICK_SAMPLE.beginTick(System.nanoTime());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onClientTickPost(ClientTickEvent.Post event) {
        if (CAPTURE.isRecordingTicks()) TICK_SAMPLE.endTick(System.nanoTime());
    }

    @SubscribeEvent
    public static void onFramePre(RenderFrameEvent.Pre event) {
        if (!enabled) return;
        long now = System.nanoTime();
        recordFrameTimestamp(now);
        drainGpuQueries();
        beginFrameBucket();
    }

    @SubscribeEvent
    public static void onFramePost(RenderFrameEvent.Post event) {
        if (!enabled) return;
        if (CAPTURE.isRecording()) captureCpuFrame(System.nanoTime());
        closeFrameBucket(currentGpuFrameSeq, resetEpoch);
        lastTelegraphQuads = frameTelegraphQuads;
        lastDroppedQuads = frameDroppedQuads;
        lastBudgetVertices = frameBudgetVertices;
        lastSimplified = frameSimplified;
        lastLimited = frameLimited;
        terrainExtractEmaMs = updateAuxExtractAverage(terrainExtractEmaMs, frameTerrainExtractNs);
        attachedExtractEmaMs = updateAuxExtractAverage(attachedExtractEmaMs, frameAttachedExtractNs);
        recordCpuFrameSample(
                frameHadVfx, frameExtractSubmitCpuNs, framePassCpuNs,
                frameActiveEffects, frameParticles, frameGpuDraws, frameQuads, frameDistortions);
        PLAYBACK_CPU.finishFrame();
        // Level state is extracted before RenderFrameEvent.Pre in 26.1.2.
        clearCpuFrame();
        maybeRefreshFormattedLines(System.nanoTime());
    }

    static void beginFrameBucket() {
        currentGpuFrameSeq++;
        long seq = currentGpuFrameSeq;
        long epoch = resetEpoch;
        int fSlot = (int) (seq & FRAME_SLOT_MASK);
        if (FRAME_SEQ[fSlot] != 0L && FRAME_SUBMITTED[fSlot] > 0 && !FRAME_DROPPED[fSlot]) {
            droppedGpuFrames++;
            CAPTURE.dropGpu(FRAME_SEQ[fSlot], FRAME_EPOCH[fSlot]);
        }
        FRAME_SEQ[fSlot] = seq;
        FRAME_EPOCH[fSlot] = epoch;
        FRAME_SUBMITTED[fSlot] = 0;
        FRAME_COMPLETED[fSlot] = 0;
        FRAME_PASS_MASK[fSlot] = 0;
        FRAME_CLOSED[fSlot] = false;
        FRAME_DROPPED[fSlot] = false;
        Arrays.fill(FRAME_PASS_NS[fSlot], 0L);
    }

    private static void clearCpuFrame() {
        if (CAPTURE.isRecordingVolume()) VOLUME_SAMPLE.clear();
        if (CAPTURE.isRecordingGeometry()) GEOMETRY_SAMPLE.clear();
        frameExtractSubmitCpuNs = 0L;
        framePassCpuNs = 0L;
        frameSubmitCpuNs = frameVertexCpuNs = framePlainVertices = frameTexturedVertices = 0L;
        frameVertexCalls = 0;
        frameTrailLodPoints = frameRibbonLodSegments = 0L;
        frameTerrainExtractNs = frameAttachedExtractNs = 0L;
        frameHadVfx = false;
        frameActiveEffects = 0;
        frameParticles = 0;
        frameGpuDraws = 0;
        frameQuads = 0;
        frameTelegraphQuads = 0;
        frameDistortions = 0;
        frameDroppedQuads = 0;
        frameBudgetVertices = 0;
        frameSimplified = 0;
        frameLimited = false;
    }

    static void closeFrameBucket(long seq, long epoch) {
        int fSlot = (int) (seq & FRAME_SLOT_MASK);
        if (FRAME_SEQ[fSlot] != seq || FRAME_EPOCH[fSlot] != epoch) return;
        FRAME_CLOSED[fSlot] = true;
        tryFlushCompletedFrame(fSlot, epoch);
    }

    static long beginSample() {
        return enabled ? System.nanoTime() : 0L;
    }

    static long beginVertexWrite() {
        return enabled && vertexTiming ? System.nanoTime() : 0L;
    }

    static void endVertexWrite(long startNs, int vertices, boolean textured) {
        frameVertexCpuNs += System.nanoTime() - startNs;
        frameVertexCalls++;
        if (textured) frameTexturedVertices += vertices;
        else framePlainVertices += vertices;
    }

    static boolean isCaptureRecording() { return CAPTURE.isRecording(); }
    static int captureSize() { return CAPTURE.size(); }
    static boolean isCaptureFull() { return CAPTURE.isFull(); }

    static boolean setVertexTiming(boolean value) {
        if (CAPTURE.isRecording()) return false;
        vertexTiming = value;
        return true;
    }

    static boolean isVertexTiming() { return vertexTiming; }

    static boolean setTrailLodEnabled(boolean value) {
        if (CAPTURE.isRecording()) return false;
        trailLodEnabled = value;
        return true;
    }

    static boolean isTrailLodEnabled() { return trailLodEnabled; }

    static void noteTrailLodReduction(int points) {
        if (enabled) frameTrailLodPoints += points;
    }

    static void noteRibbonLodReduction(int segments) {
        if (enabled) frameRibbonLodSegments += segments;
    }

    static boolean startCapture(boolean volume) { return startCapture(volume, false); }

    static boolean startCapture(boolean volume, boolean geometry) {
        return startCapture(volume, geometry, false);
    }

    static boolean startCapture(boolean volume, boolean geometry, boolean ticks) {
        if (!enabled || CAPTURE.isRecording() || CAPTURE.size() != 0) return false;
        VOLUME_SAMPLE.clear();
        GEOMETRY_SAMPLE.clear();
        TICK_SAMPLE.reset();
        CAPTURE.start(volume || geometry, geometry, ticks);
        return true;
    }

    static void discardCapture() { CAPTURE.discard(); }

    static Path saveCapture(Path directory) throws IOException {
        CAPTURE.stop();
        Files.createDirectories(directory);
        Path file = Files.createTempFile(directory, "runrender-vfx-", ".csv");
        try (var out = Files.newBufferedWriter(file)) {
            CAPTURE.writeCsv(out);
        } catch (IOException e) {
            try { Files.deleteIfExists(file); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e; // Keep the in-memory data so the user can retry.
        }
        CAPTURE.discard();
        return file;
    }

    private static void captureCpuFrame(long postNs) {
        int slot = (int) (currentGpuFrameSeq & FRAME_SLOT_MASK);
        boolean validGpuBucket = FRAME_SEQ[slot] == currentGpuFrameSeq && FRAME_EPOCH[slot] == resetEpoch;
        int gpuState = !validGpuBucket ? VfxFrameCapture.GPU_NONE
                : FRAME_DROPPED[slot] ? VfxFrameCapture.GPU_DROPPED
                : FRAME_SUBMITTED[slot] > 0 ? VfxFrameCapture.GPU_PENDING : VfxFrameCapture.GPU_NONE;
        // recordCpu can stop recording when it writes the last slot.
        boolean ticks = CAPTURE.isRecordingTicks();
        CAPTURE.recordCpu(currentGpuFrameSeq, resetEpoch, postNs, vertexTiming, frameVertexCpuNs,
                frameVertexCalls, framePlainVertices, frameTexturedVertices, PLAYBACK_CPU.currentInterpolation(),
                PLAYBACK_CPU.currentGeometry(), frameSubmitCpuNs, frameExtractSubmitCpuNs,
                frameTerrainExtractNs, framePassCpuNs, frameActiveEffects, PLAYBACK_CPU.currentCalls(),
                frameBudgetVertices, frameDroppedQuads, frameLimited, gpuState, validGpuBucket ? FRAME_PASS_MASK[slot] : 0);
        CAPTURE.recordTrailLod(currentGpuFrameSeq, resetEpoch, trailLodEnabled, frameTrailLodPoints, frameRibbonLodSegments);
        CAPTURE.recordVolume(currentGpuFrameSeq, resetEpoch, VOLUME_SAMPLE);
        CAPTURE.recordGeometry(currentGpuFrameSeq, resetEpoch, GEOMETRY_SAMPLE);
        if (ticks) TICK_SAMPLE.finishInterval(CAPTURE, currentGpuFrameSeq, resetEpoch);
    }

    static long beginGeometrySample(long afterInterpolation) {
        return CAPTURE.isRecordingGeometry() ? afterInterpolation : 0L;
    }

    static long markGeometryStage(long previous, int stage) {
        if (previous == 0L) return 0L;
        long now = System.nanoTime();
        GEOMETRY_SAMPLE.recordTime(stage, now - previous);
        return now;
    }

    static void noteGeometryWork(int ribbonPoints, int trailPoints, int particles, int volumes,
                                 int ribbonQuads, int trailQuads) {
        GEOMETRY_SAMPLE.recordCounts(ribbonPoints, trailPoints, particles, volumes, ribbonQuads, trailQuads);
    }

    static long beginVolumeSample() {
        return CAPTURE.isRecordingVolume() ? System.nanoTime() : 0L;
    }

    static void endVolumeExtract(long startNs) {
        if (startNs != 0L) VOLUME_SAMPLE.recordExtract(System.nanoTime() - startNs);
    }

    static void noteVolumeSlice(long elapsedNs, int vanillaQuads, int softQuads, boolean overflow) {
        VOLUME_SAMPLE.recordSlice(elapsedNs, vanillaQuads, softQuads, overflow);
    }

    static void noteVolumeRaymarch(long prepareNs, long encodeNs, long copyNs, long compositeNs,
                                   int boxes, boolean half, boolean copiedDepth) {
        VOLUME_SAMPLE.recordRaymarch(prepareNs, encodeNs, copyNs, compositeNs, boxes, half, copiedDepth);
    }

    static void endPlaybackSplit(long startNs, long afterInterpolationNs) {
        if (!enabled) return;
        long end = System.nanoTime();
        PLAYBACK_CPU.recordPlayback(afterInterpolationNs - startNs, end - afterInterpolationNs);
    }

    static void endTick(long startNs) {
        if (startNs == 0L || !enabled) return;
        long elapsed = System.nanoTime() - startNs;
        if (CAPTURE.isRecordingTicks()) TICK_SAMPLE.notePlayback(elapsed);
        recordTickSample(elapsed);
    }

    static void endExtract(long startNs, int effectCount, List<VfxGeometry> geometries) {
        if (startNs == 0L || !enabled) return;
        frameExtractSubmitCpuNs += System.nanoTime() - startNs;
        frameActiveEffects = effectCount;
        if (geometries != null) {
            for (int i = 0; i < geometries.size(); i++) {
                countGeometry(geometries.get(i));
            }
        }
    }

    static void endAuxiliaryExtract(long startNs, VfxGeometry geometry, boolean terrain) {
        if (startNs == 0L || !enabled) return;
        long elapsed = System.nanoTime() - startNs;
        frameExtractSubmitCpuNs += elapsed;
        if (terrain) frameTerrainExtractNs += elapsed;
        else frameAttachedExtractNs += elapsed;
        if (geometry != null) countGeometry(geometry);
    }

    private static double updateAuxExtractAverage(double previous, long elapsedNs) {
        if (!frameHadVfx) return previous * 0.85;
        double ms = elapsedNs / 1_000_000.0;
        return cpuCount == 0 ? ms : previous * 0.88 + ms * 0.12;
    }

    private static void countGeometry(VfxGeometry geometry) {
        frameHadVfx |= geometry.hasGeometry() || geometry.droppedQuads() != 0;
        frameParticles += geometry.particles;
        frameGpuDraws += geometry.gpuMeshDrawCount();
        frameDistortions += geometry.distortionDrawCount();
        frameDroppedQuads += geometry.droppedQuads();
        frameQuads += geometry.batchVertexCount() / 4 + geometry.softVolumeQuadCount()
                + geometry.raymarchVolumeCount() * VfxFrameBudget.RAYMARCH_QUADS + geometry.distortionQuads;
    }

    static void endBudget(VfxFrameBudget budget) {
        if (!enabled) return;
        frameBudgetVertices = budget.usedVertices();
        frameSimplified = budget.simplifiedRadials();
        frameLimited = budget.limited();
    }

    static void endSubmit(long startNs) {
        if (startNs == 0L || !enabled) return;
        long elapsed = System.nanoTime() - startNs;
        frameSubmitCpuNs += elapsed;
        frameExtractSubmitCpuNs += elapsed;
    }

    static void endTelegraphExtract(long startNs, VfxGeometry geometry) {
        if (startNs == 0L || !enabled || geometry == null) return;
        frameExtractSubmitCpuNs += System.nanoTime() - startNs;
        int quads = geometry.radialQuads + geometry.ribbonQuads;
        frameTelegraphQuads += quads;
        frameQuads += quads;
        frameHadVfx |= quads > 0;
    }

    static void endTargetTick(long startNs) {
        if (startNs == 0L || !enabled) return;
        double ms = (System.nanoTime() - startNs) / 1_000_000.0;
        targetQueryEmaMs = targetQueryEmaMs == 0.0 ? ms : targetQueryEmaMs * 0.85 + ms * 0.15;
    }

    static void endGpuMeshPassCpu(long startNs) {
        if (startNs == 0L || !enabled) return;
        framePassCpuNs += System.nanoTime() - startNs;
    }

    static void endDistortionPassCpu(long startNs) {
        if (startNs == 0L || !enabled) return;
        framePassCpuNs += System.nanoTime() - startNs;
    }

    static int beginGpuPass(int kind) {
        if (!enabled || !RenderSystem.isOnRenderThread()) return -1;
        long seq = currentGpuFrameSeq;
        long epoch = resetEpoch;
        if (!registerGpuPass(seq, epoch, queryTail - queryHead < QUERY_RING_SIZE)) return -1;
        FRAME_PASS_MASK[(int) (seq & FRAME_SLOT_MASK)] |= 1 << kind;
        if (!queriesAllocated) {
            for (int i = 0; i < QUERY_RING_SIZE; i++) {
                QUERY_FROM[i] = GL15C.glGenQueries();
                QUERY_TO[i] = GL15C.glGenQueries();
            }
            queriesAllocated = true;
        }
        int slot = queryTail % QUERY_RING_SIZE;
        queryTail++;
        QUERY_SEQ[slot] = seq;
        QUERY_EPOCH[slot] = epoch;
        QUERY_KIND[slot] = kind;
        GL33C.glQueryCounter(QUERY_FROM[slot], GL33C.GL_TIMESTAMP);
        return slot;
    }

    static void endGpuPass(int token) {
        if (token < 0) return;
        GL33C.glQueryCounter(QUERY_TO[token], GL33C.GL_TIMESTAMP);
    }

    static void releaseGpuResources() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && !mc.isSameThread()) {
            mc.execute(VfxPerfMonitor::deleteQueriesOnRenderThread);
        } else {
            deleteQueriesOnRenderThread();
        }
    }

    private static void deleteQueriesOnRenderThread() {
        if (!queriesAllocated) return;
        for (int i = 0; i < QUERY_RING_SIZE; i++) {
            if (QUERY_FROM[i] != 0) GL15C.glDeleteQueries(QUERY_FROM[i]);
            if (QUERY_TO[i] != 0) GL15C.glDeleteQueries(QUERY_TO[i]);
            QUERY_FROM[i] = 0;
            QUERY_TO[i] = 0;
            QUERY_SEQ[i] = 0L;
            QUERY_EPOCH[i] = 0L;
        }
        queriesAllocated = false;
        queryHead = 0;
        queryTail = 0;
        invalidateGpuFrameBuckets();
    }

    private static void invalidateGpuFrameBuckets() {
        // Reset or query deletion makes these joins impossible, even for a stopped, unsaved capture.
        // Overwritten buckets were already dropped, so only the live slots can still be pending.
        if (CAPTURE.size() != 0) {
            for (int slot = 0; slot < FRAME_SLOT_COUNT; slot++) {
                if (FRAME_SEQ[slot] != 0L && FRAME_SUBMITTED[slot] > 0) {
                    CAPTURE.cancelGpu(FRAME_SEQ[slot], FRAME_EPOCH[slot]);
                }
            }
        }
        Arrays.fill(FRAME_SEQ, 0L);
    }

    private static void drainGpuQueries() {
        if (!queriesAllocated) return;
        while (queryHead < queryTail) {
            int slot = queryHead % QUERY_RING_SIZE;
            if (GL15C.glGetQueryObjecti(QUERY_TO[slot], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) {
                return;
            }
            long from = GL33C.glGetQueryObjectui64(QUERY_FROM[slot], GL33C.GL_QUERY_RESULT);
            long to = GL33C.glGetQueryObjectui64(QUERY_TO[slot], GL33C.GL_QUERY_RESULT);
            long elapsed = Math.max(0L, to - from);
            completeGpuQuerySample(QUERY_SEQ[slot], QUERY_EPOCH[slot], QUERY_KIND[slot], elapsed);
            queryHead++;
        }
    }

    static boolean registerGpuPass(long seq, long epoch, boolean querySlotAvailable) {
        int fSlot = (int) (seq & FRAME_SLOT_MASK);
        if (FRAME_SEQ[fSlot] != seq || FRAME_EPOCH[fSlot] != epoch || FRAME_DROPPED[fSlot]) return false;
        if (!querySlotAvailable) {
            FRAME_DROPPED[fSlot] = true;
            droppedGpuFrames++;
            return false;
        }
        FRAME_SUBMITTED[fSlot]++;
        return true;
    }

    static long currentFrameSeqForTest() {
        return currentGpuFrameSeq;
    }

    static long currentResetEpochForTest() {
        return resetEpoch;
    }

    static int gpuSampleCountForTest() {
        return gpuCount;
    }

    static void completeGpuQuerySample(long seq, long epoch, int kind, long elapsedNs) {
        if (epoch != resetEpoch) return;
        int fSlot = (int) (seq & FRAME_SLOT_MASK);
        if (FRAME_SEQ[fSlot] != seq || FRAME_EPOCH[fSlot] != epoch || FRAME_DROPPED[fSlot]) return;
        FRAME_PASS_NS[fSlot][kind] += elapsedNs;
        FRAME_COMPLETED[fSlot]++;
        tryFlushCompletedFrame(fSlot, epoch);
    }

    private static void tryFlushCompletedFrame(int fSlot, long epoch) {
        if (epoch != resetEpoch || !FRAME_CLOSED[fSlot] || FRAME_DROPPED[fSlot]) return;
        int submitted = FRAME_SUBMITTED[fSlot];
        if (submitted > 0 && FRAME_COMPLETED[fSlot] >= submitted) {
            long[] passes = FRAME_PASS_NS[fSlot];
            recordGpuFrameSample(passes[GPU_PASS_MESH], passes[GPU_PASS_DISTORTION],
                    passes[GPU_PASS_RAYMARCH], passes[GPU_PASS_SOFT_VOLUME]);
            CAPTURE.recordGpu(FRAME_SEQ[fSlot], epoch, passes[GPU_PASS_MESH], passes[GPU_PASS_DISTORTION],
                    passes[GPU_PASS_RAYMARCH], passes[GPU_PASS_SOFT_VOLUME]);
            FRAME_CLOSED[fSlot] = false;
            FRAME_SUBMITTED[fSlot] = 0;
            FRAME_COMPLETED[fSlot] = 0;
            Arrays.fill(passes, 0L);
        }
    }

    static void recordFrameTimestamp(long nowNs) {
        if (lastFrameNs != 0L) {
            long dt = nowNs - lastFrameNs;
            if (dt > 0L && dt < MAX_FRAME_DELTA_NS) {
                double dtMs = dt / 1_000_000.0;
                frameDeltaEmaMs = frameDeltaEmaMs == 0.0 ? dtMs : frameDeltaEmaMs * 0.90 + dtMs * 0.10;
                renderFpsEma = 1000.0 / frameDeltaEmaMs;
            }
        }
        lastFrameNs = nowNs;
    }

    static void recordCpuFrameSample(
            boolean hadVfx, long extractSubmitNs, long passCpuNs,
            int effects, int particles, int gpuDraws, int quads, int distortions
    ) {
        lastEffects = effects;
        lastParticles = particles;
        lastGpuDraws = gpuDraws;
        lastQuads = quads;
        lastDistortions = distortions;
        if (!hadVfx) {
            cpuEmaMs *= 0.85;
            extractSubmitCpuEmaMs *= 0.85;
            passCpuEmaMs *= 0.85;
            for (int i = 0; i < GPU_PASS_COUNT; i++) GPU_PASS_EMA_MS[i] *= 0.85;
            return;
        }
        long totalCpuNs = extractSubmitNs + passCpuNs;
        double extMs = extractSubmitNs / 1_000_000.0;
        double passMs = passCpuNs / 1_000_000.0;
        double totalCpuMs = totalCpuNs / 1_000_000.0;
        extractSubmitCpuEmaMs = extractSubmitCpuEmaMs == 0.0 ? extMs : extractSubmitCpuEmaMs * 0.88 + extMs * 0.12;
        passCpuEmaMs = passCpuEmaMs == 0.0 ? passMs : passCpuEmaMs * 0.88 + passMs * 0.12;
        cpuEmaMs = cpuEmaMs == 0.0 ? totalCpuMs : cpuEmaMs * 0.88 + totalCpuMs * 0.12;

        CPU_HISTORY[cpuCursor] = totalCpuNs;
        cpuCursor = (cpuCursor + 1) % WINDOW_SAMPLES;
        if (cpuCount < WINDOW_SAMPLES) cpuCount++;
    }

    static void recordGpuFrameSample(long meshNs, long distNs, long raymarchNs, long softNs) {
        updateGpuPassAverage(GPU_PASS_MESH, meshNs);
        updateGpuPassAverage(GPU_PASS_DISTORTION, distNs);
        updateGpuPassAverage(GPU_PASS_RAYMARCH, raymarchNs);
        updateGpuPassAverage(GPU_PASS_SOFT_VOLUME, softNs);

        GPU_HISTORY[gpuCursor] = meshNs + distNs + raymarchNs + softNs;
        gpuCursor = (gpuCursor + 1) % WINDOW_SAMPLES;
        if (gpuCount < WINDOW_SAMPLES) gpuCount++;
    }

    private static void updateGpuPassAverage(int kind, long elapsedNs) {
        double ms = elapsedNs / 1_000_000.0;
        GPU_PASS_EMA_MS[kind] = gpuCount == 0 ? ms : GPU_PASS_EMA_MS[kind] * 0.88 + ms * 0.12;
    }

    static void recordTickSample(long tickNs) {
        double tickMs = tickNs / 1_000_000.0;
        tickEmaMs = tickEmaMs == 0.0 ? tickMs : tickEmaMs * 0.85 + tickMs * 0.15;
        TICK_HISTORY[tickCursor] = tickNs;
        tickCursor = (tickCursor + 1) % WINDOW_SAMPLES;
        if (tickCount < WINDOW_SAMPLES) tickCount++;
    }

    static void maybeRefreshFormattedLines(long nowNs) {
        if (lastHudFormatNs != 0L && nowNs - lastHudFormatNs < HUD_REFRESH_NS) {
            return;
        }
        lastHudFormatNs = nowNs;
        cpuP95Ms = percentileMs(CPU_HISTORY, cpuCount, 95);
        gpuP95Ms = percentileMs(GPU_HISTORY, gpuCount, 95);
        tickP95Ms = percentileMs(TICK_HISTORY, tickCount, 95);

        int gameFps = (int) Math.round(renderFpsEma);
        int framesPerTick = Math.max(0, (int) Math.round(renderFpsEma / ThreeBeatEnvelope.TICKS_PER_SECOND));
        line1 = String.format(Locale.ROOT,
                "Game: %d fps (%.2fms) · Sim: %dHz (%d khung/tick) · Tick%d: %.2fms (p95 %.2f) · Aim %.2fms · Heap avg B/call tick/ext/submit/draw %s/%s/%s/%s",
                gameFps, frameDeltaEmaMs, VfxPlayback.MIN_VFX_FPS, framesPerTick,
                VfxPlayback.MIN_VFX_FPS, tickEmaMs, tickP95Ms, targetQueryEmaMs,
                HeapStage.TICK.meanBytes(), HeapStage.EXTRACT.meanBytes(), HeapStage.SUBMIT.meanBytes(), HeapStage.DRAW.meanBytes());
        double measuredGpuMs = 0.0;
        for (double ms : GPU_PASS_EMA_MS) measuredGpuMs += ms;
        line2 = String.format(Locale.ROOT,
                "CPU %.2fms (p95 %.2f) [Ext %.2f · Pass %.2f] · GPU đo* %.2fms (Mesh %.2f · Dist %.2f · p95 %.2f · bỏ %d) | E%d P%d G%d Q%d D%d T%d",
                cpuEmaMs, cpuP95Ms, extractSubmitCpuEmaMs, passCpuEmaMs,
                measuredGpuMs, GPU_PASS_EMA_MS[GPU_PASS_MESH], GPU_PASS_EMA_MS[GPU_PASS_DISTORTION], gpuP95Ms, droppedGpuFrames,
                lastEffects, lastParticles, lastGpuDraws, lastQuads, lastDistortions, lastTelegraphQuads);
        if (lastDroppedQuads > 0) line2 += " · Cắt " + lastDroppedQuads + "Q";
        line3 = String.format(Locale.ROOT,
                "CPU extract: Địa hình %.2fms · Gắn thực thể %.2fms | GPU đo*: Raymarch %.2fms · Soft %.2fms (chỉ các pass đã đo)",
                terrainExtractEmaMs, attachedExtractEmaMs, GPU_PASS_EMA_MS[GPU_PASS_RAYMARCH], GPU_PASS_EMA_MS[GPU_PASS_SOFT_VOLUME]);
        line4 = PLAYBACK_CPU.sampleCount() == 0 ? "Playback CPU split: no samples" : String.format(Locale.ROOT,
                "Playback CPU ms: Interp p95 %.3f max %.3f | Geom p95 %.3f max %.3f | n=%d",
                PLAYBACK_CPU.interpolationP95() / 1_000_000.0, PLAYBACK_CPU.interpolationMax() / 1_000_000.0,
                PLAYBACK_CPU.geometryP95() / 1_000_000.0, PLAYBACK_CPU.geometryMax() / 1_000_000.0,
                PLAYBACK_CPU.sampleCount());
        if (lastLimited) line2 += " · Giới hạn VFX (" + lastBudgetVertices + "V)";
        if (lastSimplified > 0) line2 += " · LOD " + lastSimplified;
    }

    private static double percentileMs(long[] buf, int count, int p) {
        if (count <= 0) return 0.0;
        System.arraycopy(buf, 0, SORT_SCRATCH, 0, count);
        Arrays.sort(SORT_SCRATCH, 0, count);
        int idx = Math.clamp((int) Math.ceil(count * (p / 100.0)) - 1, 0, count - 1);
        return SORT_SCRATCH[idx] / 1_000_000.0;
    }

    static String hudLine1() {
        return line1;
    }

    static String hudLine2() {
        return line2;
    }

    static String hudLine3() {
        return line3;
    }

    static void drawWorkbenchHud(GuiGraphicsExtractor g, Font font, int width, int guiScale) {
        int boxW = Math.max(Math.max(font.width(line1), font.width(line2)),
                Math.max(font.width(line3), font.width(line4))) + 12;
        float scale = VdfWorkbenchLayout.perfScale(width, guiScale, boxW);
        g.pose().pushMatrix();
        try {
            g.pose().translate((width - boxW * scale) / 2, 8);
            g.pose().scale(scale);
            drawHudAt(g, font, 0, 0, boxW, line1, line2, line3, line4);
        } finally {
            g.pose().popMatrix();
        }
    }

    static void drawHudCentered(GuiGraphicsExtractor g, Font font, int screenW, int y, int maxRightEdge, int fallbackY) {
        if (!enabled) return;
        String l1 = line1;
        String l2 = line2;
        String l3 = line3;
        String l4 = line4;
        int w1 = font.width(l1);
        int w2 = Math.max(Math.max(font.width(l2), font.width(l3)), font.width(l4));
        int boxW = Math.max(w1, w2) + 12;
        int x = Math.max(8, (screenW - boxW) / 2);
        int drawY = y;
        if (x + boxW > maxRightEdge) {
            x = 8;
            drawY = fallbackY;
        }
        drawHudAt(g, font, x, drawY, boxW, l1, l2, l3, l4);
    }

    static void drawHud(GuiGraphicsExtractor g, Font font, int x, int y) {
        if (!enabled) return;
        String l1 = line1;
        String l2 = line2;
        String l3 = line3;
        String l4 = line4;
        int w1 = font.width(l1);
        int w2 = Math.max(Math.max(font.width(l2), font.width(l3)), font.width(l4));
        drawHudAt(g, font, x, y, Math.max(w1, w2) + 12, l1, l2, l3, l4);
    }

    private static void drawHudAt(GuiGraphicsExtractor g, Font font, int x, int y, int boxW, String l1, String l2, String l3, String l4) {
        int boxH = !l4.isEmpty() ? 51 : l2.isEmpty() ? 18 : l3.isEmpty() ? 29 : 40;
        g.fill(x, y, x + boxW, y + boxH, 0xCC0D1420);
        g.fill(x, y, x + boxW, y + 1, 0xFF4BE8FF);
        g.text(font, l1, x + 6, y + 5, 0xFFE6F7FF);
        if (!l2.isEmpty()) {
            g.text(font, l2, x + 6, y + 16, 0xFFA4C6E6);
        }
        if (!l3.isEmpty()) {
            g.text(font, l3, x + 6, y + 27, 0xFFA4C6E6);
        }
        if (!l4.isEmpty()) {
            g.text(font, l4, x + 6, y + 38, 0xFFA4C6E6);
        }
    }
}
