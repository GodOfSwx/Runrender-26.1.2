package dev.runrender.runtime.client;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.runtime.network.EnginePayloads;

/** Client-side snapshot of active skill, slot index, charge gauge, cooldown, energy, and control locks synced from the server. */
public final class EngineClientState {
    private static EnginePayloads.HudSync current = defaultSync();
    private static EnginePayloads.DockSync dock = emptyDock();
    private static java.util.List<EnginePayloads.SkillOption> catalog = java.util.List.of();
    private static boolean hasSync;
    private static String feedbackKey = "";
    private static long feedbackExpiresAtMs;
    private static EnginePayloads.CombatToast activeToast;
    private static long toastExpiresAtMs;
    private static final java.util.Map<String, Long> passiveFlashUntilMs = new java.util.HashMap<>();
    private static AimPreviewSpec preview;
    private static int lockedEntityId = -1;
    private static boolean alwaysPreview;
    private static int activeLockMask;
    private static int localLockRemainingTicks;
    private static long localLockExpiresMs;
    private static long lastLockExpiresServerTick;
    private static long lastClearedLockServerTick;

    private EngineClientState() {}

    public static void applySync(EnginePayloads.HudSync msg) {
        if (msg == null) return;
        EnginePayloads.HudSync prev = current;
        current = msg;
        hasSync = true;
        if (!msg.feedbackKey().isEmpty()) {
            feedbackKey = msg.feedbackKey();
            feedbackExpiresAtMs = System.currentTimeMillis() + 1_600L;
        }
        boolean wasServerHeld = prev != null && (prev.charging() || prev.channeling());
        boolean serverHeldNow = msg.charging() || msg.channeling();
        if (!serverHeldNow && (wasServerHeld || !msg.feedbackKey().isEmpty())) {
            EngineClientInput.onServerHoldEnded();
        }
        if (msg.controlLockMask() == 0 || msg.controlLockDurationTicks() <= 0 || msg.controlLockExpiresServerTick() <= 0L) {
            clearControlLock(false);
        } else if (msg.controlLockExpiresServerTick() != lastClearedLockServerTick
                && (msg.controlLockExpiresServerTick() != lastLockExpiresServerTick || msg.controlLockMask() != activeLockMask)) {
            activeLockMask = msg.controlLockMask();
            localLockRemainingTicks = msg.controlLockDurationTicks();
            localLockExpiresMs = System.currentTimeMillis() + msg.controlLockDurationTicks() * 50L + 150L;
            lastLockExpiresServerTick = msg.controlLockExpiresServerTick();
        }
    }

    static void tickClientState(long levelGameTime) {
        if (activeLockMask == 0) return;
        if (localLockRemainingTicks > 0) {
            localLockRemainingTicks--;
        }
        boolean expiredByTicks = localLockRemainingTicks <= 0;
        boolean expiredByClock = System.currentTimeMillis() >= localLockExpiresMs;
        boolean expiredByServerTick = lastLockExpiresServerTick > 0L && levelGameTime >= lastLockExpiresServerTick;
        if (expiredByTicks || expiredByClock || expiredByServerTick) {
            clearControlLock(true);
        }
    }

    public static boolean isMoveLocked() {
        return hasValidLock() && (activeLockMask & CastPhaseSpec.LOCK_MOVE_BIT) != 0;
    }

    public static boolean isAimLocked() {
        return hasValidLock() && (activeLockMask & CastPhaseSpec.LOCK_AIM_BIT) != 0;
    }

    public static boolean isCastLocked() {
        return hasValidLock() && (activeLockMask & CastPhaseSpec.LOCK_CAST_BIT) != 0;
    }

    private static boolean hasValidLock() {
        return activeLockMask != 0 && localLockRemainingTicks > 0 && System.currentTimeMillis() < localLockExpiresMs;
    }

    static void clearControlLock() {
        clearControlLock(false);
    }

    private static void clearControlLock(boolean rememberExpiry) {
        if (rememberExpiry && lastLockExpiresServerTick > 0L) {
            lastClearedLockServerTick = lastLockExpiresServerTick;
        } else if (!rememberExpiry) {
            lastClearedLockServerTick = 0L;
        }
        activeLockMask = 0;
        localLockRemainingTicks = 0;
        localLockExpiresMs = 0L;
        lastLockExpiresServerTick = 0L;
    }

    static boolean shouldSendReleaseOnKeyUp() {
        if (current.charging() || current.channeling()) return true;
        String activeId = current.activeSkillId();
        if (activeId.isEmpty()) return false;
        for (int i = 0; i < catalog.size(); i++) {
            var opt = catalog.get(i);
            if (activeId.equals(opt.skillId())) {
                return opt.requiresHoldAction();
            }
        }
        return false;
    }

    public static EnginePayloads.HudSync current() {
        return current;
    }

    public static void applyDock(EnginePayloads.DockSync msg) {
        if (msg == null) return;
        dock = msg;
        hasSync = true;
    }

    public static EnginePayloads.DockSync dock() {
        return dock;
    }

    public static void applyCombatToast(EnginePayloads.CombatToast msg) {
        if (msg == null || msg.idOrKey().isEmpty()) return;
        ClientScreenJuice.onCombatToast(msg);
        long nowMs = System.currentTimeMillis();
        if (msg.kind() == EnginePayloads.TOAST_PASSIVE) {
            passiveFlashUntilMs.put(msg.idOrKey(), nowMs + 650L);
            // Don't overwrite a higher-priority reaction toast that just fired.
            if (activeToast != null && activeToast.kind() == EnginePayloads.TOAST_REACTION
                    && nowMs < toastExpiresAtMs) {
                return;
            }
        }
        activeToast = msg;
        toastExpiresAtMs = nowMs + 1_800L;
    }

    public static EnginePayloads.CombatToast activeToast() {
        if (activeToast == null) return null;
        if (System.currentTimeMillis() >= toastExpiresAtMs) {
            activeToast = null;
            return null;
        }
        return activeToast;
    }

    static float passiveFlashAlpha(String passiveId, long nowMs) {
        if (passiveId == null || passiveId.isEmpty()) return 0.0f;
        Long until = passiveFlashUntilMs.get(passiveId);
        if (until == null) return 0.0f;
        long rem = until - nowMs;
        if (rem <= 0L) {
            passiveFlashUntilMs.remove(passiveId);
            return 0.0f;
        }
        return Math.clamp(rem / 650.0f, 0.0f, 1.0f);
    }

    public static void applyCatalog(java.util.List<EnginePayloads.SkillOption> options) {
        catalog = options == null ? java.util.List.of() : java.util.List.copyOf(options);
    }

    public static java.util.List<EnginePayloads.SkillOption> catalog() {
        return catalog;
    }

    public static boolean hasSync() {
        return hasSync;
    }

    public static void applyPreview(AimPreviewSpec spec) {
        preview = spec;
    }

    static AimPreviewSpec activePreview() {
        return preview != null && preview.skillId().equals(current.activeSkillId()) ? preview : null;
    }

    public static void applyLock(int entityId) {
        lockedEntityId = entityId;
    }

    static int lockedEntityId() {
        return lockedEntityId;
    }

    static boolean alwaysPreview() {
        return alwaysPreview;
    }

    static void setAlwaysPreview(boolean value) {
        alwaysPreview = value;
    }

    public static String activeFeedbackKey() {
        return System.currentTimeMillis() < feedbackExpiresAtMs ? feedbackKey : "";
    }

    public static void clear() {
        hasSync = false;
        catalog = java.util.List.of();
        feedbackKey = "";
        feedbackExpiresAtMs = 0L;
        activeToast = null;
        toastExpiresAtMs = 0L;
        passiveFlashUntilMs.clear();
        current = defaultSync();
        dock = emptyDock();
        preview = null;
        lockedEntityId = -1;
        TargetLockController.clearSoftTarget();
        alwaysPreview = false;
        clearControlLock();
    }

    private static EnginePayloads.DockSync emptyDock() {
        return new EnginePayloads.DockSync(java.util.List.of(), 0, 0, 0, java.util.List.of(), 0);
    }

    private static EnginePayloads.HudSync defaultSync() {
        return new EnginePayloads.HudSync("", "", 0, 0, 0, 0, 0, false, 100.0, 100.0, "", 0, 0);
    }
}
