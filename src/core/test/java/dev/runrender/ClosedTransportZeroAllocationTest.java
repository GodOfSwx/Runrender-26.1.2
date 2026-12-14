package dev.runrender;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ClosedTransportZeroAllocationTest {
    @Test
    void distanceRollAndExactEndpointsDoNotAllocateInEitherTimingMode() {
        var bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean instanceof ThreadMXBean);
        var meter = (ThreadMXBean) bean;
        assumeTrue(meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var parametric = ClosedTransportTest.closed("PARAMETRIC");
        var byDistance = ClosedTransportTest.closed("ARC_LENGTH");
        var position = new double[3];
        var basis = new double[9];
        for (int i = 0; i < 5000; i++) {
            parametric.sampleInto((i % 257) / 256.0, position, basis);
            byDistance.sampleInto((i % 257) / 256.0, position, basis);
        }
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++) {
            parametric.sampleInto((i % 257) / 256.0, position, basis);
            byDistance.sampleInto((i % 257) / 256.0, position, basis);
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
    }
}
