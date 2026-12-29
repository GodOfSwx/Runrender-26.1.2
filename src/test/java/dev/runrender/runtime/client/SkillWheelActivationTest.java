package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static dev.runrender.runtime.client.SkillWheelActivation.Action.*;
import static org.junit.jupiter.api.Assertions.*;

final class SkillWheelActivationTest {
    @Test
    void losingFocusDismissesWithoutSelectingThroughEitherReleasePath() {
        var polled = new SkillWheelActivation(true);
        assertEquals(DISMISS, polled.poll(false, false));
        assertFalse(polled.awaitingSelection());
        assertEquals(KEEP_OPEN, polled.poll(true, false), "refocus cannot revive a cancelled selection");

        var syntheticRelease = new SkillWheelActivation(true);
        assertEquals(DISMISS, syntheticRelease.release(false));
        assertFalse(syntheticRelease.awaitingSelection());
        assertEquals(KEEP_OPEN, syntheticRelease.release(true), "a later release is also harmless");
    }

    @Test
    void focusedKeyboardAndMouseReleasesAndThePollFallbackCommitAtMostOnce() {
        var event = new SkillWheelActivation(true);
        assertEquals(SELECT_ON_RELEASE, event.release(true));
        assertEquals(KEEP_OPEN, event.release(true));

        var polled = new SkillWheelActivation(true);
        assertEquals(KEEP_OPEN, polled.poll(true, true));
        assertEquals(SELECT_ON_RELEASE, polled.poll(true, false));
        assertEquals(KEEP_OPEN, polled.release(true));
    }

    @Test
    void matchingReboundPressesAreConsumedUntilReleaseButOtherShortcutsPass() {
        var binding = EngineClientInput.CYCLE_SKILL_KEY;
        var originalKey = binding.getKey();
        try {
            for (int code : new int[]{GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_F, GLFW.GLFW_KEY_1}) {
                binding.setKey(InputConstants.Type.KEYSYM.getOrCreate(code));
                var event = new KeyEvent(code, 0, 0);
                var shortcut = new KeyEvent(code == GLFW.GLFW_KEY_TAB ? GLFW.GLFW_KEY_F : GLFW.GLFW_KEY_TAB, 0, 0);
                assertTrue(binding.matches(event));
                assertFalse(binding.matches(shortcut));

                var activation = new SkillWheelActivation(true);
                assertEquals(PASS, activation.press(binding.matches(shortcut)));
                assertEquals(KEEP_OPEN, activation.press(binding.matches(event)));
                assertTrue(activation.awaitingSelection());

                activation.cancelSelection(); // Tab/pin/page while continuing to hold the opening key.
                assertEquals(KEEP_OPEN, activation.press(binding.matches(event)));
                assertEquals(KEEP_OPEN, activation.release(true));
                assertEquals(DISMISS, activation.press(binding.matches(event)), "fresh press toggles the wheel closed");
            }
        } finally {
            binding.setKey(originalKey);
        }
    }
}
