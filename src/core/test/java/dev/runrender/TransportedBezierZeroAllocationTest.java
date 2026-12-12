package dev.runrender;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TransportedBezierZeroAllocationTest {
    @Test
    void distanceBasedTransportSamplesDoNotAllocate() {
        var bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean instanceof ThreadMXBean);
        var meter = (ThreadMXBean) bean;
        assumeTrue(meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var path = TransportedBezierTest.load(TransportedBezierTest.TIGHT_TURN.formatted(
                ",\"parameterization\":\"ARC_LENGTH\",\"orientationMode\":\"TRANSPORT\""));
        var corner = TransportedBezierTest.corner("ARC_LENGTH", "TRANSPORT", 62)
                .phase("show").elements().getFirst().path();
        var pos = new double[3];
        var basis = new double[9];
        double before = Math.nextDown(0.5), after = Math.nextUp(0.5);
        for (int i = 0; i < 5_000; i++) {
            path.sampleInto(0.51599 + (i % 257) * 5e-8, pos, basis);
            corner.sampleInto(i % 3 == 0 ? before : i % 3 == 1 ? 0.5 : after, pos, basis);
        }
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++) {
            path.sampleInto(0.51599 + (i % 257) * 5e-8, pos, basis);
            corner.sampleInto(i % 3 == 0 ? before : i % 3 == 1 ? 0.5 : after, pos, basis);
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
    }
}
