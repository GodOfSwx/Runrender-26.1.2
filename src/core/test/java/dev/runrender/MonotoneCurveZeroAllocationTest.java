package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class MonotoneCurveZeroAllocationTest {
    @Test
    void cubicExpressionsAndParticleEnvelopesAllocateNothingDuringPlayback() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:alloc","phases":{"p":{"duration":4,"elements":[{
                  "id":"e","duration":4,
                  "offset":[{"curve":{"interpolation":"MONOTONE_CUBIC","keys":[[0,0],[0.5,1],[1,0]]}},0,0],
                  "emit":{"rate":120,"particle":{"capacity":32,"lifetime":1,
                    "sizeOverLife":{"interpolation":"MONOTONE_CUBIC","keys":[[0,1],[0.1,0.5],[1,0]]}}}}]}}}
                """));
        session.start();
        for (int i = 0; i < 100; i++) session.tick(1.0 / 120);
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) session.tick(1.0 / 120);
        assertEquals(0L, meter.getCurrentThreadAllocatedBytes() - before);
        assertEquals(32, session.currentSnapshot().particles().count());
    }
}
