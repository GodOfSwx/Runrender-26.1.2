package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ParticleRollZeroAllocationTest {
    @Test
    void velocityRollAndAlignmentDoNotAllocateOnCacheHitsOrReplacements() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:velocity_roll","phases":{"p":{"duration":5,"elements":[{
                  "id":"e","duration":5,"emit":{"burst":32,
                    "motion":{"vel":[1,1,0],"accel":[0,-2,0],"spinSpeed":-3.75},
                    "particle":{"capacity":32,"lifetime":5,"mesh":{"shape":"CONE","orientation":"VELOCITY"}}}}]}}}
                """));
        session.start();
        for (int i = 0; i < 100; i++) session.tick(1.0 / 120);
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) session.tick(1.0 / (120 + i));
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(32, session.currentSnapshot().particles().count());
    }
}
