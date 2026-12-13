package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.ParticleSimulator;
import dev.runrender.simulation.SkillSimulator;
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

    @Test
    void saturatedRateOverwritesWholePoolWithoutAllocating() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:saturated","phases":{"p":{"duration":3,"elements":[{
                  "id":"e","duration":3,"emit":{"burst":4096,"rate":491520,
                  "particle":{"capacity":4096,"lifetime":2}}}]}}}
                """);
        var sim = new SkillSimulator(def, SpaceTransform.IDENTITY);
        var phase = def.phase("p");
        var out = RenderSnapshot.createDefault();
        var keys = new String[0];
        var values = new double[0];
        double dt = 1.0 / 120;
        for (int i = 0; i <= 4; i++) {
            sim.stepPhaseTick(phase, 1, i * dt, i * dt, i == 0 ? 0 : dt, keys, values, 0, out);
        }
        long start = meter.getCurrentThreadAllocatedBytes();
        for (int i = 5; i <= 12; i++) {
            sim.stepPhaseTick(phase, 1, i * dt, i * dt, dt, keys, values, 0, out);
        }
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - start);
        assertEquals(4096, out.particles().count());
        for (int i = 0; i < 4096; i++) {
            assertEquals(i, out.particles().poolIndex(i));
            assertEquals(13, out.particles().spawnEpoch(i));
        }
    }

    private static void burst(ParticleSimulator sim, dev.runrender.model.SkillDefinition.ElementSpec e, int phase) {
        // Keep the previous burst alive: measure contention as well as overflow.
        sim.beginTick(phase, 0);
        sim.emitForElement(0, phase, e.emitter(), e.material(), 0, 0, 0, 1, 1, 1, 1, 1, 0, 0, SpaceTransform.IDENTITY);
    }
}
