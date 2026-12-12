package dev.runrender.engine.rules;

import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.SkillSpec;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Pure per-player combo chain state tracker managing step progression, step pacing cooldowns,
 * and window expiry so full cooldowns/charges trigger only when a combo completes or times out.
 */
public final class ComboChainTracker {
    public record ActiveCombo(
            UUID casterUuid,
            String skillId,
            int nextStepIndex,
            long stepReadyTick,
            long windowExpiresTick
    ) {
        /** Shared by press resolution and HUD preview, including after a chain is shortened on reload. */
        public int nextStepFor(ComboChainSpec chain) {
            return chain.enabled() ? Math.clamp(nextStepIndex, 0, chain.stepCount() - 1) : 0;
        }
    }

    public record ExpiredCombo(UUID casterUuid, String skillId) {}

    public record StepResolution(
            boolean ready,
            int stepIndex,
            long remainingStepCooldownTicks,
            boolean startsNewChain
    ) {}

    private final Map<UUID, ActiveCombo> active = new HashMap<>();

    public StepResolution resolvePress(UUID casterUuid, SkillSpec spec, long nowTick) {
        Objects.requireNonNull(spec, "spec");
        if (casterUuid == null || !spec.comboChain().enabled()) {
            return new StepResolution(true, 0, 0L, true);
        }
        ActiveCombo cur = active.get(casterUuid);
        if (cur != null && cur.skillId().equals(spec.id()) && nowTick < cur.windowExpiresTick()) {
            int idx = cur.nextStepFor(spec.comboChain());
            if (nowTick < cur.stepReadyTick()) {
                return new StepResolution(false, idx, cur.stepReadyTick() - nowTick, false);
            }
            return new StepResolution(true, idx, 0L, false);
        }
        return new StepResolution(true, 0, 0L, true);
    }

    /**
     * Records a successful cast of {@code stepIndex} for {@code spec}.
     *
     * @return {@code true} if the combo finished on its final step (caller starts full cooldown),
     * or {@code false} if additional steps remain inside the combo window.
     */
    public boolean recordStepCast(UUID casterUuid, SkillSpec spec, int stepIndex, long nowTick) {
        Objects.requireNonNull(spec, "spec");
        if (casterUuid == null || !spec.comboChain().enabled()) {
            return true;
        }
        ComboChainSpec chain = spec.comboChain();
        if (stepIndex + 1 >= chain.stepCount()) {
            active.remove(casterUuid);
            return true;
        }
        ComboChainSpec.Step step = chain.step(stepIndex);
        long readyAt = nowTick + step.stepCooldownTicks();
        long expiresAt = nowTick + Math.max(1, step.windowTicks());
        active.put(casterUuid, new ActiveCombo(casterUuid, spec.id(), stepIndex + 1, readyAt, expiresAt));
        return false;
    }

    /**
     * Clears any open combo belonging to a different skill, returning it as expired so its
     * cooldown/charge settlement can still run cleanly.
     */
    public ExpiredCombo abandonIfOtherSkill(UUID casterUuid, String newSkillId) {
        if (casterUuid == null) return null;
        ActiveCombo cur = active.get(casterUuid);
        if (cur == null || cur.skillId().equals(newSkillId)) return null;
        active.remove(casterUuid);
        return new ExpiredCombo(casterUuid, cur.skillId());
    }

    public ActiveCombo active(UUID casterUuid, long nowTick) {
        if (casterUuid == null) return null;
        ActiveCombo cur = active.get(casterUuid);
        if (cur == null || nowTick >= cur.windowExpiresTick()) {
            return null;
        }
        return cur;
    }

    public void tick(long nowTick, List<ExpiredCombo> outExpired) {
        tick(nowTick, outExpired, null);
    }

    /** A continuation accepted before its deadline owns settlement until launch or cancellation.
     * Deferral keeps the original deadline; it never reopens the input window. */
    public void tick(long nowTick, List<ExpiredCombo> outExpired, Predicate<ActiveCombo> pendingContinuation) {
        outExpired.clear();
        if (active.isEmpty()) return;
        for (Iterator<Map.Entry<UUID, ActiveCombo>> it = active.entrySet().iterator(); it.hasNext(); ) {
            ActiveCombo cur = it.next().getValue();
            if (nowTick >= cur.windowExpiresTick()) {
                if (pendingContinuation != null && pendingContinuation.test(cur)) continue;
                it.remove();
                outExpired.add(new ExpiredCombo(cur.casterUuid(), cur.skillId()));
            }
        }
    }

    public void clearPlayer(UUID casterUuid) {
        if (casterUuid != null) active.remove(casterUuid);
    }

    public void clearMissingSkills(java.util.function.Predicate<String> skillExists) {
        if (active.isEmpty() || skillExists == null) return;
        active.values().removeIf(c -> !skillExists.test(c.skillId()));
    }

    public void clearAll() {
        active.clear();
    }
}
