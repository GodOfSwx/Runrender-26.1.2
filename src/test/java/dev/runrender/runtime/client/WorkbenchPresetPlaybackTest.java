package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchPresetPlaybackTest {
    @Test
    void switchingSlotKeepsFixedPlacementTransformAndCursor() {
        var def = VdfJsonReader.load(WorkbenchParamPresetsTest.SOURCE);
        var id = Identifier.parse("test:ab");
        var original = new VfxPlayback(41, id, def, "view", true, -1, false, new Vec3(8, 1, -5),
                VfxPlayback.Placement.fromYawPitch(37, 0), Map.of());
        original.setPositionOffset(2, 3, 4);
        original.setYawOffsetDeg(17);
        original.tick(null);
        original.setPaused(true);
        var slots = new WorkbenchParamPresets<Identifier>();
        slots.save(id, WorkbenchParamPresets.Slot.B, def, Map.of("size", 3.0));
        var updated = original.reloadedPreview(def.withBoundParameters(slots.overrides(id, WorkbenchParamPresets.Slot.B, def)));
        assertNotNull(updated);
        assertEquals(original.id(), updated.id());
        assertEquals(original.editingAnchor(), updated.editingAnchor());
        assertEquals(original.worldAnchorPosition(), updated.worldAnchorPosition());
        assertEquals(original.yawOffsetDeg(), updated.yawOffsetDeg());
        assertEquals(original.phaseTime(), updated.phaseTime(), 1e-7);
        assertTrue(updated.isPaused());
        assertTrue(updated.isLooping());
        assertTrue(updated.isPhaseLocked());
        assertEquals(3.0, updated.paramValue("size"));
    }
}
