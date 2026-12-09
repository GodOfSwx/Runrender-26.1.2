package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetFilter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TargetFilterTest {
    private static String withFilter(String filterJson) {
        return """
                {
                  "schema_version": 2,
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 12.0 },
                    "detector": { "shape": "RAY_CAPSULE" },
                    "effects": { "damage": 2.0 }
                  },
                """ + filterJson + """
                  "vfx": { "asset": "runrender:beam" }
                }
                """;
    }

    @Test
    void defaultsToNonAllyProtectionAndParsesAllModes() {
        SkillSpec def = SkillJsonReader.parseSkill(withFilter(""), "test:default");
        assertEquals(TargetFilter.DEFAULT, def.targetFilter());
        assertEquals(TargetFilter.Mode.NON_ALLY, def.toAimPreviewSpec().targetFilter().mode());

        SkillSpec hostile = SkillJsonReader.parseSkill(
                withFilter("\"target_filter\": {\"mode\": \"HOSTILE_ONLY\"},"), "test:hostile");
        assertEquals(TargetFilter.Mode.HOSTILE_ONLY, hostile.targetFilter().mode());
        assertTrue(hostile.targetFilter().excludeTamed());

        SkillSpec all = SkillJsonReader.parseSkill(
                withFilter("\"target_filter\": {\"mode\": \"ALL_LIVING\", \"exclude_tamed\": true},"), "test:all");
        assertEquals(TargetFilter.Mode.ALL_LIVING, all.targetFilter().mode());
        assertTrue(all.targetFilter().excludeTamed());
        assertFalse(all.targetFilter().excludeArmorStands());

        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(
                withFilter("\"target_filter\": {\"bogus\": true},"), "test:bad"));
    }

    private static TargetFilter.TargetFacts facts(
            boolean self,
            boolean armorStand,
            boolean tamed,
            boolean ownedByCasterOrAlly,
            boolean allied,
            boolean villagerOrPlayerGolem,
            boolean hostile,
            boolean player,
            boolean canHarmPlayer
    ) {
        return new TargetFilter.TargetFacts(
                self, true, armorStand, tamed, ownedByCasterOrAlly,
                allied, villagerOrPlayerGolem, hostile, player, canHarmPlayer);
    }

    @Test
    void nonAllyProtectsSelfPetsAlliesVillagersArmorStandsAndNonPvpPlayers() {
        var f = TargetFilter.DEFAULT;
        // Normal hostile mob -> hit
        assertTrue(f.allows(facts(false, false, false, false, false, false, true, false, false)));
        // Neutral animal -> hit under NON_ALLY
        assertTrue(f.allows(facts(false, false, false, false, false, false, false, false, false)));
        // Self -> excluded
        assertFalse(f.allows(facts(true, false, false, false, false, false, true, false, false)));
        // Armor stand -> excluded
        assertFalse(f.allows(facts(false, true, false, false, false, false, false, false, false)));
        // Allied player / mob -> excluded
        assertFalse(f.allows(facts(false, false, false, false, true, false, false, true, true)));
        // Own or ally tamed pet -> excluded
        assertFalse(f.allows(facts(false, false, true, true, false, false, false, false, false)));
        // Peaceful stranger tamed pet -> excluded when excludeTamed=true
        assertFalse(f.allows(facts(false, false, true, false, false, false, false, false, false)));
        // Enemy tamed pet actively hostile to caster -> hit
        assertTrue(f.allows(facts(false, false, true, false, false, false, true, false, false)));
        // Villager or player-built iron golem -> excluded
        assertFalse(f.allows(facts(false, false, false, false, false, true, false, false, false)));
        // Player when PvP disallowed -> excluded; when allowed and not allied -> hit
        assertFalse(f.allows(facts(false, false, false, false, false, false, false, true, false)));
        assertTrue(f.allows(facts(false, false, false, false, false, false, false, true, true)));
        // Null facts safely rejected
        assertFalse(f.allows(null));
    }

    @Test
    void hostileOnlyAndPlayersOnlyEnforceStrictTargetSets() {
        var hostileOnly = TargetFilter.defaultsFor(TargetFilter.Mode.HOSTILE_ONLY);
        assertTrue(hostileOnly.allows(facts(false, false, false, false, false, false, true, false, false)));
        assertFalse(hostileOnly.allows(facts(false, false, false, false, false, false, false, false, false)));
        assertTrue(hostileOnly.allows(facts(false, false, false, false, false, false, false, true, true)));
        assertFalse(hostileOnly.allows(facts(false, false, false, false, true, false, false, true, true)));

        var playersOnly = TargetFilter.defaultsFor(TargetFilter.Mode.PLAYERS_ONLY);
        assertFalse(playersOnly.allows(facts(false, false, false, false, false, false, true, false, false)));
        assertTrue(playersOnly.allows(facts(false, false, false, false, false, false, false, true, true)));
        assertFalse(playersOnly.allows(facts(false, false, false, false, true, false, false, true, true)));
        assertFalse(playersOnly.allows(facts(false, false, false, false, false, false, false, true, false)));
    }
}
