package dev.runrender.runtime.client;

/** Render-thread accumulator for complete ClientTickEvent pairs in a Post-to-Post interval. */
final class VfxTickFrameSample {
    private boolean fenced, inTick, incomplete;
    private long startNs, tickNs, playbackNs, pendingPlaybackNs;
    private int count;

    void reset() {
        fenced = false;
        clear();
    }

    void beginTick(long now) {
        if (inTick) incomplete = true;
        inTick = true;
        startNs = now;
        pendingPlaybackNs = 0L;
    }

    void notePlayback(long ns) {
        if (inTick) pendingPlaybackNs += ns;
    }

    void endTick(long now) {
        if (!inTick) {
            incomplete = true;
            return;
        }
        count++;
        tickNs += now - startNs;
        playbackNs += pendingPlaybackNs;
        inTick = false;
    }

    void finishInterval(VfxFrameCapture capture, long seq, long epoch) {
        boolean complete = fenced && !incomplete && !inTick;
        if (complete) {
            capture.recordTimingDetail(seq, epoch, count, tickNs, playbackNs);
        }
        fenced = true;
        clear();
    }

    private void clear() {
        inTick = incomplete = false;
        tickNs = playbackNs = pendingPlaybackNs = 0L;
        count = 0;
    }
}
