package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class PlaybackCpuTimingTest {
    @Test
    void sumsPlaybacksPerFrameAndIgnoresEmptyFrames() {
        var stats = new PlaybackCpuTiming(4);
        stats.finishFrame();
        assertEquals(0, stats.sampleCount());
        stats.recordPlayback(100, 400);
        stats.recordPlayback(70, 250);
        stats.finishFrame();
        stats.finishFrame();
        assertEquals(1, stats.sampleCount());
        assertEquals(170, stats.interpolationP95());
        assertEquals(650, stats.geometryP95());
    }

    @Test
    void p95RollsButPeakStaysUntilReset() {
        var stats = new PlaybackCpuTiming(20);
        for (int i = 1; i <= 20; i++) {
            stats.recordPlayback(i * 10L, i * 100L);
            stats.finishFrame();
        }
        assertEquals(190, stats.interpolationP95());
        assertEquals(1900, stats.geometryP95());
        for (int i = 0; i < 20; i++) {
            stats.recordPlayback(2, 5);
            stats.finishFrame();
        }
        assertEquals(20, stats.sampleCount());
        assertEquals(2, stats.interpolationP95());
        assertEquals(5, stats.geometryP95());
        assertEquals(200, stats.interpolationMax());
        assertEquals(2000, stats.geometryMax());
        stats.recordPlayback(999, 999);
        stats.reset();
        stats.finishFrame();
        assertEquals(0, stats.sampleCount());
        assertEquals(0, stats.interpolationP95());
        assertEquals(0, stats.geometryP95());
        assertEquals(0, stats.interpolationMax());
        assertEquals(0, stats.geometryMax());
    }
}
