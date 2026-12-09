package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.ChainResolver.StrikeEvent;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.engine.rules.TargetSelector.Candidate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ElectricOrbPulseTest {
    private static DetectorSpec.ChainSpec defaultChain() {
        return new DetectorSpec.ChainSpec(
                2.0, 0.5, 1,
                "runrender:electric_orb_arc",
                "runrender:electric_orb_chain_arc"
        );
    }

    private static Candidate cand(int id, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return new Candidate(id, minX, minY, minZ, maxX, maxY, maxZ, 1.0, false, 0, false);
    }

    @Test
    void parsesTerrainFollowPulseAndChainJsonAsInstantCast() {
        String json = """
                {
                  "schema_version": 2,
                  "display_name": "Electric Orb",
                  "cooldown_ticks": 30,
                  "energy_cost": 20.0,
                  "stage": {
                    "motion": {
                      "mode": "TERRAIN_FOLLOW",
                      "speed_per_tick": 0.25,
                      "max_range": 25.0,
                      "hit_radius": 0.5,
                      "launch_forward_offset": 1.25,
                      "ground": { "hover_height": 1.0, "step_up": 0.25, "max_drop": 6.0 }
                    },
                    "detector": {
                      "shape": "POINT_SPHERE",
                      "radius": 2.5,
                      "chain": { "range": 2.0, "damage_multiplier": 0.5, "max_hops": 1 }
                    },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 100, "interval_ticks": 10 },
                    "effects": { "damage": 6.0, "knockback_strength": 0.12 }
                  },
                  "vfx": {
                    "asset": "runrender:electric_orb",
                    "release_signal": "release",
                    "hit_signal": "hit",
                    "tail_seconds": 1.2
                  }
                }
                """;
        SkillSpec spec = SkillJsonReader.parseSkill(json, "runrender:electric_orb");
        assertInstanceOf(SkillMotionSpec.TerrainFollow.class, spec.entryStage().motion());
        assertEquals(AimPreviewSpec.PreviewTrajectory.TERRAIN_FOLLOW, spec.toAimPreviewSpec().trajectory());
        assertFalse(spec.charge().requiresHold());
        assertEquals(25.0, spec.summaryRange(), 1.0e-9);
        assertEquals(5.0, spec.maxFlightSeconds(), 1.0e-9);
        assertEquals(2.5, spec.entryStage().detector().radius(), 1.0e-9);
        assertEquals(3.0, spec.summaryDamageMin(), 1.0e-9);
        assertEquals(6.0, spec.summaryDamageMax(), 1.0e-9);
    }

    @Test
    void directShockUsesRadiusAndChainsAtHalfDamageWithinRange() {
        List<Candidate> targets = List.of(
                cand(1, 2.40, 0.0, -0.3, 3.00, 1.8, 0.3),
                cand(2, 4.95, 0.0, -0.3, 5.55, 1.8, 0.3),
                cand(3, 7.70, 0.0, -0.3, 8.30, 1.8, 0.3)
        );
        List<StrikeEvent> events = new ArrayList<>();
        ChainResolver.resolvePulseAndChain(0.0, 0.9, 0.0, 2.5, 6.0, defaultChain(),
                TargetConditionSpec.DEFAULT, targets, (x0, y0, z0, x1, y1, z1) -> true, events);

        assertEquals(2, events.size());
        assertEquals(new StrikeEvent(1, -1, 6.0, false, 0), events.get(0));
        assertEquals(new StrikeEvent(2, 1, 3.0, true, 1), events.get(1));
    }

    @Test
    void directHitMobIsNotDoubleShockedByChainJump() {
        List<Candidate> targets = List.of(
                cand(1, 1.0, 0.0, -0.3, 1.6, 1.8, 0.3),
                cand(2, 2.0, 0.0, -0.3, 2.6, 1.8, 0.3)
        );
        List<StrikeEvent> events = new ArrayList<>();
        ChainResolver.resolvePulseAndChain(0.0, 0.9, 0.0, 2.5, 6.0, defaultChain(),
                TargetConditionSpec.DEFAULT, targets, (x0, y0, z0, x1, y1, z1) -> true, events);

        assertEquals(2, events.size());
        assertFalse(events.get(0).isChain());
        assertFalse(events.get(1).isChain());
        assertEquals(6.0, events.get(0).damage(), 1.0e-9);
        assertEquals(6.0, events.get(1).damage(), 1.0e-9);
    }

    @Test
    void blockedLineOfSightStopsDirectShockAndChain() {
        List<Candidate> targets = List.of(
                cand(1, 1.5, 0.0, -0.3, 2.1, 1.8, 0.3),
                cand(2, 2.6, 0.0, -0.3, 3.2, 1.8, 0.3)
        );
        List<StrikeEvent> events = new ArrayList<>();
        ChainResolver.resolvePulseAndChain(0.0, 0.9, 0.0, 2.5, 6.0, defaultChain(),
                TargetConditionSpec.DEFAULT, targets, (x0, y0, z0, x1, y1, z1) -> x1 < 2.0, events);

        assertEquals(1, events.size());
        assertEquals(1, events.getFirst().targetId());
    }
}
