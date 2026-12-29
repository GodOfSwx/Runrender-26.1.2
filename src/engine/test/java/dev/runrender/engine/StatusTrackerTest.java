package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.CombatTriggerGate;
import dev.runrender.engine.rules.StatusTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StatusTrackerTest {
    private final StatusTracker tracker = new StatusTracker();
    private final UUID caster = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test
    void parsesStatusDefinitionsAndDetonateSynergyFromJson() {
        String json = """
                {
                  "schema_version": 2,
                  "stage": {
                    "motion": { "mode": "TERRAIN_FOLLOW", "speed_per_tick": 0.25, "max_range": 20.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 2.5 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 80, "interval_ticks": 10 },
                    "effects": { "damage": 6.0 }
                  },
                  "on_hit_statuses": [
                    {
                      "id": "runrender:electrified",
                      "kind": "MARK",
                      "duration_ticks": 100,
                      "max_stacks": 3,
                      "stack_rule": "STACK_INTENSITY",
                      "vfx_asset": "runrender:status_electrified"
                    },
                    {
                      "id": "runrender:static_slow",
                      "kind": "SLOW",
                      "duration_ticks": 40,
                      "potency": 0.25
                    }
                  ],
                  "detonate_marks": [
                    {
                      "mark_id": "runrender:electrified",
                      "min_stacks": 1,
                      "consume": true,
                      "bonus_damage": 3.0,
                      "bonus_damage_per_stack": 2.5,
                      "chain_radius": 3.0,
                      "chain_damage": 4.0,
                      "vfx_asset": "runrender:mark_detonate",
                      "apply_statuses": [
                        { "id": "runrender:shock_stun", "kind": "STUN", "duration_ticks": 10 }
                      ]
                    }
                  ],
                  "vfx": { "asset": "runrender:electric_orb" }
                }
                """;
        SkillSpec spec = SkillJsonReader.parseSkill(json, "test:synergy");
        assertEquals(2, spec.statuses().onHit().size());
        assertEquals(StatusSpec.EffectKind.MARK, spec.statuses().onHit().get(0).kind());
        assertEquals(3, spec.statuses().onHit().get(0).maxStacks());
        assertEquals(1, spec.statuses().detonateMarks().size());
        assertEquals(1, spec.statuses().detonateMarks().getFirst().applyOnDetonate().size());
    }

    @Test
    void stackRulesMoveMultiplierDotPulsesAndDetonationWorkDeterministically() {
        var mark = new StatusSpec.Entry("runrender:electrified", StatusSpec.EffectKind.MARK,
                60, 20, 0.0, 3, StatusSpec.StackRule.STACK_INTENSITY, "runrender:status_electrified");
        var slow = new StatusSpec.Entry("runrender:slow", StatusSpec.EffectKind.SLOW,
                40, 20, 0.4, 1, StatusSpec.StackRule.HIGHEST, "");
        var dot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                30, 10, 2.0, 2, StatusSpec.StackRule.STACK_INTENSITY, "");

        var r1 = tracker.apply(target, caster, mark, 100);
        assertTrue(r1.needsVfxStart());
        tracker.attachVfx(target, "runrender:electrified", 555L);
        var r2 = tracker.apply(target, caster, mark, 110);
        assertEquals(2, r2.stacks());
        assertFalse(r2.needsVfxStart());

        tracker.apply(target, caster, slow, 100);
        assertEquals(0.6, tracker.effectiveMoveMultiplier(target, 115), 1.0e-9);

        tracker.apply(target, caster, dot, 100);
        tracker.apply(target, caster, dot, 105); // 2 stacks * 2.0 = 4.0 per pulse

        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();
        tracker.stepTick(109, pulses, expired);
        assertTrue(pulses.isEmpty());
        tracker.stepTick(110, pulses, expired);
        assertEquals(1, pulses.size());
        assertEquals(4.0, pulses.getFirst().damage(), 1.0e-9);

        var detonateRule = new StatusSpec.DetonateRule("runrender:electrified", 1, true,
                2.0, 3.0, 3.0, 4.0, "runrender:mark_detonate", List.of());
        List<StatusTracker.DetonateResult> detonated = new ArrayList<>();
        tracker.evaluateDetonations(target, List.of(detonateRule), 120, detonated);
        assertEquals(1, detonated.size());
        assertEquals(2, detonated.getFirst().consumedStacks());
        assertEquals(8.0, detonated.getFirst().bonusDamage(), 1.0e-9);
        assertEquals(555L, detonated.getFirst().removedVfxId());
        assertEquals(0, tracker.markStacks(target, "runrender:electrified", 120));

        // Slow expires at tick 140
        tracker.stepTick(140, pulses, expired);
        assertTrue(expired.stream().anyMatch(e -> e.statusId().equals("runrender:slow")));
        assertEquals(1.0, tracker.effectiveMoveMultiplier(target, 140), 1.0e-9);
    }

    @Test
    void stunAndSilenceBlockActionsAndDropMovementToZero() {
        var stun = new StatusSpec.Entry("runrender:stun", StatusSpec.EffectKind.STUN,
                10, 20, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        tracker.apply(target, caster, stun, 50);
        assertTrue(tracker.isStunned(target, 55));
        assertTrue(tracker.isSilenced(target, 55));
        assertEquals(0.0, tracker.effectiveMoveMultiplier(target, 55), 1.0e-9);
        assertFalse(tracker.isStunned(target, 60));
    }

    @Test
    void validatesVfxAssetIdsAtSpecConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new StatusSpec.Entry(
                "runrender:bad", StatusSpec.EffectKind.MARK, 20, 20, 0.0, 1,
                StatusSpec.StackRule.REFRESH, "runrender:Bad Mark"));
        assertThrows(IllegalArgumentException.class, () -> new StatusSpec.DetonateRule(
                "runrender:mark", 1, true, 1.0, 0.0, 0.0, 0.0,
                "runrender:Bad Detonate", List.of()));
    }

    @Test
    void highestRuleKeepsStrongerCasterAndSameTickDotEmitsPulseBeforeRemoval() {
        UUID casterB = UUID.randomUUID();
        var strongDot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                20, 20, 5.0, 1, StatusSpec.StackRule.HIGHEST, "");
        var weakDot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                40, 20, 2.0, 1, StatusSpec.StackRule.HIGHEST, "");

        assertTrue(tracker.apply(target, caster, strongDot, 100).applied());
        assertFalse(tracker.apply(target, casterB, weakDot, 105).applied());

        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();
        tracker.stepTick(120, pulses, expired);
        assertEquals(1, pulses.size());
        assertEquals(caster, pulses.getFirst().casterUuid());
        assertEquals(5.0, pulses.getFirst().damage(), 1.0e-9);
        assertEquals(1, expired.size());
        assertTrue(tracker.activeTargetIds().isEmpty());
    }

    @Test
    void zeroPotencyDotDoesNotBackfillDamageWhenRefreshedByAnotherCaster() {
        var dot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                30, 10, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        var pulses = new ArrayList<StatusTracker.PulseEvent>();
        var expired = new ArrayList<StatusTracker.ExpiredEvent>();
        UUID casterB = UUID.randomUUID();

        tracker.apply(target, caster, dot, 0);
        tracker.stepTick(20, pulses, expired);
        assertTrue(pulses.isEmpty());
        tracker.apply(target, casterB, dot, 3.0, 20);
        tracker.stepTick(20, pulses, expired);
        assertTrue(pulses.isEmpty(), "A processed silent pulse must not be replayed");

        tracker.stepTick(50, pulses, expired);
        assertEquals(3, pulses.size(), "Only ticks 30, 40 and 50 are damaging");
        assertTrue(pulses.stream().allMatch(p -> p.damage() == 3.0 && casterB.equals(p.casterUuid())));
        assertEquals(1, expired.size());
    }

    @Test
    void silentDotSkipsOnlyPastSlotsWhenRefreshedBeforeADeferredTick() {
        var dot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                30, 10, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        var pulses = new ArrayList<StatusTracker.PulseEvent>();
        var expired = new ArrayList<StatusTracker.ExpiredEvent>();

        tracker.apply(target, caster, dot, 0);
        tracker.apply(target, caster, dot, 2.0, 20);
        tracker.stepTick(20, pulses, expired);
        assertEquals(1, pulses.size(), "Tick 10 was silent; tick 20 is due and has not run");
        assertEquals(2.0, pulses.getFirst().damage());
        tracker.stepTick(20, pulses, expired);
        assertTrue(pulses.isEmpty());
    }

    @Test
    void offIntervalPromotionKeepsOriginalDotCadence() {
        var dot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                30, 10, 0.0, 1, StatusSpec.StackRule.REFRESH, "");
        var pulses = new ArrayList<StatusTracker.PulseEvent>();
        var expired = new ArrayList<StatusTracker.ExpiredEvent>();

        tracker.apply(target, caster, dot, 0);
        tracker.apply(target, caster, dot, 3.0, 26);
        tracker.stepTick(29, pulses, expired);
        assertTrue(pulses.isEmpty(), "Skipped silent intervals are not damage");
        tracker.stepTick(30, pulses, expired);
        assertEquals(1, pulses.size(), "The next interval is tick 30, not tick 36");
    }

    @Test
    void extendedMarkEmitsVfxRenewalAndConsumingLastMarkClearsTarget() {
        var mark = new StatusSpec.Entry("runrender:electrified", StatusSpec.EffectKind.MARK,
                40, 20, 0.0, 3, StatusSpec.StackRule.REFRESH, "runrender:status_electrified");
        assertTrue(tracker.apply(target, caster, mark, 100).needsVfxStart());
        tracker.attachVfx(target, "runrender:electrified", 900L);

        // Refresh extends expiry from 140 to 160 without restarting immediately
        assertFalse(tracker.apply(target, caster, mark, 120).needsVfxStart());

        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();
        List<StatusTracker.VfxRenewal> renewals = new ArrayList<>();
        tracker.stepTick(140, pulses, expired, renewals);
        assertTrue(expired.isEmpty());
        assertEquals(1, renewals.size());
        assertEquals(900L, renewals.getFirst().previousId());
        assertEquals("runrender:status_electrified", renewals.getFirst().asset());
        tracker.attachVfx(target, "runrender:electrified", 901L);

        List<StatusTracker.DetonateResult> detonated = new ArrayList<>();
        var detonateRule = new StatusSpec.DetonateRule("runrender:electrified", 1, true,
                2.0, 0.0, 0.0, 0.0, "runrender:mark_detonate", List.of());
        tracker.evaluateDetonations(target, List.of(detonateRule), 150, detonated);
        assertEquals(1, detonated.size());
        assertEquals(901L, detonated.getFirst().removedVfxId());
        assertFalse(tracker.activeTargetIds().contains(target));
    }

    @Test
    void consumeShieldBreaksSoonestExpiringBucketsPrunesExpiredAndTracksRemainder() {
        var shortShield = new StatusSpec.Entry("runrender:shield_short", StatusSpec.EffectKind.SHIELD,
                50, 20, 10.0, 1, StatusSpec.StackRule.REFRESH, "");
        var longShield = new StatusSpec.Entry("runrender:shield_long", StatusSpec.EffectKind.SHIELD,
                100, 20, 20.0, 1, StatusSpec.StackRule.REFRESH, "");

        tracker.apply(target, caster, shortShield, 0); // expires tick 50, potency 10
        tracker.apply(target, caster, longShield, 0);  // expires tick 100, potency 20
        assertEquals(30.0, tracker.shieldPotency(target, 10), 1e-9);

        // 15 damage at tick 40: breaks shortShield (10) first, consumes 5 from longShield -> 15 left
        var r1 = tracker.consumeShield(target, 15.0, 40);
        assertEquals(15.0, r1.absorbedDamage(), 1e-9);
        assertEquals(0.0, r1.remainingDamage(), 1e-9);
        assertEquals(1, r1.brokenBucketCount());
        assertEquals(15.0, r1.remainingTotalShield(), 1e-9);
        assertEquals(15.0, tracker.shieldPotency(target, 40), 1e-9);

        // Apply another short shield expiring at tick 50, then hit at exact tick 50 -> expired bucket pruned first!
        tracker.apply(target, caster, new StatusSpec.Entry("runrender:shield_expiring", StatusSpec.EffectKind.SHIELD,
                10, 20, 10.0, 1, StatusSpec.StackRule.REFRESH, ""), 40); // expires tick 50
        var r2 = tracker.consumeShield(target, 20.0, 50);
        assertEquals(15.0, r2.absorbedDamage(), 1e-9);
        assertEquals(5.0, r2.remainingDamage(), 1e-9);
        assertEquals(1, r2.brokenBucketCount());
        assertEquals(0.0, r2.remainingTotalShield(), 1e-9);
        assertEquals(0.0, tracker.shieldPotency(target, 50), 1e-9);
        assertFalse(tracker.activeTargetIds().contains(target));
    }

    @Test
    void dotReappliedAtExpiryPulsesOnceWithTheOldCasterAndStacks() {
        var oldDot = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                20, 20, 2.0, 2, StatusSpec.StackRule.STACK_INTENSITY, "runrender:burn");
        var newDot = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                20, 20, 3.0, 2, StatusSpec.StackRule.STACK_INTENSITY, "runrender:burn");
        UUID secondCaster = UUID.randomUUID();
        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();

        tracker.apply(target, caster, oldDot, 0);
        tracker.apply(target, caster, oldDot, 0);
        tracker.attachVfx(target, "burn", 100L);
        tracker.stepTick(19, pulses, expired);
        assertTrue(pulses.isEmpty());

        StatusTracker.ApplyResult replacement = tracker.apply(target, secondCaster, newDot, 20);
        assertEquals(1, replacement.stacks());
        assertEquals(100L, replacement.replacedVfxId());
        assertTrue(replacement.needsVfxStart());
        tracker.attachVfx(target, "burn", 101L);

        tracker.stepTick(20, pulses, expired);
        assertEquals(List.of(new StatusTracker.PulseEvent(target, caster, "burn", 4.0)), pulses);
        assertEquals(List.of(new StatusTracker.ExpiredEvent(target, "burn", StatusSpec.EffectKind.DOT, -1L)), expired,
                "the replacement already owns cleanup of the old VFX");
        assertEquals(1, tracker.statusStacks(target, "burn", 20));

        tracker.stepTick(20, pulses, expired);
        assertTrue(pulses.isEmpty());
        assertTrue(expired.isEmpty());
        tracker.stepTick(39, pulses, expired);
        assertTrue(pulses.isEmpty());
        tracker.stepTick(40, pulses, expired);
        assertEquals(List.of(new StatusTracker.PulseEvent(target, secondCaster, "burn", 3.0)), pulses);
        assertEquals(101L, expired.getFirst().vfxInstanceId());
        assertFalse(tracker.activeTargetIds().contains(target));
    }

    @Test
    void pruningLastExpiredShieldPreservesReplacedDotPulseAfterCleanse() {
        var dot = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                20, 20, 2.0, 1, StatusSpec.StackRule.REFRESH, "");
        var shield = new StatusSpec.Entry("ward", StatusSpec.EffectKind.SHIELD,
                20, 20, 10.0, 1, StatusSpec.StackRule.REFRESH, "");
        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> removed = new ArrayList<>();
        tracker.apply(target, caster, dot, 0);
        tracker.apply(target, caster, shield, 0);
        tracker.stepTick(19, pulses, removed);
        assertTrue(pulses.isEmpty());

        tracker.apply(target, UUID.randomUUID(), dot, 20); // Preserve the old DoT's final scheduled pulse.
        int cleansed = tracker.cleanse(target,
                new EffectSpec.CleanseRule("burn", "", StatusSpec.EffectKind.DOT, 1), 20, removed);
        assertEquals(1, cleansed); // Only the expired shield remains in the live status map.
        assertEquals(6.0, tracker.consumeShield(target, 6.0, 20, removed).remainingDamage(), 1e-9);
        assertEquals(List.of(new StatusTracker.ExpiredEvent(target, "ward", StatusSpec.EffectKind.SHIELD, -1)), removed);

        tracker.stepTick(20, pulses, removed);
        assertEquals(List.of(new StatusTracker.PulseEvent(target, caster, "burn", 2.0)), pulses);
        assertFalse(tracker.activeTargetIds().contains(target));
        tracker.stepTick(21, pulses, removed);
        assertTrue(pulses.isEmpty());
    }

    @Test
    void lateDotReplacementStillDrainsDuePulsesButClearCancelsThem() {
        var dot = new StatusSpec.Entry("burn", StatusSpec.EffectKind.DOT,
                12, 4, 2.0, 1, StatusSpec.StackRule.REFRESH, "");
        UUID cleared = UUID.randomUUID();
        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();
        for (UUID id : List.of(target, cleared)) {
            tracker.apply(id, caster, dot, 0);
            tracker.apply(id, caster, dot, 14);
        }
        tracker.consumeById(target, "burn", 0);
        tracker.clearTarget(cleared);

        tracker.stepTick(14, pulses, expired);
        assertEquals(3, pulses.size());
        assertTrue(pulses.stream().allMatch(p -> p.targetUuid().equals(target) && p.damage() == 2.0));
        assertEquals(1, expired.size());
        assertTrue(tracker.activeTargetIds().isEmpty());

        tracker.apply(target, caster, dot, 15);
        tracker.apply(target, caster, dot, 27);
        tracker.clearAll();
        tracker.stepTick(27, pulses, expired);
        assertTrue(pulses.isEmpty());
        assertTrue(expired.isEmpty());
    }

    @Test
    void detonationAdmissionReceivesTheOriginalRuleAndResolvedMarkBeforeConsumption() {
        var mark = new StatusSpec.Entry("runrender:mark", StatusSpec.EffectKind.MARK,
                60, 20, 0.0, 1, StatusSpec.StackRule.REFRESH, "runrender:mark");
        var alias = new StatusSpec.DetonateRule("mark", 1, false, 2.0, 0.0,
                0.0, 0.0, "", List.of(), HitOutcome.Condition.ON_DAMAGE, 10);
        var qualified = new StatusSpec.DetonateRule("runrender:mark", 1, true, 3.0, 0.0,
                0.0, 0.0, "", List.of(), HitOutcome.Condition.ON_DAMAGE, 10);
        var outcome = HitOutcome.of(true, 1.0, false);
        var gate = new CombatTriggerGate();
        var results = new ArrayList<StatusTracker.DetonateResult>();
        tracker.apply(target, caster, mark, 1);
        tracker.attachVfx(target, mark.id(), 211L);

        tracker.evaluateDetonations(target, List.of(alias, qualified), 20, results, (rule, resolved) -> {
            assertEquals("runrender:mark", resolved);
            assertSame(rule.consume() ? qualified : alias, rule);
            assertEquals(1, tracker.markStacks(target, resolved, 20), "the gate runs before consumption");
            return gate.tryBegin(caster, "detonate:" + resolved, rule.trigger(), rule.icdTicks(), outcome, 20);
        });
        assertEquals(1, results.size(), "the second alias cannot consume a mark while its trigger is locked");
        assertEquals(2.0, results.getFirst().bonusDamage());
        gate.end(caster, "detonate:runrender:mark");

        tracker.evaluateDetonations(target, List.of(qualified), 29, results, (rule, resolved) ->
                gate.tryBegin(caster, "detonate:" + resolved, rule.trigger(), rule.icdTicks(), outcome, 29));
        assertTrue(results.isEmpty(), "the qualified rule sees cooldown from the bare rule");
        assertEquals(1, tracker.markStacks(target, mark.id(), 29), "rejection does not consume");

        tracker.evaluateDetonations(target, List.of(qualified), 30, results, (rule, resolved) ->
                gate.tryBegin(caster, "detonate:" + resolved, rule.trigger(), rule.icdTicks(), outcome, 30));
        assertEquals(1, results.size());
        assertEquals(211L, results.getFirst().removedVfxId());
        assertEquals(0, tracker.markStacks(target, mark.id(), 30));
        gate.end(caster, "detonate:runrender:mark");
    }

    @Test
    void dotCatchesUpMissedPulsesAndDetonateSupportsNamespaceFallback() {
        var dot = new StatusSpec.Entry("runrender:burn", StatusSpec.EffectKind.DOT,
                30, 10, 2.0, 1, StatusSpec.StackRule.REFRESH, "");
        tracker.apply(target, caster, dot, 0);

        List<StatusTracker.PulseEvent> pulses = new ArrayList<>();
        List<StatusTracker.ExpiredEvent> expired = new ArrayList<>();
        // Jump from tick 0 straight to tick 25 -> must emit both tick-10 and tick-20 pulses
        tracker.stepTick(25, pulses, expired);
        assertEquals(2, pulses.size());
        assertEquals(2.0, pulses.get(0).damage(), 1e-9);
        assertEquals(2.0, pulses.get(1).damage(), 1e-9);
        assertTrue(expired.isEmpty());

        // Tick 30 emits final tick-30 pulse and expires cleanly
        tracker.stepTick(30, pulses, expired);
        assertEquals(1, pulses.size());
        assertEquals(1, expired.size());

        // Namespace fallback on evaluateDetonations ("electrified" matches "runrender:electrified")
        var mark = new StatusSpec.Entry("runrender:electrified", StatusSpec.EffectKind.MARK,
                60, 20, 0.0, 3, StatusSpec.StackRule.STACK_INTENSITY, "");
        tracker.apply(target, caster, mark, 40);
        tracker.apply(target, caster, mark, 41);
        var detonateRule = new StatusSpec.DetonateRule("electrified", 2, true,
                1.0, 2.0, 0.0, 0.0, "", List.of());
        List<StatusTracker.DetonateResult> detonated = new ArrayList<>();
        tracker.evaluateDetonations(target, List.of(detonateRule), 45, detonated);
        assertEquals(1, detonated.size());
        assertEquals("runrender:electrified", detonated.getFirst().markId());
        assertEquals(2, detonated.getFirst().consumedStacks());
        assertEquals(5.0, detonated.getFirst().bonusDamage(), 1e-9);
        assertEquals(0, tracker.markStacks(target, "runrender:electrified", 45));
    }
}
