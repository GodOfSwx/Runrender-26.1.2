package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class MeshPathInterpolationZeroAllocationTest {
    @Test
    void subTickPathAndSnapshotsAllocateNothingAfterWarmup() {
        var bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean instanceof ThreadMXBean);
        var meter = (ThreadMXBean) bean;
        assumeTrue(meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = SkillSession.create(MeshPathInterpolationTest.corner(true, ""));
        var before = RenderSnapshot.createDefault();
        var after = RenderSnapshot.createDefault();
        var output = RenderSnapshot.createDefault();
        session.start();
        double step = MeshPathInterpolationTest.HALF_STEP;
        session.tick(1 - step);
        before.copyFrom(session.currentSnapshot());
        session.tick(2 * step);
        after.copyFrom(session.currentSnapshot());
        for (int i = 0; i < 2_000; i++) session.sampleBetween(before, after, (i % 7 + 1) / 8.0, output);
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 2_000; i++) session.sampleBetween(before, after, (i % 7 + 1) / 8.0, output);
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
    }
}
