package dev.runrender.engine;

import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.engine.rules.SkillChargeTracker;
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
}
