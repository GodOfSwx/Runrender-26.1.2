package dev.runrender.engine.rules;

import dev.runrender.engine.model.SkillSpec;

import java.util.*;

/**
 * Pure per-player skill charge holds. Cooldown and ammo recovery live in {@link SkillChargeTracker}.
 */
public final class ChargeSessionManager {
    public enum PressOutcome { STARTED, COOLDOWN, ALREADY_CHARGING }
    public enum ReleaseOutcome { READY, EARLY_TAP, COOLDOWN, DUPLICATE, NO_CHARGE }

    public record HeldCharge(UUID caster, String skillId, long pressTick, int correlationId, long vfxInstanceId) {}
    public record PressResult(boolean accepted, PressOutcome outcome, long remainingCooldownTicks) {}
    public record ReleaseResult(boolean accepted, ReleaseOutcome outcome, int heldTicks, double chargeRatio,
                                long vfxInstanceId, long remainingCooldownTicks, String skillId) {}

    private final Map<UUID, HeldCharge> activeHolds = new LinkedHashMap<>();

    public PressResult press(UUID caster, String skillId, SkillSpec spec, long vfxInstanceId,
                             long nowTick, int correlationId) {
        Objects.requireNonNull(caster, "caster");
        Objects.requireNonNull(spec, "spec");
        if (activeHolds.containsKey(caster)) {
            return new PressResult(false, PressOutcome.ALREADY_CHARGING, 0L);
        }
        activeHolds.put(caster, new HeldCharge(caster, skillId, nowTick, correlationId, vfxInstanceId));
        return new PressResult(true, PressOutcome.STARTED, 0L);
    }

    public ReleaseResult release(UUID caster, String skillId, SkillSpec spec, long nowTick, int correlationId) {
        Objects.requireNonNull(caster, "caster");
        Objects.requireNonNull(spec, "spec");
        HeldCharge held = activeHolds.get(caster);
        if (held == null) {
            return new ReleaseResult(false, ReleaseOutcome.NO_CHARGE, 0, 0.0, 0L, 0L, skillId);
        }
        if (held.correlationId() != correlationId || !held.skillId().equals(skillId)) {
            return new ReleaseResult(false, ReleaseOutcome.DUPLICATE, 0, 0.0, 0L, 0L, held.skillId());
        }
        activeHolds.remove(caster);
        int elapsed = (int) Math.max(0L, nowTick - held.pressTick());
        if (elapsed < spec.charge().minTicks()) {
            return new ReleaseResult(false, ReleaseOutcome.EARLY_TAP, elapsed, 0.0, held.vfxInstanceId(), 0L, skillId);
        }
        int clampedHeld = Math.min(spec.charge().maxTicks(), elapsed);
        double ratio = spec.charge().ratioForHeldTicks(clampedHeld);
        return new ReleaseResult(true, ReleaseOutcome.READY, clampedHeld, ratio, held.vfxInstanceId(), 0L, skillId);
    }

    public HeldCharge held(UUID caster) {
        return caster == null ? null : activeHolds.get(caster);
    }

    public Collection<HeldCharge> allHeld() {
        return List.copyOf(activeHolds.values());
    }

    public HeldCharge cancel(UUID caster, int correlationId) {
        HeldCharge held = activeHolds.get(caster);
        if (held == null || held.correlationId() != correlationId) return null;
        return activeHolds.remove(caster);
    }

    public HeldCharge forceClearHold(UUID caster) {
        return caster == null ? null : activeHolds.remove(caster);
    }

    public void clearAll() {
        activeHolds.clear();
    }
}
