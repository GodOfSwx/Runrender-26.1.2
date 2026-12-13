package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VdfException;
import dev.runrender.playback.SkillSession;
import dev.runrender.simulation.RibbonSimulator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RibbonLimitsTest {
    @Test
    void autoRibbonAcceptsIndividualBoundaryAndRejectsOversizeBeforePlayback() {
        assertDoesNotThrow(() -> VdfJsonReader.load(effect("8192", "")));
        assertDoesNotThrow(() -> VdfJsonReader.load(effect("8.192e3", "")));
        for (String invalid : new String[]{"8193", "8192.5", "4294967360"}) {
            var error = assertThrows(VdfException.class, () -> VdfJsonReader.load(effect(invalid, "")));
            assertTrue(error.getMessage().contains("maxPoints"), error.getMessage());
        }
    }

    @Test
    void poolUsesAllPhaseSlotsAndLargestWidthWithoutChangingStyledLimit() {
        // Five ribbon elements across the two phases are allocated ten slots, all sized to the widest.
        assertDoesNotThrow(() -> VdfJsonReader.load(effect("6553", laterPhase(4))));
        var error = assertThrows(VdfException.class, () -> VdfJsonReader.load(effect("6554", laterPhase(4))));
        assertTrue(error.getMessage().contains("65536"), error.getMessage());
        assertDoesNotThrow(() -> VdfJsonReader.load(effect("128", "").replace(
                "\"ribbon\":{", "\"ribbon\":{\"style\":\"FLOW\",\"facing\":\"TUBE\",")));
        assertThrows(VdfException.class, () -> VdfJsonReader.load(effect("129", "").replace(
                "\"ribbon\":{", "\"ribbon\":{\"style\":\"FLOW\",\"facing\":\"TUBE\",")));
    }

    @Test
    void sharedPoolGuardAlsoAppliesToDirectSimulatorConstruction() {
        assertDoesNotThrow(() -> SkillSession.create(VdfJsonReader.load(effect("8192", ""))));
        var error = assertThrows(VdfException.class, () -> new RibbonSimulator(10, 6554));
        assertTrue(error.getMessage().contains("10 x 6554"), error.getMessage());
    }

    private static String effect(String max, String morePhases) {
        return """
                {"vdf_version":2,"id":"test:ribbon_slots","phases":{
                  "start":{"duration":1,"elements":[{"id":"wide","ribbon":{"maxPoints":%s}}]}%s
                }}
                """.formatted(max, morePhases);
    }

    private static String laterPhase(int ribbons) {
        var elements = new ArrayList<String>();
        for (int i = 0; i < ribbons; i++) elements.add("""
                {"id":"narrow%d","ribbon":{"maxPoints":32}}
                """.formatted(i));
        return ",\"later\":{\"duration\":1,\"elements\":[" + String.join(",", elements) + "]}";
    }
}
