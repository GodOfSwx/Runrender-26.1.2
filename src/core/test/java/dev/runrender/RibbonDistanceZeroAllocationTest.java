package dev.runrender;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class RibbonDistanceZeroAllocationTest {
    @Test
    void multipleCrossingsAndFullRingInterpolationAllocateNothingAfterWarmup() {
        var bean = ManagementFactory.getThreadMXBean();
        Assumptions.assumeTrue(bean instanceof ThreadMXBean);
        var heap = (ThreadMXBean) bean;
        Assumptions.assumeTrue(heap.isThreadAllocatedMemorySupported());
        if (!heap.isThreadAllocatedMemoryEnabled()) heap.setThreadAllocatedMemoryEnabled(true);
        var session = RibbonDistanceTest.line(8, ",\"sampling\":\"DISTANCE\"");
        var out = session.newRenderSnapshot();
        for (int i = 0; i < 100; i++) {
            session.tick(RibbonDistanceTest.STEP);
            session.sample(0.5, out);
        }
        long tid = Thread.currentThread().threadId();
        long start = heap.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 200; i++) {
            session.tick(RibbonDistanceTest.STEP);
            session.sample(0.5, out);
        }
        long bytes = heap.getThreadAllocatedBytes(tid) - start;
        assertEquals(8, out.ribbons().pointCount());
        assertEquals(299.5, out.ribbons().x(7), 1e-8);
        assertEquals(0, bytes);
    }
}
