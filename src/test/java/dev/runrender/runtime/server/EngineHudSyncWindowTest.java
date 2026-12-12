package dev.runrender.runtime.server;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.runtime.network.EnginePayloads;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EngineHudSyncWindowTest {

    @Test
    void dockWindowCentersSelectedSkillWithinSevenSlots() {
        assertEquals(0, EngineHudSync.computeWindowOffset(0, 5, 7));
        assertEquals(0, EngineHudSync.computeWindowOffset(4, 7, 7));
        assertEquals(0, EngineHudSync.computeWindowOffset(0, 11, 7));
        assertEquals(0, EngineHudSync.computeWindowOffset(3, 11, 7));
        assertEquals(2, EngineHudSync.computeWindowOffset(5, 11, 7));
        assertEquals(4, EngineHudSync.computeWindowOffset(10, 11, 7));
    }

    @Test
    void catalogDistinguishesFreeStatsFromExpressionsAndVaryingComboSteps() {
        String skill = """
                {"schema_version":2,"id":"test:stats","energy_cost":"caster.hp * 0.5",
                 "cooldown_ticks":"caster.hp + 2","stage":{"motion":{"mode":"STATIONARY"}},
                 "vfx":{"asset":"test:sample"}}
                """;
        var opt = EngineHudSync.catalogOption(SkillJsonReader.parseSkill(skill));
        assertEquals(new EnginePayloads.SkillOption(opt.skillId(), opt.displayName(), 0.0, 0, 1,
                false, true, true), opt);
        var free = EngineHudSync.catalogOption(SkillJsonReader.parseSkill(
                skill.replace("\"caster.hp * 0.5\"", "0").replace("\"caster.hp + 2\"", "0")));
        assertEquals(new EnginePayloads.SkillOption(free.skillId(), free.displayName(), 0.0, 0, 1), free);

        String combo = """
                {"schema_version":2,"id":"test:combo","energy_cost":15,
                 "stages":[{"id":"a","motion":{"mode":"STRAIGHT"}},{"id":"b","motion":{"mode":"STRAIGHT"}}],
                 "combo_chain":{"steps":[{"stage":"a","energy_cost":7},{"stage":"b","energy_cost":7}]},
                 "vfx":{"asset":"test:sample"}}
                """;
        var fixed = EngineHudSync.catalogOption(SkillJsonReader.parseSkill(combo));
        assertEquals(7.0, fixed.energyCost());
        assertEquals(false, fixed.dynamicEnergyCost());
        var varying = EngineHudSync.catalogOption(SkillJsonReader.parseSkill(
                combo.replace("\"b\",\"energy_cost\":7", "\"b\",\"energy_cost\":0")));
        assertEquals(true, varying.dynamicEnergyCost());
    }

    @Test
    void combatResolverClassifiesStatusVisualBitsAccurately() {
        assertEquals(EnginePayloads.VISUAL_SHIELD_BIT,
                CombatResolver.classifyStatusVisual("runrender:aegis", StatusSpec.EffectKind.SHIELD, Set.of()));
        assertEquals(EnginePayloads.VISUAL_STUN_BIT,
                CombatResolver.classifyStatusVisual("runrender:concuss", StatusSpec.EffectKind.STUN, Set.of()));
        assertEquals(EnginePayloads.VISUAL_FROST_BIT,
                CombatResolver.classifyStatusVisual("runrender:astral_frost", StatusSpec.EffectKind.SLOW, Set.of("frost")));
        assertEquals(EnginePayloads.VISUAL_SHOCK_BIT,
                CombatResolver.classifyStatusVisual("runrender:storm_charge", StatusSpec.EffectKind.MARK, Set.of("storm")));
        assertEquals(EnginePayloads.VISUAL_BURN_BIT,
                CombatResolver.classifyStatusVisual("runrender:solar_ignite", StatusSpec.EffectKind.MARK, Set.of("burn")));
        assertEquals(EnginePayloads.VISUAL_MARK_BIT,
                CombatResolver.classifyStatusVisual("runrender:void_brand", StatusSpec.EffectKind.MARK, Set.of("void")));
        assertEquals(0,
                CombatResolver.classifyStatusVisual("runrender:haste", StatusSpec.EffectKind.HASTE, Set.of()));
    }

    @Test
    void worldVfxCuesSelectsExpectedDecalStylesAndAccents() {
        assertEquals(EnginePayloads.DECAL_FROST_CRACK, WorldVfxCues.decalStyleForSkill("runrender:astral_orbit", false));
        assertEquals(EnginePayloads.DECAL_ARCANE_RUNE, WorldVfxCues.decalStyleForSkill("runrender:chrono_zone", true));
        assertEquals(EnginePayloads.DECAL_CRATER, WorldVfxCues.decalStyleForSkill("runrender:earthshaker", false));
        assertEquals(0xFFB86BFF, WorldVfxCues.accentColorForSkill("runrender:void_singularity"));
        assertEquals(0xFFFFA84D, WorldVfxCues.accentColorForSkill("runrender:earthshaker"));
    }
}
