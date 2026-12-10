package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static dev.runrender.runtime.client.WorkbenchParamPresets.Slot.*;
import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchParamPresetsTest {
    static final String SOURCE = """
            {"vdf_version":2,"id":"test:ab","params":{
             "size":{"default":1,"min":0,"max":5},"rotation":{"default":0,"min":0,"max":5}},
             "phases":{"view":{"duration":3,"elements":[{"id":"face","duration":3,"plane":{"width":1,"height":1}}]}}}
            """;

    @Test
    void savesBothIndependentSnapshotsAndIsolatesAssets() {
        var slots = new WorkbenchParamPresets<String>();
        var def = VdfJsonReader.load(SOURCE);
        Map<String, Double> edits = new HashMap<>();
        edits.put("size", 2.0);
        slots.save("mod:first", A, def, edits);
        edits.put("rotation", 3.0);
        slots.save("mod:first", B, def, edits);
        edits.clear();
        assertEquals(Map.of("size", 2.0), slots.overrides("mod:first", A, def));
        assertEquals(Map.of("size", 2.0, "rotation", 3.0), slots.overrides("mod:first", B, def));
        assertFalse(slots.has("mod:second", A));
        slots.save("mod:second", A, def, Map.of());
        assertEquals(Map.of(), slots.overrides("mod:second", A, def));
        slots.save("mod:first", B, def, Map.of("size", 4.0));
        assertEquals(Map.of("size", 2.0), slots.overrides("mod:first", A, def));
        slots.clear();
        assertFalse(slots.has("mod:first", A));
        assertNull(slots.overrides("mod:second", A, def));
    }

    @Test
    void defaultsAreCapturedAsValuesAndIncompatibleReloadDoesNotDamageSlot() {
        var slots = new WorkbenchParamPresets<String>();
        var original = VdfJsonReader.load(SOURCE);
        slots.save("preview", A, original, Map.of("size", 4.0));
        var changedDefault = original.withBoundParameters(Map.of("rotation", 5.0));
        assertEquals(Map.of("size", 4.0, "rotation", 0.0), slots.overrides("preview", A, changedDefault));
        var narrowed = VdfJsonReader.load(SOURCE.replace("\"max\":5", "\"max\":3"));
        var renamed = VdfJsonReader.load(SOURCE.replace("\"rotation\"", "\"speed\""));
        assertNull(slots.overrides("preview", A, narrowed));
        assertNull(slots.overrides("preview", A, renamed));
        assertEquals(Map.of("size", 4.0), slots.overrides("preview", A, original));
    }

    @Test
    void switchingParametersRetainsPausedPhaseCursorInBothDirections() {
        var def = VdfJsonReader.load(SOURCE);
        var slots = new WorkbenchParamPresets<String>();
        slots.save("preview", A, def, Map.of("size", 1.0));
        slots.save("preview", B, def, Map.of("size", 3.0));
        var current = SkillSession.create(def);
        current.startAtPhase("view", true);
        current.setLoopIsolatedPhase(true);
        current.tick(0.75);
        current.setPaused(true);
        for (var slot : new WorkbenchParamPresets.Slot[]{B, A}) {
            SkillDefinition next = def.withBoundParameters(slots.overrides("preview", slot, def));
            var restored = SkillSession.create(next);
            assertTrue(restored.restorePreviewFrom(current, 1.0 / 120.0));
            assertEquals(slot == A ? 1.0 : 3.0, restored.param("size"));
            assertEquals(0.75, restored.phaseTime(), 1e-8);
            assertEquals("view", restored.currentPhaseId());
            assertTrue(restored.isPhaseLocked());
            assertEquals(SkillSession.State.PAUSED, restored.state());
            current = restored;
        }
    }
}
