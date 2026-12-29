package dev.runrender.runtime.client;

/** Tracks the opening press separately from whether releasing it is allowed to select. */
final class SkillWheelActivation {
    enum Action { PASS, KEEP_OPEN, DISMISS, SELECT_ON_RELEASE }

    private boolean keyDown;
    private boolean awaitingSelection;

    SkillWheelActivation(boolean keyCurrentlyHeld) {
        keyDown = awaitingSelection = keyCurrentlyHeld;
    }

    boolean keyDown() {
        return keyDown;
    }

    boolean awaitingSelection() {
        return awaitingSelection;
    }

    Action press(boolean matchesWheelBinding) {
        if (!matchesWheelBinding) return Action.PASS;
        if (keyDown) return Action.KEEP_OPEN; // Repeats must not fall through to shortcuts.
        keyDown = true;
        return Action.DISMISS; // A fresh press closes a wheel left open by a quick tap.
    }

    Action poll(boolean focused, boolean physicallyDown) {
        if (!focused) return release(false);
        return keyDown && !physicallyDown ? release(true) : Action.KEEP_OPEN;
    }

    Action release(boolean focused) {
        boolean select = keyDown && awaitingSelection;
        keyDown = false;
        awaitingSelection = false;
        if (!focused) return Action.DISMISS; // GLFW may synthesize a release on focus loss.
        return select ? Action.SELECT_ON_RELEASE : Action.KEEP_OPEN;
    }

    void cancelSelection() {
        awaitingSelection = false;
    }
}
