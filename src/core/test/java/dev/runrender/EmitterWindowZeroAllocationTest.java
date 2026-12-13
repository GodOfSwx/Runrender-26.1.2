package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class EmitterWindowZeroAllocationTest {
    @Test
    void repeatedlyCrossingAWholeWindowDoesNotAllocate() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:loop","phases":{"p":{"duration":0.05,"elements":[{
                  "id":"e","delay":0.010,"duration":0.005,"emit":{"burst":1,"rate":200,
                  "particle":{"lifetime":0.04}}}]}}}
                """));
        session.startAtPhase("p", true);
        session.setLoopIsolatedPhase(true);
        for (int i = 0; i < 100; i++) session.tick(.05);
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) session.tick(.05);
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(2, session.currentSnapshot().particles().count());
    }
}
