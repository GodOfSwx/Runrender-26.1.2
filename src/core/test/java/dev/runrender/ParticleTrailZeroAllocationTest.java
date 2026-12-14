package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ParticleTrailZeroAllocationTest {
    @Test
    void timedRingAndCapturedSubframesAllocateNothingAfterWarmup() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = ParticleTrailSamplingTest.vortex(8, .01, 1.5, .5);
        var copy = RenderSnapshot.createDefault();
        var out = RenderSnapshot.createDefault();
        for (int i = 0; i < 24; i++) {
            session.tick(.05 / 6);
            copy.copyFrom(session.currentSnapshot());
            session.sampleBetween(session.previousSnapshot(), copy, .4, out);
        }
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 80; i++) {
            session.tick(.05 / 6);
            copy.copyFrom(session.currentSnapshot());
            session.sampleBetween(session.previousSnapshot(), copy, .4, out);
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(8, out.trails().pointCount());
    }

    @Test
    void sharedTrailCacheAndWrappedExportAllocateNothingAfterWarmup() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var pool = ParticleTrailPoolTest.groupedTrails();
        var snapshot = RenderSnapshot.createDefault();
        for (int i = 0; i < 24; i++) {
            pool.beginTick(2, 1.0 / 120);
            pool.exportTo(snapshot.particles(), snapshot.trails());
        }
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 80; i++) {
            pool.beginTick(2, i % 3 == 0 ? 1.0 / 512 : 1.0 / 120);
            pool.exportTo(snapshot.particles(), snapshot.trails());
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(4 * 18, snapshot.trails().pointCount());
    }
}
