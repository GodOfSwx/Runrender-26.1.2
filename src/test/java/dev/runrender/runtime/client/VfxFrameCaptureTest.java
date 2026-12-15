package dev.runrender.runtime.client;

import java.io.StringWriter;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class VfxFrameCaptureTest {
    private static void cpu(VfxFrameCapture trace, long seq, long epoch, long postNs, boolean measureVertices,
                            int gpuState, int gpuMask) {
        trace.recordCpu(seq, epoch, postNs, measureVertices, 17, 2, 12, 24,
                4, 9, 11, 20, 3, 6, 6, 5, 120, 1, true, gpuState, gpuMask);
    }

    private static List<List<String>> csv(VfxFrameCapture trace) throws Exception {
        var text = new StringWriter();
        trace.writeCsv(text);
        return text.toString().lines().map(line -> List.of(line.split(",", -1))).toList();
    }

    @Test
    void exportsRawIntervalsAndDistinguishesProbeOffFromAnEmptyCallback() throws Exception {
        var trace = new VfxFrameCapture(3);
        trace.start();
        cpu(trace, 10, 1, 1_000_000L, false, VfxFrameCapture.GPU_NONE, 0);
        cpu(trace, 11, 1, 701_000_000L, true, VfxFrameCapture.GPU_NONE, 0);
        var data = csv(trace);
        assertEquals(28, data.getFirst().size());
        assertEquals(List.of("", "0", "", "", "", ""), data.get(1).subList(2, 8));
        assertEquals(List.of("700000000", "1", "17", "2", "12", "24"), data.get(2).subList(2, 8));
        assertEquals(List.of("none", "0", "", "", "", ""), data.get(2).subList(19, 25));
    }

    @Test
    void joinsDelayedGpuByActualFrameAndEpochAndLeavesMissingPassesBlank() throws Exception {
        var trace = new VfxFrameCapture(4);
        trace.start();
        cpu(trace, 100, 1, 100, true, VfxFrameCapture.GPU_PENDING, 1);
        cpu(trace, 102, 2, 200, true, VfxFrameCapture.GPU_PENDING, 4);
        cpu(trace, 103, 2, 300, true, VfxFrameCapture.GPU_PENDING, 1);
        trace.recordGpu(101, 2, 10, 10, 10, 10);
        trace.recordGpu(100, 2, 99, 99, 99, 99);
        trace.recordGpu(102, 2, 0, 0, 37, 0);
        trace.dropGpu(103, 2);
        var data = csv(trace);
        assertEquals(List.of("pending", "1", "", "", "", ""), data.get(1).subList(19, 25));
        assertEquals(List.of("complete", "4", "", "", "37", ""), data.get(2).subList(19, 25));
        assertEquals(List.of("dropped", "1", "", "", "", ""), data.get(3).subList(19, 25));
    }

    @Test
    void cancellationKeepsPassMaskAndCannotAffectAReusedSequenceInAnotherEpoch() throws Exception {
        var trace = new VfxFrameCapture(1);
        trace.start();
        cpu(trace, 42, 7, 100, true, VfxFrameCapture.GPU_PENDING, 5);
        assertFalse(trace.isRecording());
        trace.cancelGpu(42, 7);
        trace.recordGpu(42, 7, 12, 0, 34, 0);
        trace.dropGpu(42, 7);
        assertEquals(List.of("canceled", "5", "", "", "", ""), csv(trace).get(1).subList(19, 25));

        trace.discard();
        trace.start();
        cpu(trace, 42, 8, 200, true, VfxFrameCapture.GPU_PENDING, 5);
        trace.cancelGpu(42, 7);
        trace.recordGpu(42, 7, 99, 0, 99, 0);
        trace.recordGpu(42, 8, 7, 0, 23, 0);
        trace.cancelGpu(42, 8);
        assertEquals(List.of("complete", "5", "7", "", "23", ""), csv(trace).get(1).subList(19, 25));
    }

    @Test
    void capacityFreezesCpuCollectionButAllowsLateGpuThenDiscardsSafely() throws Exception {
        var trace = new VfxFrameCapture(1);
        trace.start();
        cpu(trace, 800, 9, 30, true, VfxFrameCapture.GPU_PENDING, 1);
        assertTrue(trace.isFull());
        assertFalse(trace.isRecording());
        assertThrows(IllegalStateException.class, trace::start);
        cpu(trace, 801, 9, 40, true, VfxFrameCapture.GPU_NONE, 0);
        trace.recordGpu(800, 9, 50, 0, 0, 0);
        assertEquals("50", csv(trace).get(1).get(21));
        trace.discard();
        trace.start();
        cpu(trace, 802, 9, 60, false, VfxFrameCapture.GPU_NONE, 0);
        assertEquals(1, trace.size());
        assertEquals("", csv(trace).get(1).get(21));
    }

    @Test
    void appendsLodCountsEvenWhenNoGpuPassWasSampled() throws Exception {
        var trace = new VfxFrameCapture(3);
        trace.start();
        cpu(trace, 60, 1, 100, false, VfxFrameCapture.GPU_NONE, 0);
        trace.recordTrailLod(60, 1, false, 45, 33);
        cpu(trace, 61, 1, 200, true, VfxFrameCapture.GPU_PENDING, 4);
        trace.recordTrailLod(61, 2, true, 90, 20);
        assertEquals(List.of("0", "0", "0"), csv(trace).get(2).subList(25, 28));
        trace.recordTrailLod(61, 1, true, 90, 20);
        trace.recordGpu(61, 1, 0, 0, 31, 0);
        var data = csv(trace);
        assertEquals(List.of("0", "0", "0"), data.get(1).subList(25, 28));
        assertEquals("31", data.get(2).get(23));
        assertEquals(List.of("1", "90", "20"), data.get(2).subList(25, 28));
    }
    @Test
    void optionalVolumeSampleSurvivesLastRowAndGpuCancellation() throws Exception {
        var trace = new VfxFrameCapture(1);
        var volume = new VfxVolumeFrameSample();
        trace.start(true);
        assertTrue(trace.isRecordingVolume());
        cpu(trace, 900, 3, 70, true, VfxFrameCapture.GPU_PENDING, 4);
        assertTrue(trace.isFull());
        assertFalse(trace.isRecordingVolume());
        volume.recordExtract(30);
        volume.recordSlice(21, 0, 60, true);
        volume.recordRaymarch(8, 6, 0, 0, 2, false, false);
        volume.recordRaymarch(9, 5, 2, 1, 3, true, true);
        trace.recordVolume(900, 2, volume); // Wrong epoch.
        assertEquals(java.util.Collections.nCopies(12, "0"), csv(trace).get(1).subList(28, 40));
        trace.recordVolume(900, 3, volume);
        trace.cancelGpu(900, 3);
        var rows = csv(trace);
        assertEquals(40, rows.getFirst().size());
        assertEquals("canceled", rows.get(1).get(19));
        assertEquals(List.of("30", "21", "0", "60", "1", "17", "11", "2", "1", "2", "3", "1"),
                rows.get(1).subList(28, 40));

        trace.discard();
        trace.start();
        cpu(trace, 901, 3, 80, true, VfxFrameCapture.GPU_NONE, 0);
        trace.recordVolume(901, 3, volume);
        assertEquals(28, csv(trace).get(1).size());
    }

    @Test
    void geometryAndVolumeColumnsCombineWithoutChangingGpuJoin() throws Exception {
        var trace = new VfxFrameCapture(1);
        var geometry = new VfxGeometryFrameSample();
        var volume = new VfxVolumeFrameSample();
        trace.start(true, true);
        assertTrue(trace.isRecordingGeometry());
        cpu(trace, 950, 5, 100, false, VfxFrameCapture.GPU_PENDING, 4);
        assertFalse(trace.isRecordingGeometry()); // Final CPU row reached capacity.
        geometry.recordTime(VfxGeometryFrameSample.ELEMENTS, 24);
        geometry.recordTime(VfxGeometryFrameSample.ELEMENT_MESH, 11);
        geometry.recordTime(VfxGeometryFrameSample.TRAIL, 38);
        geometry.recordCounts(7, 12, 3, 2, 18, 24);
        trace.recordGeometry(950, 4, geometry);
        assertEquals(java.util.Collections.nCopies(15, "0"), csv(trace).get(1).subList(40, 55));
        trace.recordGeometry(950, 5, geometry);
        volume.recordExtract(15);
        trace.recordVolume(950, 5, volume);
        trace.recordGpu(950, 5, 0, 0, 49, 0);
        var rows = csv(trace);
        assertEquals("volume_extract_cpu_ns", rows.getFirst().get(28));
        assertEquals("geom_pose_cpu_ns", rows.getFirst().get(40));
        assertEquals("49", rows.get(1).get(23));
        assertEquals("15", rows.get(1).get(28));
        assertEquals(List.of("0", "24", "11", "0", "0", "0", "0", "38", "0",
                "7", "12", "3", "2", "18", "24"), rows.get(1).subList(40, 55));

        trace.discard();
        trace.start(true);
        cpu(trace, 951, 5, 200, false, VfxFrameCapture.GPU_NONE, 0);
        trace.recordGeometry(951, 5, geometry);
        assertEquals(40, csv(trace).get(1).size()); // Volume-only format remains fixed.
    }


    @Test
    void tickCaptureSeparatesUnfencedZeroOneAndMultipleCompleteTickIntervals() throws Exception {
        var trace = new VfxFrameCapture(5);
        var sample = new VfxTickFrameSample();
        trace.start(false, false, true);
        assertTrue(trace.isRecordingTicks());

        sample.beginTick(5);
        sample.notePlayback(4);
        sample.endTick(15);
        cpu(trace, 100, 1, 20, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 100, 1); // Ignore the first, unfenced interval.

        cpu(trace, 101, 1, 30, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 101, 1); // This is a measured zero, not a blank.

        sample.beginTick(35);
        sample.notePlayback(5);
        sample.endTick(45);
        cpu(trace, 102, 1, 50, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 102, 1);

        sample.beginTick(55);
        sample.notePlayback(3);
        sample.endTick(60);
        sample.beginTick(70);
        sample.notePlayback(7);
        sample.notePlayback(2);
        sample.endTick(85);
        cpu(trace, 103, 1, 90, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 103, 1);

        sample.beginTick(93);
        sample.endTick(99);
        cpu(trace, 104, 1, 105, false, VfxFrameCapture.GPU_NONE, 0);
        assertFalse(trace.isRecordingTicks());
        sample.finishInterval(trace, 104, 1); // The final row is still writable.
        var rows = csv(trace);
        assertEquals(List.of("client_tick_count", "client_tick_elapsed_ns", "vfx_playback_tick_ns"),
                rows.getFirst().subList(28, 31));
        assertEquals(List.of("", "", ""), rows.get(1).subList(28, 31));
        assertEquals(List.of("0", "0", "0"), rows.get(2).subList(28, 31));
        assertEquals(List.of("1", "10", "5"), rows.get(3).subList(28, 31));
        assertEquals(List.of("2", "20", "12"), rows.get(4).subList(28, 31));
        assertEquals(List.of("1", "6", "0"), rows.get(5).subList(28, 31));

        trace.discard();
        trace.start();
        cpu(trace, 105, 1, 150, false, VfxFrameCapture.GPU_NONE, 0);
        assertEquals(28, csv(trace).getFirst().size());
    }

    @Test
    void incompleteAndResetTickIntervalsStayBlankAndRecover() throws Exception {
        var trace = new VfxFrameCapture(5);
        var sample = new VfxTickFrameSample();
        trace.start(false, false, true);
        cpu(trace, 100, 1, 20, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 100, 1);

        sample.endTick(25); // Orphaned Post.
        cpu(trace, 101, 1, 30, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 101, 1);

        sample.beginTick(32); // Orphaned Pre.
        sample.notePlayback(3);
        cpu(trace, 102, 1, 40, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 102, 1);

        sample.reset();
        sample.beginTick(45);
        sample.endTick(49);
        cpu(trace, 103, 2, 50, false, VfxFrameCapture.GPU_NONE, 0);
        sample.finishInterval(trace, 103, 2);

        sample.beginTick(55);
        sample.endTick(60);
        cpu(trace, 104, 2, 65, false, VfxFrameCapture.GPU_NONE, 0);
        trace.recordTimingDetail(104, 1, 99, 99, 99); // Wrong epoch must not write this row.
        assertEquals(List.of("", "", ""), csv(trace).get(5).subList(28, 31));
        sample.finishInterval(trace, 104, 2);

        var rows = csv(trace);
        for (int row = 1; row <= 4; row++) {
            assertEquals(List.of("", "", ""), rows.get(row).subList(28, 31));
        }
        assertEquals(List.of("1", "5", "0"), rows.get(5).subList(28, 31));
    }
}
