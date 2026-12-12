package dev.runrender.runtime.client;

import dev.runrender.runtime.network.EnginePayloads;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class WheelInputTest {
    private static final String A = "test:instant";
    private static final String B = "test:hold";

    @BeforeEach
    void setup() {
        EngineClientState.clear();
        EngineClientState.applyCatalog(List.of(new EnginePayloads.SkillOption(A, "A", 1, 20, 1),
                new EnginePayloads.SkillOption(B, "B", 1, 20, 1, true)));
        hud(A, false, "");
    }

    @AfterEach
    void cleanup() {
        EngineClientInput.endPress(true);
        EngineClientState.clear();
    }

    private static void hud(String id, boolean charging, String feedback) {
        EngineClientState.applySync(new EnginePayloads.HudSync(id, id, 0, 20, 0, 0, 0, charging, 100, 100, feedback));
    }

    @Test
    void quickHoldReleaseUsesNewSkillBeforeHudArrives() {
        assertEquals(new EnginePayloads.SelectSkill(B), EngineClientState.wheelSelection(B));
        var press = EngineClientInput.beginPress();
        assertEquals(A, EngineClientState.current().activeSkillId(), "selection must not fabricate a HUD");
        assertEquals(B, press.skillId());
        assertNull(EngineClientInput.beginPress(), "holding cannot send another PRESS");
        hud(A, false, "old-feedback");
        assertEquals(new EnginePayloads.SkillInput(B, EnginePayloads.InputAction.RELEASE, press.correlationId()),
                EngineClientInput.endPress(false));
        assertNull(EngineClientInput.endPress(false));
    }

    @Test
    void priorHoldEndingDuringAcknowledgementDoesNotCancelNewPress() {
        hud(A, true, "");
        EngineClientState.wheelSelection(B);
        var press = EngineClientInput.beginPress();
        hud(B, false, "");
        assertEquals(new EnginePayloads.SkillInput(B, EnginePayloads.InputAction.CANCEL, press.correlationId()),
                EngineClientInput.endPress(true));
    }

    @Test
    void rapidRoundTripSelectionIgnoresStaleInitialHudAndDoesNotReleaseInstant() {
        EngineClientState.wheelSelection(B);
        EngineClientState.wheelSelection(A);
        hud(A, false, "");
        hud(B, true, "");
        assertEquals(A, EngineClientInput.beginPress().skillId());
        assertNull(EngineClientInput.endPress(false));
        hud(A, false, "");
        hud(B, false, "");
        assertEquals(B, EngineClientInput.beginPress().skillId(), "after acknowledgement follow the server");
    }

    @Test
    void repeatedSelectionDoesNotLeaveAnUnacknowledgedDuplicate() {
        EngineClientState.wheelSelection(B);
        EngineClientState.wheelSelection(B);
        hud(B, false, "");
        hud(A, false, "");
        assertEquals(A, EngineClientState.inputSkillId());
        EngineClientState.wheelSelection(B);
        for (int i = 0; i < 100; i++) EngineClientState.tickClientState(i);
        assertEquals(A, EngineClientState.inputSkillId(), "unacknowledged choice is bounded");
    }

    @Test
    void removedSelectionAndLogoutClearPendingIntent() {
        EngineClientState.wheelSelection(B);
        EngineClientState.applyCatalog(List.of(new EnginePayloads.SkillOption(A, "A", 1, 20, 1)));
        assertEquals(A, EngineClientInput.beginPress().skillId());
        EngineClientInput.endPress(false);
        setup();
        EngineClientState.wheelSelection(B);
        EngineClientState.clear();
        assertEquals("", EngineClientInput.beginPress().skillId());
    }
}
