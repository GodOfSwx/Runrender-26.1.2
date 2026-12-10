package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VdfException;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MeshDissolveTest {
    @Test
    void existingAssetsAndConstantZeroKeepLegacyPath() {
        var noOption = mesh("\"resource\":\"sample:crystal.obj\"");
        var explicitZero = mesh("\"shape\":\"CUBE\",\"dissolveOverLife\":0");
        assertFalse(noOption.hasDissolve());
        assertFalse(explicitZero.hasDissolve());
        assertEquals(0.0, noOption.dissolveOverLife().sample(0.7));
        assertEquals(0.08, noOption.dissolveEdgeWidth());
        assertEquals(3.0, noOption.dissolveScale());
    }

    @Test
    void validatesRangesIncludingNarrowKeyframeNotRepresentedInLut() {
        assertThrows(VdfException.class, () -> mesh("\"shape\":\"CUBE\",\"dissolveOverLife\":1.01"));
        assertThrows(VdfException.class, () -> mesh(
                "\"shape\":\"CUBE\",\"dissolveOverLife\":[[0,0],[0.001,-0.2],[0.002,0],[1,0]]"));
        assertThrows(VdfException.class, () -> mesh("\"shape\":\"CUBE\",\"dissolveEdgeColor\":[0,0,1.2]"));
        assertThrows(VdfException.class, () -> mesh("\"shape\":\"CUBE\",\"dissolveEdgeWidth\":-0.01"));
        assertThrows(VdfException.class, () -> mesh("\"shape\":\"CUBE\",\"dissolveScale\":0"));
    }

    @Test
    void samplesElementAgeAtSubTicksWithStablePerDrawStyleThroughSnapshotCopies() {
        var session = SkillSession.create(VdfJsonReader.load(definition("""
                "shape":"CUBE","dissolveOverLife":[[0,1],[1,0]],"dissolveScale":5.2,
                "dissolveEdgeWidth":0.14,"dissolveEdgeColor":[0.24,0.63,1]
                """)));
        session.start();
        session.tick(0.20);
        session.tick(0.40);
        var sample = RenderSnapshot.createDefault();
        session.sample(0.5, sample);
        var frame = sample.elements();
        assertEquals(0.60f, frame.meshDissolve(0), 1e-6f);
        assertEquals(5.2, frame.meshDissolveSpec(0).dissolveScale());
        assertEquals(0.14, frame.meshDissolveSpec(0).dissolveEdgeWidth());
        assertEquals(0.63, frame.meshDissolveSpec(0).dissolveEdgeColor().y());
        var copied = RenderSnapshot.createDefault();
        copied.copyFrom(sample);
        assertSame(frame.meshDissolveSpec(0), copied.elements().meshDissolveSpec(0));
        assertEquals(frame.meshDissolve(0), copied.elements().meshDissolve(0));

        session.tick(0.60); // new phase reuses element slot 0, but its mesh has no dissolve
        session.sample(0.5, sample);
        assertNull(sample.elements().meshDissolveSpec(0));
        assertEquals(0.0f, sample.elements().meshDissolve(0));
    }

    private static VisualSpec.Mesh mesh(String options) {
        return (VisualSpec.Mesh) VdfJsonReader.load(definition(options)).phases().get("show").elements().getFirst().visual();
    }

    private static String definition(String options) {
        return """
                {
                  "vdf_version":2,"id":"test:dissolve","initial_phase":"show",
                  "phases":{
                    "show":{"duration":1,"elements":[{"id":"mesh","duration":1,"mesh":{%s}}],
                            "transitions":[{"on":"COMPLETE","to":"legacy"}]},
                    "legacy":{"duration":1,"elements":[{"id":"mesh","duration":1,"mesh":{"shape":"CUBE"}}]}
                  }
                }
                """.formatted(options);
    }
}
