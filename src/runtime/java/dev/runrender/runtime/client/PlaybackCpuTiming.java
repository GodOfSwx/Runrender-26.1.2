package dev.runrender.runtime.client;

import java.util.Arrays;

/** Diagnostic: sums CPU durations over active playbacks in each frame; no per-frame allocation. */
final class PlaybackCpuTiming {
    private final long[] interpolation;
    private final long[] geometry;
    private final long[] scratch;
    private int cursor;
    private int count;
    private int calls;
    private long currentInterpolation;
    private long currentGeometry;
    private long maxInterpolation;
    private long maxGeometry;

    PlaybackCpuTiming(int window) {
        if (window < 1) throw new IllegalArgumentException("window must be positive");
        interpolation = new long[window];
        geometry = new long[window];
        scratch = new long[window];
    }

    void recordPlayback(long interpolationNs, long geometryNs) {
        currentInterpolation += Math.max(0L, interpolationNs);
        currentGeometry += Math.max(0L, geometryNs);
        calls++;
    }

    void finishFrame() {
        if (calls == 0) return;
        interpolation[cursor] = currentInterpolation;
        geometry[cursor] = currentGeometry;
        cursor = (cursor + 1) % interpolation.length;
        if (count < interpolation.length) count++;
        maxInterpolation = Math.max(maxInterpolation, currentInterpolation);
        maxGeometry = Math.max(maxGeometry, currentGeometry);
        currentInterpolation = currentGeometry = 0L;
        calls = 0;
    }

    void reset() {
        cursor = count = calls = 0;
        currentInterpolation = currentGeometry = maxInterpolation = maxGeometry = 0L;
    }

    int currentCalls() { return calls; }
    long currentInterpolation() { return currentInterpolation; }
    long currentGeometry() { return currentGeometry; }
    int sampleCount() { return count; }
    long interpolationP95() { return p95(interpolation); }
    long geometryP95() { return p95(geometry); }
    long interpolationMax() { return maxInterpolation; }
    long geometryMax() { return maxGeometry; }

    private long p95(long[] history) {
        if (count == 0) return 0L;
        System.arraycopy(history, 0, scratch, 0, count);
        Arrays.sort(scratch, 0, count);
        return scratch[(int) Math.ceil(count * 0.95) - 1];
    }
}
