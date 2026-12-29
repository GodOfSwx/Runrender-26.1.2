package dev.runrender.engine.rules;

import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusSpec;

import java.util.*;
import java.util.function.BiPredicate;

/**
 * Pure JVM status-effect & mark tracker managing stacking, DoT pulse intervals,
 * crowd control queries, move multipliers, and mark detonations.
 */
public final class StatusTracker implements ConditionSpec.StatusLookup {
    public record ApplyResult(boolean applied, int stacks, long replacedVfxId, boolean needsVfxStart) {}
    public record PulseEvent(UUID targetUuid, UUID casterUuid, String statusId, double damage) {}
    public record ExpiredEvent(UUID targetUuid, String statusId, StatusSpec.EffectKind kind, long vfxInstanceId) {}
    public record VfxRenewal(UUID targetUuid, String statusId, String asset, long previousId, int durationTicks) {}
    public record ShieldConsumeResult(
            double absorbedDamage,
            double remainingDamage,
            int brokenBucketCount,
            double remainingTotalShield
    ) {}
    public record StatusSnapshot(
            String id,
            StatusSpec.EffectKind kind,
            Set<String> tags,
            int stacks,
            double potency,
            long vfxInstanceId
    ) {}

    public record DetonateResult(
            String markId,
            int consumedStacks,
            double bonusDamage,
            double chainRadius,
            double chainDamage,
            String vfxAsset,
            long removedVfxId,
            List<StatusSpec.Entry> applyOnDetonate
    ) {}

    private static final class ActiveEntry {
        final String id;
        final StatusSpec.EffectKind kind;
        Set<String> tags;
        UUID casterUuid;
        int stacks;
        double potency;
        long expiresTick;
        long nextPulseTick;
        final int tickIntervalTicks;
        final String vfxAsset;
        final int vfxDurationTicks;
        long nextVfxTick;
        long vfxInstanceId = -1L;
        StatusSpec.StackRule stackRule;
        StatModifiersSpec statModifiers;

        ActiveEntry(StatusSpec.Entry spec, double potency, int durationTicks, UUID casterUuid, long nowTick) {
            this.id = spec.id();
            this.kind = spec.kind();
            this.tags = spec.tags();
            this.casterUuid = casterUuid;
            this.stacks = 1;
            this.potency = potency;
            this.expiresTick = nowTick + durationTicks;
            this.tickIntervalTicks = spec.tickIntervalTicks();
            this.nextPulseTick = spec.kind() == StatusSpec.EffectKind.DOT ? nowTick + spec.tickIntervalTicks() : Long.MAX_VALUE;
            this.vfxAsset = spec.vfxAsset();
            this.vfxDurationTicks = durationTicks;
            this.nextVfxTick = expiresTick;
            this.stackRule = spec.stackRule();
            this.statModifiers = spec.statModifiers();
        }

        /** Discard silent slots without shifting the original DoT cadence. */
        void skipSilentPulsesThrough(long tick) {
            if (nextPulseTick > tick) return;
            long slots = 1 + (tick - nextPulseTick) / tickIntervalTicks;
            nextPulseTick += slots * tickIntervalTicks;
        }
    }

    private final Map<UUID, Map<String, ActiveEntry>> active = new LinkedHashMap<>();
    private final Map<UUID, List<ActiveEntry>> replacedDots = new HashMap<>();

    public ApplyResult apply(UUID targetUuid, UUID casterUuid, StatusSpec.Entry spec, long nowTick) {
        return spec == null ? new ApplyResult(false, 0, -1L, false)
                : apply(targetUuid, casterUuid, spec, spec.potency(), nowTick);
    }

    public ApplyResult apply(UUID targetUuid, UUID casterUuid, StatusSpec.Entry spec, double potencyOverride, long nowTick) {
        if (targetUuid == null || spec == null) return new ApplyResult(false, 0, -1L, false);
        int effectiveDuration = spec.durationTicks();
        if (isCcKind(spec.kind())) {
            double res = ccResist(targetUuid, nowTick);
            if (res >= 1.0 - 1.0e-6) {
                return new ApplyResult(false, 0, -1L, false);
            }
            effectiveDuration = (int) Math.round(spec.durationTicks() * (1.0 - res));
            if (effectiveDuration <= 0) {
                return new ApplyResult(false, 0, -1L, false);
            }
        }
        double resolvedPotency = StatusSpec.clampPotency(spec.kind(), potencyOverride);
        Map<String, ActiveEntry> map = active.computeIfAbsent(targetUuid, ignored -> new LinkedHashMap<>());
        ActiveEntry existing = map.get(spec.id());
        if (existing == null || nowTick >= existing.expiresTick) {
            long oldVfx = existing != null ? existing.vfxInstanceId : -1L;
            if (existing != null && existing.kind == StatusSpec.EffectKind.DOT
                    && existing.potency > 0.0 && existing.nextPulseTick <= existing.expiresTick) {
                // Stages can reapply at expiry, before the status tick drains the old DoT.
                replacedDots.computeIfAbsent(targetUuid, ignored -> new ArrayList<>()).add(existing);
            }
            ActiveEntry fresh = new ActiveEntry(spec, resolvedPotency, effectiveDuration, casterUuid, nowTick);
            map.put(spec.id(), fresh);
            return new ApplyResult(true, 1, oldVfx, !spec.vfxAsset().isBlank());
        }

        if (spec.stackRule() == StatusSpec.StackRule.HIGHEST
                && existing.potency - resolvedPotency >= 1e-6) {
            return new ApplyResult(false, existing.stacks, -1L, false);
        }
        // A refresh before stepTick may enable this tick's pulse, but never an earlier silent one.
        if (existing.kind == StatusSpec.EffectKind.DOT && existing.potency == 0.0 && resolvedPotency > 0.0) {
            existing.skipSilentPulsesThrough(nowTick - 1L);
        }
        existing.casterUuid = casterUuid;
        existing.stackRule = spec.stackRule();
        existing.statModifiers = spec.statModifiers();
        if (!spec.tags().isEmpty()) {
            existing.tags = spec.tags();
        }
        long newEnd = nowTick + effectiveDuration;
        switch (spec.stackRule()) {
            case REFRESH -> {
                existing.potency = Math.max(existing.potency, resolvedPotency);
                existing.expiresTick = Math.max(existing.expiresTick, newEnd);
            }
            case STACK_INTENSITY -> {
                existing.stacks = Math.min(spec.maxStacks(), existing.stacks + 1);
                existing.potency = Math.max(existing.potency, resolvedPotency);
                existing.expiresTick = Math.max(existing.expiresTick, newEnd);
            }
            case EXTEND -> {
                existing.potency = Math.max(existing.potency, resolvedPotency);
                existing.expiresTick = Math.min(nowTick + 20L * 300L, existing.expiresTick + effectiveDuration);
            }
            case HIGHEST -> {
                if (resolvedPotency > existing.potency) {
                    existing.potency = resolvedPotency;
                    existing.expiresTick = Math.max(existing.expiresTick, newEnd);
                } else if (Math.abs(resolvedPotency - existing.potency) < 1e-6) {
                    existing.expiresTick = Math.max(existing.expiresTick, newEnd);
                }
            }
        }
        return new ApplyResult(true, existing.stacks, -1L, existing.vfxInstanceId < 0L && !existing.vfxAsset.isBlank());
    }

    public void attachVfx(UUID targetUuid, String statusId, long vfxInstanceId) {
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null) return;
        ActiveEntry entry = map.get(statusId);
        if (entry != null) {
            entry.vfxInstanceId = vfxInstanceId;
        }
    }

    public void stepTick(long nowTick, List<PulseEvent> outPulses, List<ExpiredEvent> outExpired) {
        stepTick(nowTick, outPulses, outExpired, null);
    }

    public void stepTick(long nowTick, List<PulseEvent> outPulses, List<ExpiredEvent> outExpired,
                         List<VfxRenewal> outRenewals) {
        outPulses.clear();
        outExpired.clear();
        if (outRenewals != null) outRenewals.clear();
        for (var targetIt = active.entrySet().iterator(); targetIt.hasNext(); ) {
            var targetPair = targetIt.next();
            UUID targetUuid = targetPair.getKey();
            Map<String, ActiveEntry> map = targetPair.getValue();
            List<ActiveEntry> replaced = replacedDots.remove(targetUuid);
            if (replaced != null) {
                for (int i = 0; i < replaced.size(); i++) {
                    ActiveEntry entry = replaced.get(i);
                    collectDotPulses(targetUuid, entry, nowTick, outPulses);
                    // The caller stopped the old VFX using ApplyResult; do not stop it twice.
                    outExpired.add(new ExpiredEvent(targetUuid, entry.id, entry.kind, -1L));
                }
            }
            for (var it = map.values().iterator(); it.hasNext(); ) {
                ActiveEntry entry = it.next();
                collectDotPulses(targetUuid, entry, nowTick, outPulses);
                if (nowTick >= entry.expiresTick) {
                    outExpired.add(new ExpiredEvent(targetUuid, entry.id, entry.kind, entry.vfxInstanceId));
                    it.remove();
                } else if (outRenewals != null && entry.vfxInstanceId > 0
                        && !entry.vfxAsset.isBlank() && nowTick >= entry.nextVfxTick) {
                    outRenewals.add(new VfxRenewal(targetUuid, entry.id, entry.vfxAsset,
                            entry.vfxInstanceId, entry.vfxDurationTicks));
                    entry.nextVfxTick = nowTick + entry.vfxDurationTicks;
                }
            }
            if (map.isEmpty()) targetIt.remove();
        }
    }

    private static void collectDotPulses(UUID targetUuid, ActiveEntry entry, long nowTick,
                                         List<PulseEvent> outPulses) {
        if (entry.kind != StatusSpec.EffectKind.DOT || entry.tickIntervalTicks <= 0) return;
        long pulseLimit = Math.min(nowTick, entry.expiresTick);
        if (entry.potency == 0.0) {
            entry.skipSilentPulsesThrough(pulseLimit);
        } else {
            while (entry.nextPulseTick <= pulseLimit) {
                outPulses.add(new PulseEvent(targetUuid, entry.casterUuid, entry.id, entry.potency * entry.stacks));
                entry.nextPulseTick += entry.tickIntervalTicks;
            }
        }
    }

    public void evaluateDetonations(
            UUID targetUuid,
            List<StatusSpec.DetonateRule> rules,
            long nowTick,
            List<DetonateResult> outResults
    ) {
        evaluateDetonations(targetUuid, rules, nowTick, outResults, null);
    }

    /** The optional admission hook receives the matching authored rule and the resolved entry ID.
     * It runs only for a live entry with enough stacks, before any state is consumed.
     */
    public void evaluateDetonations(
            UUID targetUuid,
            List<StatusSpec.DetonateRule> rules,
            long nowTick,
            List<DetonateResult> outResults,
            BiPredicate<StatusSpec.DetonateRule, String> admit
    ) {
        outResults.clear();
        if (targetUuid == null || rules == null || rules.isEmpty()) return;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return;

        for (StatusSpec.DetonateRule rule : rules) {
            String key = rule.markId();
            ActiveEntry entry = map.get(key);
            if (entry == null) {
                String alt = computeAltStatusId(key);
                if (alt != null) {
                    entry = map.get(alt);
                    if (entry != null) key = alt;
                }
            }
            if (entry == null || nowTick >= entry.expiresTick || entry.stacks < rule.minStacks()) continue;
            if (admit != null && !admit.test(rule, entry.id)) continue;
            int stacks = entry.stacks;
            double dmg = rule.bonusDamage() + rule.bonusDamagePerStack() * stacks;
            long removedVfx = -1L;
            if (rule.consume()) {
                removedVfx = entry.vfxInstanceId;
                map.remove(key);
            }
            outResults.add(new DetonateResult(
                    entry.id, stacks, dmg, rule.chainRadius(), rule.chainDamage(),
                    rule.vfxAsset(), removedVfx, rule.applyOnDetonate()));
        }
        removeInactiveTarget(targetUuid, map);
    }

    public int markStacks(UUID targetUuid, String statusId, long nowTick) {
        return statusStacks(targetUuid, statusId, null, nowTick);
    }

    /** Returns active stack count for any status kind (SLOW, DOT, SHIELD, HASTE, MARK, etc.). */
    public int statusStacks(UUID targetUuid, String statusId, long nowTick) {
        return statusStacks(targetUuid, statusId, null, nowTick);
    }

    /** Zero-allocation lookup trying {@code primaryId} and optional precomputed {@code altId}. */
    @Override
    public int statusStacks(UUID targetUuid, String primaryId, String altId, long nowTick) {
        if (targetUuid == null) return 0;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null) return 0;
        ActiveEntry e = primaryId != null ? map.get(primaryId) : null;
        if (e == null && altId != null) {
            e = map.get(altId);
        }
        return (e != null && nowTick < e.expiresTick) ? e.stacks : 0;
    }

    /** Returns {@code true} if {@code targetUuid} has at least one active status carrying {@code tag} with {@code stacks >= minStacks}. */
    @Override
    public boolean hasTagStacks(UUID targetUuid, String tag, int minStacks, long nowTick) {
        if (targetUuid == null || tag == null || tag.isBlank()) return false;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return false;
        int totalMatching = 0;
        for (ActiveEntry e : map.values()) {
            if (nowTick < e.expiresTick && e.tags != null && e.tags.contains(tag)) {
                if (e.stacks >= minStacks) return true;
                totalMatching += e.stacks;
                if (totalMatching >= minStacks) return true;
            }
        }
        return false;
    }

    /**
     * Removes matching active statuses on {@code targetUuid} and appends them into {@code outRemoved}.
     *
     * @return number of status entries removed
     */
    public int cleanse(UUID targetUuid, EffectSpec.CleanseRule rule, long nowTick, List<ExpiredEvent> outRemoved) {
        if (outRemoved != null) outRemoved.clear();
        if (targetUuid == null || rule == null || !rule.isConfigured()) return 0;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return 0;

        String wantedId = rule.statusId();
        String altId = wantedId.isEmpty() ? null : computeAltStatusId(wantedId);
        int maxRemove = rule.maxRemove();
        int removed = 0;
        for (var it = map.values().iterator(); it.hasNext(); ) {
            ActiveEntry e = it.next();
            if (nowTick >= e.expiresTick) continue;
            if (!wantedId.isEmpty() && !e.id.equals(wantedId) && (altId == null || !e.id.equals(altId))) {
                continue;
            }
            if (!rule.tag().isEmpty() && (e.tags == null || !e.tags.contains(rule.tag()))) {
                continue;
            }
            if (rule.statusKind() != null && e.kind != rule.statusKind()) {
                continue;
            }
            if (outRemoved != null) {
                outRemoved.add(new ExpiredEvent(targetUuid, e.id, e.kind, e.vfxInstanceId));
            }
            it.remove();
            removed++;
            if (maxRemove > 0 && removed >= maxRemove) break;
        }
        removeInactiveTarget(targetUuid, map);
        return removed;
    }

    public void collectActive(UUID targetUuid, long nowTick, List<StatusSnapshot> out) {
        out.clear();
        if (targetUuid == null) return;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return;
        for (ActiveEntry e : map.values()) {
            if (nowTick < e.expiresTick) {
                out.add(new StatusSnapshot(e.id, e.kind, e.tags, e.stacks, e.potency, e.vfxInstanceId));
            }
        }
    }

    /**
     * Consumes stacks of {@code statusId} from {@code targetUuid}; removes the entry when exhausted or
     * when {@code consumeStacks <= 0}, returning the removed VFX instance ID (or {@code -1L}).
     */
    public long consumeById(UUID targetUuid, String statusId, int consumeStacks) {
        if (targetUuid == null || statusId == null || statusId.isBlank()) return -1L;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null) return -1L;
        ActiveEntry entry = map.get(statusId);
        if (entry == null) return -1L;
        if (consumeStacks > 0 && entry.stacks > consumeStacks) {
            entry.stacks -= consumeStacks;
            return -1L;
        }
        map.remove(statusId);
        removeInactiveTarget(targetUuid, map);
        return entry.vfxInstanceId;
    }

    public boolean isStunned(UUID targetUuid, long nowTick) {
        return hasKind(targetUuid, StatusSpec.EffectKind.STUN, nowTick);
    }

    public boolean isSilenced(UUID targetUuid, long nowTick) {
        return hasKind(targetUuid, StatusSpec.EffectKind.SILENCE, nowTick)
                || hasKind(targetUuid, StatusSpec.EffectKind.STUN, nowTick);
    }

    public boolean isRooted(UUID targetUuid, long nowTick) {
        return hasKind(targetUuid, StatusSpec.EffectKind.ROOT, nowTick);
    }

    public double effectiveMoveMultiplier(UUID targetUuid, long nowTick) {
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return 1.0;
        double maxSlow = 0.0;
        double maxHaste = 0.0;
        for (ActiveEntry e : map.values()) {
            if (nowTick >= e.expiresTick) continue;
            if (e.kind == StatusSpec.EffectKind.STUN || e.kind == StatusSpec.EffectKind.ROOT) {
                return 0.0;
            }
            if (e.kind == StatusSpec.EffectKind.SLOW) {
                maxSlow = Math.max(maxSlow, e.potency);
            } else if (e.kind == StatusSpec.EffectKind.HASTE) {
                maxHaste = Math.max(maxHaste, e.potency);
            }
        }
        return Math.max(0.05, (1.0 - maxSlow) * (1.0 + maxHaste));
    }

    public double damageDealtMultiplier(UUID targetUuid, long nowTick) {
        return Math.clamp(1.0 + sumStatDelta(targetUuid, nowTick, 0), 0.1, 4.0);
    }

    public double damageTakenMultiplier(UUID targetUuid, long nowTick) {
        return Math.clamp(1.0 + sumStatDelta(targetUuid, nowTick, 1), 0.1, 4.0);
    }

    public double healReceivedMultiplier(UUID targetUuid, long nowTick) {
        return Math.clamp(1.0 + sumStatDelta(targetUuid, nowTick, 2), 0.0, 4.0);
    }

    public double cooldownHaste(UUID targetUuid, long nowTick) {
        return Math.clamp(sumStatDelta(targetUuid, nowTick, 3), -0.5, 2.0);
    }

    public int effectiveCooldownTicks(UUID targetUuid, int baseTicks, long nowTick) {
        if (baseTicks <= 0) return 0;
        double haste = cooldownHaste(targetUuid, nowTick);
        return (int) Math.max(1L, Math.round(baseTicks / (1.0 + haste)));
    }

    public double ccResist(UUID targetUuid, long nowTick) {
        return Math.clamp(sumStatDelta(targetUuid, nowTick, 4), 0.0, 1.0);
    }

    private double sumStatDelta(UUID targetUuid, long nowTick, int field) {
        if (targetUuid == null) return 0.0;
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return 0.0;
        double sum = 0.0;
        for (ActiveEntry e : map.values()) {
            if (nowTick >= e.expiresTick || e.statModifiers == null || !e.statModifiers.active()) continue;
            int mult = e.stackRule == StatusSpec.StackRule.STACK_INTENSITY ? Math.max(1, e.stacks) : 1;
            double delta = switch (field) {
                case 0 -> e.statModifiers.damageDealtDelta();
                case 1 -> e.statModifiers.damageTakenDelta();
                case 2 -> e.statModifiers.healReceivedDelta();
                case 3 -> e.statModifiers.cooldownHasteDelta();
                case 4 -> e.statModifiers.ccResistDelta();
                default -> 0.0;
            };
            sum += delta * mult;
        }
        return sum;
    }

    private static boolean isCcKind(StatusSpec.EffectKind kind) {
        return kind == StatusSpec.EffectKind.SLOW
                || kind == StatusSpec.EffectKind.ROOT
                || kind == StatusSpec.EffectKind.STUN
                || kind == StatusSpec.EffectKind.SILENCE;
    }

    private static String computeAltStatusId(String id) {
        if (id.indexOf(':') < 0) return "runrender:" + id;
        if (id.startsWith("runrender:")) return id.substring("runrender:".length());
        return null;
    }

    public double shieldPotency(UUID targetUuid, long nowTick) {
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return 0.0;
        double total = 0.0;
        for (ActiveEntry e : map.values()) {
            if (nowTick < e.expiresTick && e.kind == StatusSpec.EffectKind.SHIELD && e.potency > 0.0) {
                total += e.potency;
            }
        }
        return total;
    }

    /**
     * Absorbs {@code incomingDamage} against active {@link StatusSpec.EffectKind#SHIELD} buckets,
     * pruning expired buckets first and consuming soonest-expiring buckets first.
     */
    public ShieldConsumeResult consumeShield(UUID targetUuid, double incomingDamage, long nowTick) {
        return consumeShield(targetUuid, incomingDamage, nowTick, null);
    }

    public ShieldConsumeResult consumeShield(
            UUID targetUuid, double incomingDamage, long nowTick, List<ExpiredEvent> outBroken
    ) {
        if (outBroken != null) outBroken.clear();
        double sanitizedDamage = Double.isFinite(incomingDamage) ? Math.max(0.0, incomingDamage) : 0.0;
        if (targetUuid == null) {
            return new ShieldConsumeResult(0.0, sanitizedDamage, 0, 0.0);
        }
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) {
            return new ShieldConsumeResult(0.0, sanitizedDamage, 0, 0.0);
        }

        // Prune already-expired or empty SHIELD buckets before deduction.
        for (var it = map.values().iterator(); it.hasNext(); ) {
            ActiveEntry e = it.next();
            if (e.kind == StatusSpec.EffectKind.SHIELD && (nowTick >= e.expiresTick || e.potency <= 1.0e-9)) {
                if (outBroken != null) {
                    outBroken.add(new ExpiredEvent(targetUuid, e.id, e.kind, e.vfxInstanceId));
                }
                it.remove();
            }
        }
        if (map.isEmpty()) {
            removeInactiveTarget(targetUuid, map);
            return new ShieldConsumeResult(0.0, sanitizedDamage, 0, 0.0);
        }
        if (sanitizedDamage <= 0.0) {
            return new ShieldConsumeResult(0.0, 0.0, 0, shieldPotency(targetUuid, nowTick));
        }

        double remaining = sanitizedDamage;
        double absorbed = 0.0;
        int broken = 0;

        while (remaining > 1.0e-9) {
            ActiveEntry soonest = null;
            for (ActiveEntry e : map.values()) {
                if (e.kind != StatusSpec.EffectKind.SHIELD || e.potency <= 1.0e-9 || nowTick >= e.expiresTick) {
                    continue;
                }
                if (soonest == null || e.expiresTick < soonest.expiresTick) {
                    soonest = e;
                }
            }
            if (soonest == null) break;

            double take = Math.min(soonest.potency, remaining);
            soonest.potency -= take;
            absorbed += take;
            remaining -= take;
            if (soonest.potency <= 1.0e-9) {
                if (outBroken != null) {
                    outBroken.add(new ExpiredEvent(targetUuid, soonest.id, soonest.kind, soonest.vfxInstanceId));
                }
                map.remove(soonest.id);
                broken++;
            }
        }

        if (remaining < 1.0e-9) remaining = 0.0;
        double remainingShield = 0.0;
        for (ActiveEntry e : map.values()) {
            if (e.kind == StatusSpec.EffectKind.SHIELD && nowTick < e.expiresTick && e.potency > 0.0) {
                remainingShield += e.potency;
            }
        }
        removeInactiveTarget(targetUuid, map);
        return new ShieldConsumeResult(absorbed, remaining, broken, remainingShield);
    }

    private void removeInactiveTarget(UUID targetUuid, Map<String, ActiveEntry> map) {
        // Retain the target for status processing until any previously due DoT pulses are drained.
        if (map.isEmpty() && !replacedDots.containsKey(targetUuid)) active.remove(targetUuid);
    }

    public Set<UUID> activeTargetIds() {
        return active.isEmpty() ? Set.of() : active.keySet();
    }

    public List<ExpiredEvent> clearTarget(UUID targetUuid) {
        replacedDots.remove(targetUuid);
        Map<String, ActiveEntry> map = active.remove(targetUuid);
        if (map == null || map.isEmpty()) return List.of();
        List<ExpiredEvent> out = new ArrayList<>(map.size());
        for (ActiveEntry e : map.values()) {
            out.add(new ExpiredEvent(targetUuid, e.id, e.kind, e.vfxInstanceId));
        }
        return out;
    }

    public void clearAll() {
        active.clear();
        replacedDots.clear();
    }

    private boolean hasKind(UUID targetUuid, StatusSpec.EffectKind kind, long nowTick) {
        Map<String, ActiveEntry> map = active.get(targetUuid);
        if (map == null || map.isEmpty()) return false;
        for (ActiveEntry e : map.values()) {
            if (e.kind == kind && nowTick < e.expiresTick) return true;
        }
        return false;
    }
}
