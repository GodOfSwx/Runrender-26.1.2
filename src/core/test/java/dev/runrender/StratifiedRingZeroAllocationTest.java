package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.simulation.ParticleSimulator;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class StratifiedRingZeroAllocationTest {
    @Test
    void repeatedBurstsDoNotAllocateAfterWarmup() {
        var bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean instanceof ThreadMXBean);
        var meter = (ThreadMXBean) bean;
        assumeTrue(meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var e = StratifiedRingTest.element("RING_STRATIFIED", 64, 99);
        var sim = new ParticleSimulator(32, 2);
        for (int i = 0; i < 200; i++) burst(sim, e, i);
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) burst(sim, e, i);
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
    }

    private static void burst(ParticleSimulator sim, dev.runrender.model.SkillDefinition.ElementSpec e, int phase) {
        // Keep the previous burst alive: measure contention as well as overflow.
        sim.beginTick(phase, 0);
        sim.emitForElement(0, phase, e.emitter(), e.material(), 0, 0, 0, 1, 1, 1, 1, 1, 0, 0, SpaceTransform.IDENTITY);
    }
}
