package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.model.*;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ArcLengthBezierZeroAllocationTest {
    @Test
    void samplingCompiledPathDoesNotAllocate() {
        var management = ManagementFactory.getThreadMXBean();
        assumeTrue(management instanceof ThreadMXBean);
        var meter = (ThreadMXBean) management;
        assumeTrue(meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);

        var curve = new PathSpec.Bezier(CoordSpace.LOCAL, List.of(new PathSpec.BezierSegment(
                Vec3.ZERO, new Vec3(0, 3, 0), new Vec3(7, 3, 0), new Vec3(8, 0, 0))));
        var distancePath = new ArcLengthBezier(curve);
        var xyz = new double[3];
        var orientation = new double[9];
        for (int i = 0; i < 5_000; i++) distancePath.sampleInto((i % 257) / 256., xyz, orientation);

        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++) distancePath.sampleInto((i % 257) / 256., xyz, orientation);
        long bytes = meter.getCurrentThreadAllocatedBytes() - start;
        assertEquals(0L, bytes);
    }
}
