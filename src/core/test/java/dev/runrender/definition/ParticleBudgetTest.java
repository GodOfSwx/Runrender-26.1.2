package dev.runrender.definition;

import dev.runrender.model.EmitterSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;
import dev.runrender.model.VdfLimits;
import dev.runrender.simulation.ParticleSimulator;
import dev.runrender.simulation.SkillSimulator;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleBudgetTest {
    private static String emitter(String id, String burst, int capacity, int points) {
        return """
                {"id":"%s","duration":1,"emit":{"burst":%s,"motion":{"shape":"RING_STRATIFIED"},
                 "particle":{"lifetime":1,"capacity":%d,"trail":{"maxPoints":%d}}}}
                """.formatted(id, burst, capacity, points);
    }

    private static SkillDefinition load(String first, String second) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:pool","phases":{
                    "a":{"duration":1,"elements":[%s]},
                    "b":{"duration":1,"elements":[%s]}}}
                """.formatted(first, second));
    }

    @Test
    void phaseLimitsResetAndOversubscribedBurstsAreNotClamped() {
        var def = load(emitter("ring", "4096", 32, 16), emitter("other", "4096", 4096, 2));
        assertEquals(4096, def.phase("a").elements().getFirst().emitter().burst());
        assertEquals(new VdfLimits.ParticlePool(4096, 16), VdfLimits.particlePool(def.phases().values()));
        assertDoesNotThrow(() -> new SkillSimulator(def, SpaceTransform.IDENTITY));
    }

    @Test
    void rejectsOutOfRangeFieldsBeforeNarrowingWithFullPath() {
        String valid = emitter("ok", "1", 1, 2);
        for (String burst : new String[]{"-1", "4097", "2147483648", "1e40", "1.00000000000000001"}) {
            var ex = assertThrows(VdfException.class, () -> load(emitter("big", burst, 1, 2), valid));
            assertEquals("phases.a.elements[0].emit.burst", ex.path());
        }
        assertEquals("phases.a.elements[0].emit.particle.capacity",
                assertThrows(VdfException.class, () -> load(emitter("big", "1", 4097, 2), valid)).path());
        assertEquals("phases.a.elements[0].emit.particle.trail.maxPoints",
                assertThrows(VdfException.class, () -> load(emitter("big", "1", 1, 257), valid)).path());
    }

    @Test
    void checksSumsRatherThanIndividualEmittersOnly() {
        String first = emitter("one", "1", 1, 2);
        String extraBurst = first + "," + emitter("two", "4096", 1, 2);
        String extraCapacity = first + "," + emitter("two", "1", 4096, 2);
        assertTrue(assertThrows(VdfException.class, () -> load(first, extraBurst))
                .getMessage().contains("Total burst"));
        assertTrue(assertThrows(VdfException.class, () -> load(first, extraCapacity))
                .getMessage().contains("Total particle capacity"));
    }

    @Test
    void sharedTrailStorageUsesMaximaEvenFromDifferentPhases() {
        String deepTrail = emitter("deep", "1", 1, 256);
        String widePool = emitter("wide", "1", 257, 2);
        assertDoesNotThrow(() -> load(deepTrail, emitter("exact", "1", 256, 2)));
        assertEquals("phases", assertThrows(VdfException.class, () -> load(deepTrail, widePool)).path());
        assertThrows(VdfException.class, () -> load(widePool, deepTrail));
    }

    @Test
    void directConstructionCannotBypassPoolOrTrailBounds() {
        assertThrows(VdfException.class, () -> new ParticleSimulator(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertThrows(VdfException.class, () -> new ParticleSimulator(4096, 17));
        assertThrows(VdfException.class, () -> new ParticleSimulator(32, 257));
        assertThrows(VdfException.class, () -> new EmitterSpec.ParticleTrail(1, 0.1, 257, null, null));
        assertThrows(VdfException.class, () -> new EmitterSpec.Spec(4097, null, null, null, null,
                null, null, 0, 0, 32, 1, null, null, null, null, null));
    }
}
