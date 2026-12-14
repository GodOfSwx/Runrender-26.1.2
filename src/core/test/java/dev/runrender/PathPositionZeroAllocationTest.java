package dev.runrender;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class PathPositionZeroAllocationTest {
    @Test
    void positionOnlySamplingAllocatesNoScratchFrames() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var paths = PathPositionTest.paths();
        var pos = new double[3];
        for (int i = 0; i < 512; i++) {
            for (var path : paths) path.samplePositionInto((i % 257) / 256.0, pos);
        }
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 4096; i++) {
            for (var path : paths) path.samplePositionInto((i % 257) / 256.0, pos);
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
    }
}
