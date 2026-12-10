package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.CloneSelfSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StageCloneRuleTest {
    private static String skill(String rule, String mode) {
        return """
            {"schema_version":2,"id":"runrender:clone_test","cooldown_ticks":5,
             "stage":{"motion":%s%s},"vfx":{"asset":"runrender:prism_javelin"}}
            """.formatted(mode, rule == null ? "" : ",\"clone_self\":" + rule);
    }

    private static final String STRAIGHT = """
            {"mode":"STRAIGHT","speed_per_tick":1,"max_range":4,"hit_radius":0.2,"pierce_entities":true}
            """;

    @Test void strictRulesAndOldSkills() {
        assertEquals(CloneSelfSpec.NONE, SkillJsonReader.parseSkill(skill(null, STRAIGHT)).entryStage().cloneSelf());
        var rule = SkillJsonReader.parseSkill(skill("{\"every_distance\":2.5,\"every_ticks\":3}", STRAIGHT)).entryStage().cloneSelf();
        assertEquals(1, rule.maxClones());
        assertFalse(rule.due(0, 0, 8)); // birth/transition tick
        assertTrue(rule.due(1, 2, 8)); // multiple thresholds crossed: a single due event
        assertFalse(rule.due(2, 8, 8.1));
        assertTrue(rule.due(3, 8.1, 8.2)); // cadence OR distance
        for (String bad : new String[]{"null", "{}", "{\"every_ticks\":0}", "{\"every_ticks\":1.1}",
                "{\"every_distance\":0.124}", "{\"every_ticks\":1,\"max_clones\":9}", "{\"every_ticks\":1201}",
                "{\"every_distance\":1025}", "{\"every_ticks\":1,\"typo\":1}"}) {
            assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(skill(bad, STRAIGHT)), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(skill("{\"every_ticks\":1}", "{\"mode\":\"STATIONARY\"}")));
    }

    @Test void liveFlightContinuesWithIndependentPierceHistoryAndRemainingRange() {
        var spec = (SkillMotionSpec.Straight) SkillJsonReader.parseSkill(skill(null, STRAIGHT)).entryStage().motion();
        var parent = ProjectileKinematics.launch(2, 10, 0, 1, 0, 0, spec);
        var hit = new ProjectileKinematics.ProbeHit();
        class Probe implements ProjectileKinematics.HitProbe {
            int entity = 5, hits;
            public boolean isLoaded(double x,double y,double z) { return true; }
            public void sweepSegment(double x,double y,double z,double xx,double yy,double zz,double r,ProjectileKinematics.ProbeHit out) {
                out.pierceEntity(entity, xx, yy, zz);
            }
            public void onPierce(int id,double x,double y,double z) { hits++; }
        }
        Probe probe = new Probe();
        assertNull(parent.step(probe, hit));
        assertEquals(1, probe.hits);
        var child = parent.fork();
        assertEquals(parent.steps(), child.steps());
        child.steerDirection(0,0,1);
        assertNull(parent.step(probe, hit));
        assertNull(child.step(probe, hit));
        assertEquals(1, probe.hits, "both remember the pre-fork hit");
        assertNotEquals(parent.z(), child.z());
        probe.entity = 8;
        assertNull(parent.step(probe, hit));
        assertNull(child.step(probe, hit));
        assertEquals(3, probe.hits, "new hits belong to each sibling");
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, parent.step(probe, hit).kind());
        assertEquals(ProjectileKinematics.Terminal.EXPIRED, child.step(probe, hit).kind());
        assertThrows(IllegalStateException.class, child::fork);
    }

    @Test void cadenceAndAmplifiersContinueWithoutBranchAliasing() {
        var cadence = new SkillArchetypeMath.PulseCadence(11, 8, 3);
        assertTrue(cadence.tryPulse(11));
        var copy = cadence.fork();
        assertFalse(copy.tryPulse(12));
        assertTrue(cadence.tryPulse(14));
        assertTrue(copy.tryPulse(14));
        assertTrue(copy.isExpired(19));
        var original = StageContext.root(UUID.randomUUID(), .7, 30).advance(UUID.randomUUID(), true).withMultiplied(2,3,4);
        var child = original.forClone();
        assertEquals(original.castId(), child.castId());
        assertEquals(original.triggerTargetId(), child.triggerTargetId());
        assertEquals(original.spawnDepth() + 1, child.spawnDepth());
        assertEquals(2, child.damageMultiplier());
        assertEquals(3, child.speedMultiplier());
        assertEquals(4, child.radiusMultiplier());
        assertFalse(original.cloneDescendant());
        assertTrue(child.advance(null, false).withMultiplied(.5,.5,.5).cloneDescendant());
    }
}
