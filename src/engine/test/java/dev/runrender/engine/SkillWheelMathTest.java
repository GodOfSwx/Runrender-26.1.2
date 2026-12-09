package dev.runrender.engine;

import dev.runrender.engine.rules.SkillWheelMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class SkillWheelMathTest {
    @Test
    void sectorIndexMapsTwelveOClockClockwiseAndRespectsDeadzone() {
        assertEquals(-1, SkillWheelMath.sectorIndex(0.0, 0.0, 4, 18.0));
        assertEquals(-1, SkillWheelMath.sectorIndex(10.0, 10.0, 4, 18.0));
        assertEquals(-1, SkillWheelMath.sectorIndex(50.0, 0.0, 0, 18.0));

        // 4 sectors: 0=top (0,-50), 1=right (50,0), 2=bottom (0,50), 3=left (-50,0)
        assertEquals(0, SkillWheelMath.sectorIndex(0.0, -50.0, 4, 18.0));
        assertEquals(1, SkillWheelMath.sectorIndex(50.0, 0.0, 4, 18.0));
        assertEquals(2, SkillWheelMath.sectorIndex(0.0, 50.0, 4, 18.0));
        assertEquals(3, SkillWheelMath.sectorIndex(-50.0, 0.0, 4, 18.0));

        // Single skill fills entire outer ring outside deadzone
        assertEquals(0, SkillWheelMath.sectorIndex(-40.0, 30.0, 1, 18.0));

        // 8 sectors: slight left of top still snaps to 0; top-right (~45 deg) snaps to 1
        assertEquals(0, SkillWheelMath.sectorIndex(-5.0, -60.0, 8, 18.0));
        assertEquals(1, SkillWheelMath.sectorIndex(45.0, -45.0, 8, 18.0));
    }

    @Test
    void pressVsHoldReleasePolicyDistinguishesQuickTapFromHoldOrFlick() {
        long threshold = SkillWheelMath.DEFAULT_HOLD_THRESHOLD_MS;
        // Quick tap without moving outside deadzone keeps wheel toggled open
        assertFalse(SkillWheelMath.shouldCloseOnKeyRelease(60L, threshold, -1));
        // Long hold closes even if cursor remained in center deadzone
        assertTrue(SkillWheelMath.shouldCloseOnKeyRelease(threshold, threshold, -1));
        assertTrue(SkillWheelMath.shouldCloseOnKeyRelease(320L, threshold, 2));
        // Fast flick onto a slice closes and selects on key release
        assertTrue(SkillWheelMath.shouldCloseOnKeyRelease(90L, threshold, 1));
    }

    @Test
    void sectorCenterAnglesStartAtTopAndAdvanceClockwise() {
        assertEquals(-Math.PI * 0.5, SkillWheelMath.sectorCenterAngleRad(0, 4), 1e-9);
        assertEquals(0.0, SkillWheelMath.sectorCenterAngleRad(1, 4), 1e-9);
        assertEquals(Math.PI * 0.5, SkillWheelMath.sectorCenterAngleRad(2, 4), 1e-9);
        assertEquals(Math.PI, SkillWheelMath.sectorCenterAngleRad(3, 4), 1e-9);
    }
}
