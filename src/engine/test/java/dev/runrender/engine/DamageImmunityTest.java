package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.DamageImmunity;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.DamageImmunityTracker;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class DamageImmunityTest {
    private static final String MELEE = "runrender:is_melee";
    private static final String FALL = "minecraft:is_fall";
    private final UUID player = UUID.randomUUID();
    private final DamageImmunityTracker tracker = new DamageImmunityTracker();

    private static SkillSpec skill(String id, String rule) {
        return SkillJsonReader.parseSkill("""
                {"schema_version":2,"stage":{"motion":{"mode":"CASTER_ATTACHED","range":5.0,"horizontal_only":true},"detector":{"shape":"CONE_SWEEP","half_angle_deg":60}},"vfx":{"asset":"test:fx"}%s}
                """.formatted(rule.isEmpty() ? "" : ",\"damage_immunity\":" + rule), id);
    }

    @Test
    void parseOptionalRulesAndRejectInvalidBoundariesOrTag() {
        assertEquals(DamageImmunity.NONE, skill("test:a", "").damageImmunity());
        var both = skill("test:a", """
                {"on_cast":{"duration_ticks":6,"damage_tag":"runrender:is_melee"},
                 "on_incoming_hit":{"health_below":0.3,"cooldown_ticks":100}}
                """).damageImmunity();
        assertEquals(new DamageImmunity.OnCast(6, MELEE), both.onCast());
        assertEquals(new DamageImmunity.OnIncomingHit(0.3, 100, null), both.onIncomingHit());
        for (String invalid : new String[]{"{}", "true", "{\"on_cast\":{}}",
                "{\"on_cast\":{\"duration_ticks\":0}}", "{\"on_cast\":{\"duration_ticks\":1.5}}",
                "{\"on_cast\":{\"duration_ticks\":1,\"damage_tag\":\"Invalid tag\"}}",
                "{\"on_cast\":{\"duration_ticks\":1,\"damage_tags\":\"minecraft:is_fall\"}}",
                "{\"on_incoming_hit\":{\"health_below\":1.1,\"cooldown_ticks\":3}}",
                "{\"on_incoming_hit\":{\"health_below\":0.3,\"cooldown_ticks\":-1}}"}) {
            assertThrows(IllegalArgumentException.class, () -> skill("test:a", invalid), invalid);
        }
    }

    @Test
    void castWindowsOverlapByTagAndExpireOnTheExactTick() {
        tracker.onCast(player, new DamageImmunity.OnCast(6, MELEE), 100);
        assertTrue(protects(MELEE, 100));
        tracker.onCast(player, new DamageImmunity.OnCast(2, MELEE), 101);
        assertFalse(protects(FALL, 101));
        tracker.onCast(player, new DamageImmunity.OnCast(2, null), 102);
        assertTrue(protects(FALL, 103));
        tracker.expire(104);
        assertFalse(protects(FALL, 104));
        assertTrue(protects(MELEE, 105));
        assertFalse(protects(MELEE, 106));
        assertFalse(tracker.withinWindow(UUID.randomUUID(), 102, MELEE, String::equals));
    }

    private boolean protects(String tag, long tick) {
        return tracker.withinWindow(player, tick, tag, String::equals);
    }

    @Test
    void inspectingAOneHitWindowDoesNotSpendItAndItsCounterUsesTheOriginalTargetFilter() {
        TargetFilter playersOnly = TargetFilter.defaultsFor(TargetFilter.Mode.PLAYERS_ONLY);
        var oneHit = new DamageImmunity.OnCast(10, MELEE, 1, DamageImmunity.BlockReaction.NONE);
        tracker.onCast(player, oneHit, 40, playersOnly);
        assertTrue(protects(MELEE, 40));
        assertTrue(protects(MELEE, 41));
        assertFalse(tracker.tryBlockWindow(player, 41, MELEE, 0, String::equals, null).blocked());
        var hit = tracker.tryBlockWindow(player, 41, MELEE, 3, String::equals, null);
        assertTrue(hit.blocked());
        assertEquals(playersOnly, hit.targetFilter());
        assertFalse(protects(MELEE, 41));
        assertThrows(IllegalArgumentException.class, () -> skill("test:a", """
                {"on_cast":{"duration_ticks":6,"block_vfx_asset":"runrender:bad asset"}}
                """));
    }

    @Test
    void endingACastWindowDoesNotRemoveTheOtherPlayersProtection() {
        UUID other = UUID.randomUUID();
        var rule = new DamageImmunity.OnCast(6, null);
        tracker.onCast(player, rule, 100);
        tracker.onCast(other, rule, 100);
        tracker.endWindows(player);
        assertFalse(protects(MELEE, 101));
        assertTrue(tracker.withinWindow(other, 101, FALL, String::equals));
        tracker.endAllWindows();
        assertFalse(tracker.withinWindow(other, 101, FALL, String::equals));
    }

    @Test
    void passiveUsesPreHitHealthAndConsumesOnlyMatchingHitsPerPlayerAndSkill() {
        String rule = """
                {"on_incoming_hit":{"health_below":0.3,"cooldown_ticks":10,"damage_tag":"runrender:is_melee"}}
                """;
        var a = skill("test:a", rule);
        var b = skill("test:b", rule);
        assertFalse(tracker.tryShield(player, a, 20, 6, 20, MELEE, String::equals));
        assertFalse(tracker.tryShield(player, a, 20, 4, 20, FALL, String::equals));
        assertTrue(tracker.tryShield(player, a, 20, 4, 20, MELEE, String::equals));
        assertFalse(tracker.tryShield(player, a, 20, 4, 20, MELEE, String::equals));
        assertTrue(tracker.tryShield(player, b, 21, 4, 20, MELEE, String::equals));
        assertTrue(tracker.tryShield(UUID.randomUUID(), a, 21, 4, 20, MELEE, String::equals));
        tracker.endWindows(player);
        tracker.endAllWindows();
        assertFalse(tracker.tryShield(player, a, 29, 4, 20, MELEE, String::equals));
        tracker.expire(30);
        assertTrue(tracker.tryShield(player, a, 30, 4, 20, MELEE, String::equals));
        tracker.resetCooldowns(player);
        assertTrue(tracker.tryShield(player, a, 30, 4, 20, MELEE, String::equals));
    }

    @Test
    void hitCappedActiveWindowAndEnergyFundedPassiveSupportCounterReactions() {
        var guardSkill = skill("test:guard", """
                {
                  "on_cast": {
                    "duration_ticks": 40,
                    "max_hits": 1,
                    "energy_cost": 15.0,
                    "knockback_radius": 3.5,
                    "knockback_strength": 0.9,
                    "knockback_lift": 0.25,
                    "block_vfx_asset": "runrender:aegis_parry"
                  },
                  "on_incoming_hit": {
                    "health_below": 0.4,
                    "cooldown_ticks": 50,
                    "duration_ticks": 20,
                    "always_active": true,
                    "energy_per_damage": 2.0,
                    "knockback_strength": 0.7
                  }
                }
                """);
        var castRule = guardSkill.damageImmunity().onCast();
        assertEquals(1, castRule.maxHits());
        assertEquals(15.0, castRule.reaction().energyCost(), 1e-9);
        assertTrue(guardSkill.damageImmunity().onIncomingHit().passiveAnywhere());

        tracker.onCast(player, castRule, 100);
        var noEnergy = tracker.tryBlockWindow(player, 105, MELEE, 8.0, String::equals, cost -> false);
        assertFalse(noEnergy.blocked());
        var blocked = tracker.tryBlockWindow(player, 106, MELEE, 8.0, String::equals, cost -> cost == 15.0);
        assertTrue(blocked.blocked());
        assertEquals(15.0, blocked.energySpent(), 1e-9);
        assertEquals(0.9, blocked.reaction().knockbackStrength(), 1e-9);
        assertFalse(tracker.tryBlockWindow(player, 107, MELEE, 8.0, String::equals, cost -> true).blocked());

        var passiveFailed = tracker.tryTriggerPassive(player, guardSkill, 200, 6, 20, MELEE, 5.0, String::equals, cost -> false);
        assertFalse(passiveFailed.blocked());
        var passiveOk = tracker.tryTriggerPassive(player, guardSkill, 200, 6, 20, MELEE, 5.0, String::equals, cost -> cost == 10.0);
        assertTrue(passiveOk.blocked());
        assertEquals(10.0, passiveOk.energySpent(), 1e-9);
        assertTrue(tracker.tryBlockWindow(player, 210, MELEE, 4.0, String::equals, cost -> cost == 8.0).blocked());
    }
}
