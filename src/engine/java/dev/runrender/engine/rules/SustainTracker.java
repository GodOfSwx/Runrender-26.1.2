package dev.runrender.engine.rules;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SustainSpec;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure per-player sustained cast tracker enforcing at most one active {@code TOGGLE} or {@code CHANNEL}
 * skill per player, periodic energy drain, optional stage re-triggers, and CC/duration termination.
 */
public final class SustainTracker {
    public enum StopReason {
        MANUAL_TOGGLE_OFF,
        RELEASE,
        CANCEL,
        EXPIRED,
        NO_ENERGY,
        INTERRUPTED,
        REPLACED,
        SWITCHED_SKILL,
        DISCONNECTED
    }

    public static final class ActiveSustain {
        private final UUID casterUuid;
        private final String skillId;
        private final SustainSpec spec;
        private long startedTick;
        private long expiresTick = Long.MAX_VALUE;
        private final long sessionId;
        private boolean preparing = true;
        private long nextDrainTick;
        private long nextRepeatTick;

        ActiveSustain(UUID casterUuid, String skillId, SustainSpec spec, long sessionId) {
            this.casterUuid = casterUuid;
            this.skillId = skillId;
            this.spec = spec;
            this.sessionId = sessionId;
        }

        private void activate(long startedTick) {
            this.preparing = false;
            this.startedTick = startedTick;
            this.expiresTick = spec.maxDurationTicks() > 0 ? startedTick + spec.maxDurationTicks() : Long.MAX_VALUE;
            this.nextDrainTick = startedTick + spec.tickIntervalTicks();
            this.nextRepeatTick = spec.repeatIntervalTicks() > 0
                    ? startedTick + spec.repeatIntervalTicks() : Long.MAX_VALUE;
        }

        public UUID casterUuid() { return casterUuid; }
        public String skillId() { return skillId; }
        public SustainSpec spec() { return spec; }
        public long startedTick() { return startedTick; }
        public long expiresTick() { return expiresTick; }
        public long sessionId() { return sessionId; }
        public boolean isPreparing() { return preparing; }
    }

    public record StopEvent(UUID casterUuid, String skillId, StopReason reason, long sessionId, boolean wasPreparing) {}

    private final Map<UUID, ActiveSustain> active = new HashMap<>();

    public ActiveSustain active(UUID casterUuid) {
        return casterUuid == null ? null : active.get(casterUuid);
    }

    public java.util.Set<UUID> activeTargetIds() {
        return active.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(active.keySet());
    }

    public boolean isSustaining(UUID casterUuid, String skillId) {
        ActiveSustain cur = active(casterUuid);
        return cur != null && cur.skillId().equals(skillId);
    }

    public boolean isChanneling(UUID casterUuid) {
        ActiveSustain cur = active(casterUuid);
        return cur != null && cur.spec().isChannel();
    }

    public ActiveSustain start(UUID casterUuid, SkillSpec spec, long nowTick, long sessionId) {
        ActiveSustain entry = prepare(casterUuid, spec, sessionId);
        entry.activate(nowTick);
        return entry;
    }

    /** Reserve ownership during windup without starting the active clocks. */
    public ActiveSustain prepare(UUID casterUuid, SkillSpec spec, long sessionId) {
        Objects.requireNonNull(casterUuid, "casterUuid");
        Objects.requireNonNull(spec, "spec");
        ActiveSustain entry = new ActiveSustain(casterUuid, spec.id(), spec.sustain(), sessionId);
        active.put(casterUuid, entry);
        return entry;
    }

    public boolean activate(UUID casterUuid, long sessionId, long nowTick) {
        ActiveSustain cur = active(casterUuid);
        if (cur == null || cur.sessionId != sessionId || !cur.preparing) return false;
        cur.activate(nowTick);
        return true;
    }

    public StopEvent stop(UUID casterUuid, StopReason reason) {
        if (casterUuid == null) return null;
        ActiveSustain removed = active.remove(casterUuid);
        return removed == null ? null : new StopEvent(casterUuid, removed.skillId(), reason, removed.sessionId(), removed.isPreparing());
    }

    public void stepTick(
            long nowTick,
            EnergyPool energy,
            StatusTracker status,
            List<StopEvent> outStopped,
            List<ActiveSustain> outRepeats
    ) {
        outStopped.clear();
        outRepeats.clear();
        if (active.isEmpty()) return;

        for (Iterator<Map.Entry<UUID, ActiveSustain>> it = active.entrySet().iterator(); it.hasNext(); ) {
            ActiveSustain cur = it.next().getValue();
            // Windup interruption/refund is handled by the cast coordinator.
            if (cur.preparing) continue;
            if (nowTick >= cur.expiresTick) {
                it.remove();
                outStopped.add(new StopEvent(cur.casterUuid, cur.skillId, StopReason.EXPIRED, cur.sessionId, false));
                continue;
            }
            boolean stunned = cur.spec.interruptOn().contains(SustainSpec.InterruptCondition.STUN)
                    && status != null && status.isStunned(cur.casterUuid, nowTick);
            boolean silenced = cur.spec.interruptOn().contains(SustainSpec.InterruptCondition.SILENCE)
                    && status != null && status.isSilenced(cur.casterUuid, nowTick);
            if (stunned || silenced) {
                it.remove();
                outStopped.add(new StopEvent(cur.casterUuid, cur.skillId, StopReason.INTERRUPTED, cur.sessionId, false));
                continue;
            }
            if (nowTick >= cur.nextDrainTick) {
                double intervalCost = cur.spec.energyPerTick() * cur.spec.tickIntervalTicks();
                if (intervalCost > 0.0 && energy != null && !energy.trySpend(cur.casterUuid, intervalCost, nowTick)) {
                    it.remove();
                    outStopped.add(new StopEvent(cur.casterUuid, cur.skillId, StopReason.NO_ENERGY, cur.sessionId, false));
                    continue;
                }
                cur.nextDrainTick = nowTick + cur.spec.tickIntervalTicks();
            }
            if (cur.spec.repeatIntervalTicks() > 0 && nowTick >= cur.nextRepeatTick) {
                cur.nextRepeatTick = nowTick + cur.spec.repeatIntervalTicks();
                outRepeats.add(cur);
            }
        }
    }

    public void clearAll() {
        active.clear();
    }
}
