package dev.runrender.runtime.client;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class VfxPerfMonitorTest {
    @Test
    void showsBudgetPressureOnlyWhilePresent() {
        VfxPerfMonitor.setEnabled(true);
        var budget = new VfxFrameBudget();
        budget.planRadials(4096);
        var camera = new net.minecraft.client.renderer.state.level.CameraRenderState();
        camera.pos = net.minecraft.world.phys.Vec3.ZERO;
        camera.orientation = new org.joml.Quaternionf();
        var g = new VfxGeometry(1);
        g.begin(camera, budget);
        g.radial(0, 0, 20, .5, .5, 0, null, 0, -1, false);
        assertFalse(budget.tryVertices(VfxFrameBudget.MAX_VERTICES));
        VfxPerfMonitor.endBudget(budget);
        VfxPerfMonitor.beginFrameBucket();
        VfxPerfMonitor.onFramePost(null);
        String line = VfxPerfMonitor.hudLine2();
        assertTrue(line.contains("Giới hạn VFX (64V)"), line);
        assertTrue(line.contains("LOD 1"), line);
        VfxPerfMonitor.beginFrameBucket();
        VfxPerfMonitor.onFramePost(null);
        VfxPerfMonitor.maybeRefreshFormattedLines(System.nanoTime() + 250_000_000L);
        assertFalse(VfxPerfMonitor.hudLine2().contains("Giới hạn VFX"));
        assertFalse(VfxPerfMonitor.hudLine2().contains("LOD"));
    }

    @Test
    void telegraphGeometryAloneProducesAnExtractSample() {
        VfxPerfMonitor.setEnabled(true);
        var preview = new VfxGeometry(0L);
        preview.radialQuads = 24;
        preview.ribbonQuads = 4;
        VfxPerfMonitor.endTelegraphExtract(System.nanoTime() - 400_000L, preview);
        VfxPerfMonitor.beginFrameBucket();
        VfxPerfMonitor.onFramePost(null);
        String line = VfxPerfMonitor.hudLine2();
        assertTrue(line.contains("E0 P0 G0 Q28 D0 T28"), line);
        assertFalse(line.contains("p95 0.00) [Ext"), line);

        VfxPerfMonitor.beginFrameBucket();
        VfxPerfMonitor.onFramePost(null);
        VfxPerfMonitor.maybeRefreshFormattedLines(System.nanoTime() + 250_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("E0 P0 G0 Q0 D0 T0"), VfxPerfMonitor.hudLine2());
    }

    @Test
    void terrainOrAttachedGeometryAloneProducesACpuSample() {
        VfxPerfMonitor.setEnabled(true);
        for (boolean terrain : new boolean[]{true, false}) {
            VfxPerfMonitor.resetStats();
            var camera = new net.minecraft.client.renderer.state.level.CameraRenderState();
            camera.pos = net.minecraft.world.phys.Vec3.ZERO;
            camera.orientation = new org.joml.Quaternionf();
            var geometry = new VfxGeometry(1);
            geometry.begin(camera, new VfxFrameBudget());
            geometry.radial(0, 0, 20, .5, .5, 0, null, 0, -1, false);
            assertTrue(geometry.hasGeometry());

            VfxPerfMonitor.endAuxiliaryExtract(System.nanoTime() - 1_000_000L, geometry, terrain);
            VfxPerfMonitor.beginFrameBucket();
            VfxPerfMonitor.onFramePost(null);

            String summary = VfxPerfMonitor.hudLine2();
            String detail = VfxPerfMonitor.hudLine3();
            assertTrue(summary.contains("E0 P0 G0 Q64 D0 T0"), summary);
            assertFalse(summary.contains("p95 0.00) [Ext"), summary);
            assertEquals(!terrain, detail.contains("Địa hình 0.00ms"), detail);
            assertEquals(terrain, detail.contains("Gắn thực thể 0.00ms"), detail);
        }
    }

    @AfterEach
    void tearDown() {
        VfxPerfMonitor.discardCapture();
        VfxPerfMonitor.setEnabled(false);
        VfxPerfMonitor.resetStats();
    }

    private static long captureFrame(int passes) {
        VfxPerfMonitor.onFramePre(null);
        long frame = VfxPerfMonitor.currentFrameSeqForTest();
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        for (int i = 0; i < passes; i++) assertTrue(VfxPerfMonitor.registerGpuPass(frame, epoch, true));
        VfxPerfMonitor.onFramePost(null);
        return frame;
    }

    @Test
    void resetDuringCaptureCancelsOnlyOutstandingRowsEvenAfterBucketReuse(@TempDir Path dir) throws IOException {
        VfxPerfMonitor.setEnabled(true);
        assertTrue(VfxPerfMonitor.startCapture(false));
        long firstEpoch = VfxPerfMonitor.currentResetEpochForTest();
        captureFrame(0);
        long done = captureFrame(1);
        VfxPerfMonitor.completeGpuQuerySample(done, firstEpoch, VfxPerfMonitor.GPU_PASS_MESH, 7);
        VfxPerfMonitor.onFramePre(null);
        long dropped = VfxPerfMonitor.currentFrameSeqForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(dropped, firstEpoch, true));
        assertFalse(VfxPerfMonitor.registerGpuPass(dropped, firstEpoch, false));
        VfxPerfMonitor.onFramePost(null);
        long partial = captureFrame(2);
        VfxPerfMonitor.completeGpuQuerySample(partial, firstEpoch, VfxPerfMonitor.GPU_PASS_MESH, 11);
        long pending = captureFrame(1);
        VfxPerfMonitor.resetStats();
        assertTrue(VfxPerfMonitor.isCaptureRecording());
        captureFrame(1);
        VfxPerfMonitor.resetStats();
        VfxPerfMonitor.resetStats();

        // Reuse the pending frame's aggregation slot, leaving a sequence gap in the CSV.
        for (int i = 0; i < 62; i++) VfxPerfMonitor.beginFrameBucket();
        long currentEpoch = VfxPerfMonitor.currentResetEpochForTest();
        long current = captureFrame(1);
        assertEquals(pending + 64, current);
        VfxPerfMonitor.completeGpuQuerySample(pending, firstEpoch, VfxPerfMonitor.GPU_PASS_MESH, 99);
        VfxPerfMonitor.completeGpuQuerySample(current, firstEpoch, VfxPerfMonitor.GPU_PASS_MESH, 99);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());
        VfxPerfMonitor.completeGpuQuerySample(current, currentEpoch, VfxPerfMonitor.GPU_PASS_MESH, 13);
        assertEquals(1, VfxPerfMonitor.gpuSampleCountForTest());
        captureFrame(1); // Save without waiting for the current epoch's last query.

        var rows = Files.readAllLines(VfxPerfMonitor.saveCapture(dir)).stream()
                .map(line -> List.of(line.split(",", -1))).toList();
        var header = rows.getFirst();
        assertEquals(List.of("gpu_status", "gpu_pass_mask", "gpu_mesh_ns", "gpu_distortion_ns",
                "gpu_raymarch_ns", "gpu_soft_ns"), header.subList(19, 25));
        for (var row : rows) assertEquals(header.size(), row.size());
        assertEquals(List.of("gpu_status", "none", "complete", "dropped", "canceled", "canceled",
                "canceled", "complete", "pending"), rows.stream().map(row -> row.get(19)).toList());
        assertEquals(List.of(Long.toString(partial), Long.toString(firstEpoch)), rows.get(4).subList(0, 2));
        for (int i = 4; i <= 6; i++) assertEquals(List.of("", "", "", ""), rows.get(i).subList(21, 25));
    }

    @Test
    void disablingPerfStopsButKeepsTheCaptureWithCanceledQueries(@TempDir Path dir) throws IOException {
        VfxPerfMonitor.setEnabled(true);
        assertTrue(VfxPerfMonitor.startCapture(false));
        captureFrame(1);
        VfxPerfMonitor.setEnabled(false);
        assertFalse(VfxPerfMonitor.isCaptureRecording());
        assertEquals(1, VfxPerfMonitor.captureSize());
        var row = Files.readAllLines(VfxPerfMonitor.saveCapture(dir)).get(1).split(",", -1);
        assertEquals("canceled", row[19]);
    }

    @Test
    void releasingGpuResourcesCancelsOutstandingRowsWithoutResettingEpoch(@TempDir Path dir) throws Exception {
        VfxPerfMonitor.setEnabled(true);
        assertTrue(VfxPerfMonitor.startCapture(false));
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        long frame = captureFrame(1);
        // Simulate the allocated ring on logout. No GL handles exist in this headless test.
        var allocated = VfxPerfMonitor.class.getDeclaredField("queriesAllocated");
        allocated.setAccessible(true);
        assertFalse(allocated.getBoolean(null));
        try {
            allocated.setBoolean(null, true);
            VfxPerfMonitor.releaseGpuResources();
            assertFalse(allocated.getBoolean(null));
        } finally {
            allocated.setBoolean(null, false);
        }
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_MESH, 99);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());
        assertEquals(epoch, VfxPerfMonitor.currentResetEpochForTest());
        captureFrame(1);
        var rows = Files.readAllLines(VfxPerfMonitor.saveCapture(dir));
        assertEquals("canceled", rows.get(1).split(",", -1)[19]);
        assertEquals("pending", rows.get(2).split(",", -1)[19]);
    }

    @Test
    void volumeTimesAreOptInAndStayWithTheFrameAcrossReset(@TempDir Path dir) throws Exception {
        VfxPerfMonitor.setEnabled(true);
        assertEquals(0L, VfxPerfMonitor.beginVolumeSample(), "HUD alone does not collect volume timing");
        assertTrue(VfxPerfMonitor.startCapture(false));
        assertEquals(0L, VfxPerfMonitor.beginVolumeSample(), "Ordinary CSV keeps its overhead and schema");
        captureFrame(0);
        assertEquals(28, Files.readAllLines(VfxPerfMonitor.saveCapture(dir)).getFirst().split(",", -1).length);

        assertTrue(VfxPerfMonitor.startCapture(true));
        assertNotEquals(0L, VfxPerfMonitor.beginVolumeSample());
        // Extraction can happen before Pre; Pre must not discard that frame's measurements.
        VfxPerfMonitor.noteVolumeSlice(21, 12, 0, false);
        VfxPerfMonitor.onFramePre(null);
        long seq = VfxPerfMonitor.currentFrameSeqForTest();
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(seq, epoch, true));
        // In game beginGpuPass also records the pass bit before submitting the GL timestamps.
        var field = VfxPerfMonitor.class.getDeclaredField("FRAME_PASS_MASK");
        field.setAccessible(true);
        var masks = (int[]) field.get(null);
        masks[(int) (seq & (masks.length - 1))] = 1 << VfxPerfMonitor.GPU_PASS_RAYMARCH;
        VfxPerfMonitor.noteVolumeRaymarch(80, 40, 3, 7, 5, true, true);
        VfxPerfMonitor.onFramePost(null);
        VfxPerfMonitor.completeGpuQuerySample(seq, epoch, VfxPerfMonitor.GPU_PASS_RAYMARCH, 101);

        VfxPerfMonitor.noteVolumeSlice(99, 21, 0, true);
        VfxPerfMonitor.resetStats(); // An unfinished frame must not leak its measurements into the next epoch.
        captureFrame(0);

        var rows = Files.readAllLines(VfxPerfMonitor.saveCapture(dir)).stream()
                .map(line -> List.of(line.split(",", -1))).toList();
        assertEquals("volume_extract_cpu_ns", rows.getFirst().get(28));
        assertEquals("101", rows.get(1).get(23));
        assertEquals(List.of("0", "21", "12", "0", "0", "80", "40", "3", "7", "0", "5", "1"),
                rows.get(1).subList(28, 40));
        assertEquals(java.util.Collections.nCopies(12, "0"), rows.get(2).subList(28, 40));
        assertEquals(0L, VfxPerfMonitor.beginVolumeSample());
    }

    @Test
    void disabledByDefaultAndZeroOverheadGuardsStayInactive() {
        assertFalse(VfxPerfMonitor.isEnabled());
        assertEquals(0L, VfxPerfMonitor.beginSample());
        assertEquals(-1, VfxPerfMonitor.beginGpuPass(VfxPerfMonitor.GPU_PASS_MESH));
    }

    @Test
    void reportsHonestPerStageBreakdownWithoutSynthesizingVfxFps() {
        assertTrue(VfxPerfMonitor.toggle());
        assertTrue(VfxPerfMonitor.isEnabled());

        long baseNs = 1_000_000_000L;
        long frameStepNs = 833_333L; // ~1200 FPS
        for (int i = 0; i < 40; i++) {
            VfxPerfMonitor.recordFrameTimestamp(baseNs + i * frameStepNs);
            VfxPerfMonitor.recordCpuFrameSample(true, 300_000L, 100_000L, 1, 39, 39, 12, 1);
            VfxPerfMonitor.recordGpuFrameSample(80_000L, 40_000L, 0L, 0L);
            if (i % 4 == 0) {
                VfxPerfMonitor.recordTickSample(250_000L);
            }
        }
        VfxPerfMonitor.maybeRefreshFormattedLines(baseNs + 300_000_000L);

        String l1 = VfxPerfMonitor.hudLine1();
        String l2 = VfxPerfMonitor.hudLine2();
        assertTrue(l1.contains("Game: 1200 fps"), "Unexpected line1: " + l1);
        assertTrue(l1.contains("Sim: 120Hz (60 khung/tick)"), "Unexpected line1: " + l1);
        assertTrue(l1.contains("Tick120: 0.25ms (p95 0.25)"), "Unexpected line1: " + l1);
        assertFalse(l1.contains("VFX Render"), "Must not synthesize VFX Render FPS from gameFps: " + l1);
        assertFalse(l1.contains("Tối đa riêng VFX"), "Must not report partial GPU pass inverse as full VFX ceiling: " + l1);
        assertTrue(l2.contains("CPU 0.40ms (p95 0.40) [Ext 0.30 · Pass 0.10]"), "Unexpected line2: " + l2);
        assertTrue(l2.contains("GPU đo* 0.12ms (Mesh 0.08 · Dist 0.04 · p95 0.12 · bỏ 0)"), "Unexpected line2: " + l2);
        assertTrue(l2.contains("E1 P39 G39 Q12 D1"), "Unexpected line2: " + l2);

        assertFalse(VfxPerfMonitor.toggle());
        assertFalse(VfxPerfMonitor.isEnabled());
    }

    @Test
    void groupsMultiPassGpuQueriesIntoSingleFrameSampleEvenAcrossStaggeredDrains() {
        VfxPerfMonitor.setEnabled(true);

        // Frame A has both mesh and distortion passes; mesh returns first, distortion finishes later.
        VfxPerfMonitor.beginFrameBucket();
        long frameA = VfxPerfMonitor.currentFrameSeqForTest();
        long epochA = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(frameA, epochA, true));
        assertTrue(VfxPerfMonitor.registerGpuPass(frameA, epochA, true));
        VfxPerfMonitor.closeFrameBucket(frameA, epochA);

        VfxPerfMonitor.completeGpuQuerySample(frameA, epochA, VfxPerfMonitor.GPU_PASS_MESH, 120_000L);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest(),
                "Partial frame GPU query must wait for remaining passes in the same frame");

        // Interleave Frame B beginning before Frame A's distortion finishes.
        VfxPerfMonitor.beginFrameBucket();
        long frameB = VfxPerfMonitor.currentFrameSeqForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(frameB, epochA, true));
        VfxPerfMonitor.closeFrameBucket(frameB, epochA);

        VfxPerfMonitor.completeGpuQuerySample(frameA, epochA, VfxPerfMonitor.GPU_PASS_DISTORTION, 80_000L);
        assertEquals(1, VfxPerfMonitor.gpuSampleCountForTest(),
                "Completing all passes of Frame A must emit exactly one combined sample");

        VfxPerfMonitor.completeGpuQuerySample(frameB, epochA, VfxPerfMonitor.GPU_PASS_MESH, 50_000L);
        assertEquals(2, VfxPerfMonitor.gpuSampleCountForTest());

        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("p95 0.20"),
                "Expected merged 0.12 + 0.08 = 0.20ms p95 frame sample, got: " + VfxPerfMonitor.hudLine2());
    }

    @Test
    void includesBothVolumeTimingsInTheSameFrameAndKeepsTheirBreakdown() {
        VfxPerfMonitor.setEnabled(true);
        VfxPerfMonitor.beginFrameBucket();
        long frame = VfxPerfMonitor.currentFrameSeqForTest();
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        for (int i = 0; i < 4; i++) {
            assertTrue(VfxPerfMonitor.registerGpuPass(frame, epoch, true));
        }

        // Results can arrive over several drains, including before the frame bucket closes.
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_SOFT_VOLUME, 100_000L);
        VfxPerfMonitor.closeFrameBucket(frame, epoch);
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_MESH, 200_000L);
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_RAYMARCH, 300_000L);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_DISTORTION, 400_000L);
        assertEquals(1, VfxPerfMonitor.gpuSampleCountForTest());

        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("GPU đo* 1.00ms (Mesh 0.20 · Dist 0.40 · p95 1.00"),
                VfxPerfMonitor.hudLine2());
        assertTrue(VfxPerfMonitor.hudLine3().contains("Raymarch 0.30ms · Soft 0.10ms"), VfxPerfMonitor.hudLine3());
    }

    @Test
    void dropsWholeGpuFrameWhenSecondPassCannotReserveQuery() {
        VfxPerfMonitor.setEnabled(true);
        VfxPerfMonitor.beginFrameBucket();
        long frame = VfxPerfMonitor.currentFrameSeqForTest();
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(frame, epoch, true));
        assertFalse(VfxPerfMonitor.registerGpuPass(frame, epoch, false));
        assertFalse(VfxPerfMonitor.registerGpuPass(frame, epoch, true));
        VfxPerfMonitor.closeFrameBucket(frame, epoch);

        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_MESH, 900_000L);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());

        VfxPerfMonitor.beginFrameBucket();
        long nextFrame = VfxPerfMonitor.currentFrameSeqForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(nextFrame, epoch, true));
        VfxPerfMonitor.closeFrameBucket(nextFrame, epoch);
        VfxPerfMonitor.completeGpuQuerySample(nextFrame, epoch, VfxPerfMonitor.GPU_PASS_MESH, 60_000L);
        assertEquals(1, VfxPerfMonitor.gpuSampleCountForTest());
        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("p95 0.06 · bỏ 1"), VfxPerfMonitor.hudLine2());

        VfxPerfMonitor.resetStats();
        VfxPerfMonitor.maybeRefreshFormattedLines(600_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("p95 0.00 · bỏ 0"), VfxPerfMonitor.hudLine2());
    }

    @Test
    void countsUnfinishedGpuFrameWhenItsBucketIsReused() {
        VfxPerfMonitor.setEnabled(true);
        VfxPerfMonitor.beginFrameBucket();
        long frame = VfxPerfMonitor.currentFrameSeqForTest();
        long epoch = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(frame, epoch, true));
        VfxPerfMonitor.closeFrameBucket(frame, epoch);

        for (int i = 0; i < 64; i++) {
            VfxPerfMonitor.beginFrameBucket();
        }
        VfxPerfMonitor.completeGpuQuerySample(frame, epoch, VfxPerfMonitor.GPU_PASS_MESH, 80_000L);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());
        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("p95 0.00 · bỏ 1"), VfxPerfMonitor.hudLine2());
    }

    @Test
    void averagesBothGpuPassesFromTheSameFirstFrame() {
        VfxPerfMonitor.setEnabled(true);
        VfxPerfMonitor.recordGpuFrameSample(100_000L, 0L, 0L, 0L);
        VfxPerfMonitor.recordGpuFrameSample(0L, 100_000L, 0L, 0L);
        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("GPU đo* 0.10ms (Mesh 0.09 · Dist 0.01"),
                VfxPerfMonitor.hudLine2());
    }

    @Test
    void resetDiscardsInFlightPreResetGpuQueries() {
        VfxPerfMonitor.setEnabled(true);

        VfxPerfMonitor.beginFrameBucket();
        long oldSeq = VfxPerfMonitor.currentFrameSeqForTest();
        long oldEpoch = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(oldSeq, oldEpoch, true));
        VfxPerfMonitor.closeFrameBucket(oldSeq, oldEpoch);

        // User calls /vdf perf reset while oldSeq query is still pending on the GPU.
        VfxPerfMonitor.resetStats();
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest());

        // Old query finally drains after reset -> must be discarded completely.
        VfxPerfMonitor.completeGpuQuerySample(oldSeq, oldEpoch, VfxPerfMonitor.GPU_PASS_MESH, 900_000L);
        assertEquals(0, VfxPerfMonitor.gpuSampleCountForTest(),
                "In-flight pre-reset GPU queries must not pollute post-reset stats");

        // Post-reset query records normally.
        VfxPerfMonitor.beginFrameBucket();
        long newSeq = VfxPerfMonitor.currentFrameSeqForTest();
        long newEpoch = VfxPerfMonitor.currentResetEpochForTest();
        assertTrue(VfxPerfMonitor.registerGpuPass(newSeq, newEpoch, true));
        VfxPerfMonitor.closeFrameBucket(newSeq, newEpoch);
        VfxPerfMonitor.completeGpuQuerySample(newSeq, newEpoch, VfxPerfMonitor.GPU_PASS_MESH, 60_000L);
        assertEquals(1, VfxPerfMonitor.gpuSampleCountForTest());

        VfxPerfMonitor.maybeRefreshFormattedLines(500_000_000L);
        assertTrue(VfxPerfMonitor.hudLine2().contains("GPU đo* 0.06ms (Mesh 0.06 · Dist 0.00"),
                "Expected clean post-reset GPU stats, got: " + VfxPerfMonitor.hudLine2());
    }
}
