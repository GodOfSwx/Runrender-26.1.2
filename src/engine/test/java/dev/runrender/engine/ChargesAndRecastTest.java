package dev.runrender.engine;

import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.engine.rules.SkillChargeTracker;
import dev.runrender.engine.rules.StatusTracker;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ChargesAndRecastTest {
    @Test
    void multiChargeRecoversIncrementallyAndRespectsCooldownReduction() {
        var tracker = new SkillChargeTracker();
        UUID caster = UUID.randomUUID();
        String skill = "test:multi";

        assertEquals(2, tracker.availableCharges(caster, skill, 2, 40, 100L));
        assertTrue(tracker.tryConsumeCharge(caster, skill, 2, 40, 100L));
        assertEquals(1, tracker.availableCharges(caster, skill, 2, 40, 100L));
        assertEquals(0L, tracker.castCooldownRemainingTicks(caster, skill, 2, 40, 100L));
        assertEquals(40L, tracker.rechargeRemainingTicks(caster, skill, 2, 40, 100L));

        assertTrue(tracker.tryConsumeCharge(caster, skill, 2, 40, 110L));
        assertEquals(0, tracker.availableCharges(caster, skill, 2, 40, 110L));
        assertFalse(tracker.tryConsumeCharge(caster, skill, 2, 40, 110L));
        assertEquals(30L, tracker.castCooldownRemainingTicks(caster, skill, 2, 40, 110L));

        tracker.reduceCooldown(caster, skill, 2, 40, 35, 110L);
        assertEquals(1, tracker.availableCharges(caster, skill, 2, 40, 110L));
        assertEquals(35L, tracker.rechargeRemainingTicks(caster, skill, 2, 40, 110L));

        // E-H6: Read-only queries at future ticks must not mutate recharge progress or consume cooldown early.
        assertEquals(2, tracker.availableCharges(caster, skill, 2, 40, 200L));
        assertEquals(0L, tracker.rechargeRemainingTicks(caster, skill, 2, 40, 200L));
        assertEquals(1, tracker.availableCharges(caster, skill, 2, 40, 110L));
        assertEquals(35L, tracker.rechargeRemainingTicks(caster, skill, 2, 40, 110L));

        assertEquals(2, tracker.availableCharges(caster, skill, 2, 40, 145L));
        var changed = new java.util.ArrayList<UUID>();
        tracker.tick(145L, changed);
        assertEquals(1, changed.size());
        assertEquals(caster, changed.getFirst());
        tracker.tick(146L, changed);
        assertTrue(changed.isEmpty(), "Completed charge entries must prune after final tick notification");
    }

    @Test
    void positivePenaltyNeverShortensAnAlreadyLongCooldown() {
        var tracker = new SkillChargeTracker();
        UUID caster = UUID.randomUUID();
        var statuses = new StatusTracker();
        var slow = new StatusSpec.Entry("test:chill", StatusSpec.EffectKind.SLOW, 20, 1, 0.1, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, null, null,
                new StatModifiersSpec(0, 0, 0, -0.5, 0));
        statuses.apply(caster, caster, slow, 100);
        int cooldown = statuses.effectiveCooldownTicks(caster, 4800, 100);
        assertEquals(9600, cooldown);
        assertTrue(tracker.tryConsumeCharge(caster, "test:slow", 1, cooldown, 100));
        tracker.adjustCooldown(caster, "test:slow", 1, cooldown, 10, 101);
        assertEquals(9599, tracker.castCooldownRemainingTicks(caster, "test:slow", 1, cooldown, 101));
        assertFalse(tracker.tryConsumeCharge(caster, "test:slow", 1, 4800, 6101));
        assertTrue(tracker.tryConsumeCharge(caster, "test:slow", 1, 4800, 9700));

        // Ordinary positive penalties still stop at the existing 300-second ceiling.
        assertTrue(tracker.tryConsumeCharge(caster, "test:normal", 1, 5990, 10000));
        tracker.adjustCooldown(caster, "test:normal", 1, 5990, 30, 10001);
        assertEquals(6000, tracker.rechargeRemainingTicks(caster, "test:normal", 1, 5990, 10001));
    }

    @Test
    void recastTrackerEnforcesMinDelayAndExpiryWindow() {
        var tracker = new RecastTracker();
        UUID caster = UUID.randomUUID();
        String skill = "test:zone";
        RecastSpec spec = new RecastSpec(true, 40, 5, 0.0, true, "");

        tracker.arm(caster, skill, 77L, 105L, 140L, spec);
        assertEquals(RecastTracker.Status.TOO_EARLY, tracker.tryConsume(caster, skill, 102L).status());
        assertTrue(tracker.isArmed(caster, skill, 102L));

        assertEquals(RecastTracker.Status.READY, tracker.peek(caster, skill, 105L).status());
        assertTrue(tracker.isArmed(caster, skill, 105L), "preflight must not consume the recast");
        var ready = tracker.tryConsume(caster, skill, 105L);
        assertEquals(RecastTracker.Status.READY, ready.status());
        assertEquals(77L, ready.activeId());
        assertFalse(tracker.isArmed(caster, skill, 106L));
    }

    @Test
    void equalRecastBoundsAllowExactlyOneTick() {
        var tracker = new RecastTracker();
        UUID caster = UUID.randomUUID();
        String skill = "test:zone";
        var spec = new RecastSpec(true, 5, 5, 0.0, true, "");
        tracker.arm(caster, skill, 77L, 105L, 105L, spec);
        assertEquals(RecastTracker.Status.TOO_EARLY, tracker.peek(caster, skill, 104L).status());
        assertEquals(RecastTracker.Status.READY, tracker.peek(caster, skill, 105L).status());
        assertEquals(0, tracker.remainingTicks(caster, skill, 105L));
        assertEquals(77L, tracker.tryConsume(caster, skill, 105L).activeId());
        assertFalse(tracker.isArmed(caster, skill, 105L));

        tracker.arm(caster, skill, 78L, 105L, 105L, spec);
        assertEquals(RecastTracker.Status.NOT_ARMED, tracker.peek(caster, skill, 106L).status());
        tracker.arm(caster, skill, 79L, 105L, 104L, spec);
        assertFalse(tracker.isArmed(caster, skill, 104L));
    }
}
