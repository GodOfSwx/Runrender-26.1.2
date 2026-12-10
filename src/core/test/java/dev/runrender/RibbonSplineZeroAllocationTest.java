package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.RibbonSpline;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class RibbonSplineZeroAllocationTest {
    @Test
    void fullSlashScratchDoesNotAllocateAfterWarmup() {
        var bean = ManagementFactory.getThreadMXBean();
        Assumptions.assumeTrue(bean instanceof ThreadMXBean);
        var heap = (ThreadMXBean) bean;
        Assumptions.assumeTrue(heap.isThreadAllocatedMemorySupported());
        if (!heap.isThreadAllocatedMemoryEnabled()) heap.setThreadAllocatedMemoryEnabled(true);

        var source = new RibbonBuffer(1, 128);
        int strip = source.beginStrip(0, 0, 0, false, null, RibbonBuffer.FACING_SURFACE, 8, 0);
        source.configureSlash(strip, 4, 0.4f);
        for (int i = 0; i < 128; i++) {
            source.appendPoint(strip, 2 * Math.cos(0.02 * i), 0, 2 * Math.sin(0.02 * i), 0.5f,
                    1, 1, 1, 1, 0, 1, 0, 0.04f * i, i);
            source.setLastPointAge((127 - i) / 127f);
        }
        var spline = new RibbonSpline();
        for (int i = 0; i < 80; i++) spline.smooth(source, strip);
        long tid = Thread.currentThread().threadId();
        long start = heap.getThreadAllocatedBytes(tid);
        int count = 0;
        for (int i = 0; i < 200; i++) count += spline.smooth(source, strip).pointCount();
        long bytes = heap.getThreadAllocatedBytes(tid) - start;
        assertEquals(255 * 200, count);
        assertEquals(0, bytes);
    }
}
