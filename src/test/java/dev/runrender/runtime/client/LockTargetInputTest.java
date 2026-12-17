package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.InputConstants;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class LockTargetInputTest {
    @Test
    void explicitLockIsOptInAndDoesNotSurviveLogout() {
        assertEquals(InputConstants.UNKNOWN, EngineClientInput.LOCK_TARGET_KEY.getKey());
        EngineClientState.applyLock(42);
        assertEquals(42, EngineClientState.lockedEntityId());
        EngineClientInput.onLogout(null);
        assertEquals(-1, EngineClientState.lockedEntityId());
    }
}
