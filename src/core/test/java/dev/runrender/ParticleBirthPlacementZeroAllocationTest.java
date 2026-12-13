package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ParticleBirthPlacementZeroAllocationTest {
    @Test
    void curvedPathAndAnimatedOffsetDoNotAllocatePerBirth() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:allocation","phases":{"p":{"duration":5,"elements":[{
                  "id":"e","duration":5,"offset":[{"time":"LIFE"},0,{"time":"EFFECT"}],
                  "path":{"kind":"BEZIER","parameterization":"ARC_LENGTH","segments":[
                    {"p0":[0,0,0],"p1":[2,0,0],"p2":[2,1,0],"p3":[0,1,0]}]},
                  "emit":{"rate":300,"ratePlacement":"BIRTH_TIME","particle":{"capacity":32,"lifetime":1}}}]}}}
                """));
        session.start();
        for (int i = 0; i < 100; i++) session.tick(1.0 / 120);
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) session.tick(1.0 / 120);
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(32, session.currentSnapshot().particles().count());
    }
}
