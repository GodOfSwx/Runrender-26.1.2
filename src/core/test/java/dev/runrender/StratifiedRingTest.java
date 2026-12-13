package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.TrailBuffer;
import dev.runrender.simulation.ParticleSimulator;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.SkillSimulator;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StratifiedRingTest {
    @Test
    void burstSpreadsEverySeedAcrossTheRingWithoutChangingRadiusOrHeight() {
        for (long seed : new long[] {7, 42, -9, 0}) {
            for (int n : new int[] {2, 8, 12, 24}) {
                var legacy = points("RING", n, seed, 64, 0, 1);
                var spread = points("RING_STRATIFIED", n, seed, 64, 0, 1);
                assertEquals(n, spread.length);
                assertGaps(spread);
                for (int i = 0; i < n; i++) {
                    assertEquals(Math.hypot(legacy[i][0], legacy[i][2]), Math.hypot(spread[i][0], spread[i][2]), 1e-12);
                    assertEquals(legacy[i][1], spread[i][1], 0.0);
                }
            }
        }
    }

    @Test
    void sameSeedAndPhaseRepeatExactlyAndDifferentSeedOrPhaseChangeTheRing() {
        var a = points("RING_STRATIFIED", 12, 7, 64, 0, 1);
        var b = points("RING_STRATIFIED", 12, 7, 64, 0, 1);
        assertTrue(Arrays.deepEquals(a, b));
        assertFalse(Arrays.deepEquals(a, points("RING_STRATIFIED", 12, 8, 64, 0, 1)));
        assertFalse(Arrays.deepEquals(a, points("RING_STRATIFIED", 12, 7, 64, 0, 2)));
        assertEquals(1, points("RING_STRATIFIED", 1, 7, 64, 0, 1).length);
    }

    @Test
    void oversubscribedBurstStillUsesOneSectorPerSurvivingPoolSlot() {
        var spread = points("RING_STRATIFIED", 80, 42, 32, 0, 1);
        assertEquals(32, spread.length);
        assertGaps(spread);
    }

    @Test
    void burstKeepsEverySectorWhenFreeAndOldSlotsAreInterleavedAcrossPhases() {
        for (boolean trails : new boolean[]{false, true}) {
            for (int burst : new int[]{8, 16, 17, 30, 32, 33, 47, 512}) {
                assertGaps(fragmentedBurst(burst, trails));
            }
        }
        assertTrue(Arrays.deepEquals(fragmentedBurst(30, true), fragmentedBurst(30, true)));
    }

    @Test
    void holesBeforeTailsBeforeLivePreservesSeededSlotsEpochsAndWraparound() {
        for (String shape : new String[]{"RING", "RING_STRATIFIED"}) {
            for (int burst : new int[]{3, 6, 7, 12, 13, 32, 35}) {
                checkSlotOrder(shape, burst);
            }
        }
    }

    private static void checkSlotOrder(String shape, int burst) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:reuse","phases":{
                  "old":{"duration":3,"elements":[%s,%s,%s,%s,%s]},
                  "show":{"duration":3,"elements":[%s]},
                  "next":{"duration":3,"elements":[%s]}}}
                """.formatted(
                emitter("tail", "POINT", 4, 4, "0.12", true),
                emitter("live", "POINT", 20, 20, "2", false),
                emitter("hole", "POINT", 4, 4, "0.12", false),
                emitter("tail2", "POINT", 2, 2, "0.12", true),
                emitter("hole2", "POINT", 2, 2, "0.12", false),
                emitter("ring", shape, burst, 32, "2", false),
                emitter("next", "POINT", 1, 1, "2", false)));
        var sim = new SkillSimulator(def, SpaceTransform.IDENTITY);
        var out = RenderSnapshot.createDefault();
        var keys = new String[0];
        var values = new double[0];
        // Every slot starts at epoch 1. Six holes, then six trailing-only slots.
        int[] reuse = {24, 25, 26, 27, 30, 31, 0, 1, 2, 3, 28, 29};
        // Stratified reserves distinct pre-burst slots; ordinary overwrites from the cursor.
        int firstLive = shape.equals("RING_STRATIFIED") ? 4 : 30;
        // The seeded height draw is identical between shapes and independent of angular sector.
        var draws = points("RING", burst, 42, Math.max(32, burst), 0, 2);
        int[] epochs = new int[32];
        for (int run = 0; run < 2; run++) {
            if (run > 0) sim.resetAll(); // resets occupancy and cursor, not spawn identity
            for (int i = 0; i < 4; i++) {
                sim.stepPhaseTick(def.phase("old"), 1, i * .05, i * .05, i == 0 ? 0 : .05, keys, values, 0, out);
            }
            for (int i = 0; i < epochs.length; i++) epochs[i]++;
            assertEquals(20, out.particles().count());
            assertEquals(6, out.trails().stripCount());
            sim.stepPhaseTick(def.phase("show"), 2, 0, .15, 0, keys, values, 0, out);
            assertEquals(Math.min(32, 20 + burst), out.particles().count());
            assertEquals(Math.clamp(12 - burst, 0, 6), out.trails().stripCount());
            int[] latest = new int[32];
            Arrays.fill(latest, -1);
            int cursor = 0;
            for (int i = 0; i < burst; i++) {
                int slot = i < reuse.length ? reuse[i] : (firstLive + i - reuse.length) % 32;
                epochs[slot]++;
                latest[slot] = i;
                cursor = (slot + 1) % 32;
            }
            for (int i = 0; i < latest.length; i++) {
                if (latest[i] < 0) continue;
                int p = out.particles().findMatching(i, epochs[i], 2);
                assertTrue(p >= 0, "missing slot " + i);
                assertEquals(draws[latest[i]][1], out.particles().y(p), 0.0);
            }
            int next = burst < reuse.length ? reuse[burst] : cursor;
            sim.stepPhaseTick(def.phase("next"), 3, 0, .15, 0, keys, values, 0, out);
            assertTrue(out.particles().findMatching(next, ++epochs[next], 3) >= 0);
        }
    }

    private static double[][] fragmentedBurst(int burst, boolean trails) {
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ring","phases":{
                  "old":{"duration":3,"elements":[%s,%s,%s]},
                  "show":{"duration":3,"elements":[%s]}
                }}
                """.formatted(
                emitter("a", "POINT", 15, 15, "0.12", trails),
                emitter("older", "POINT", 16, 16, "2", trails),
                emitter("b", "POINT", 1, 1, "0.12", trails),
                emitter("ring", "RING_STRATIFIED", burst, 32, "2", trails)));
        var sim = new SkillSimulator(definition, SpaceTransform.IDENTITY);
        var out = new RenderSnapshot(16, 32, 32, 256, 32, 256, 16);
        var keys = new String[0];
        var values = new double[0];
        for (int i = 0; i < 4; i++) {
            sim.stepPhaseTick(definition.phase("old"), 1, i * .05, i * .05, i == 0 ? 0 : .05, keys, values, 0, out);
        }
        assertEquals(16, out.particles().count());
        assertEquals(trails, out.trails().pointCount() > 0);
        sim.stepPhaseTick(definition.phase("show"), 2, 0, .20, .05, keys, values, 0, out);
        var particles = out.particles();
        int expected = Math.min(burst, 32);
        assertEquals(Math.min(16 + expected, 32), particles.count());
        var points = new double[expected][3];
        int fresh = 0;
        for (int i = 0; i < particles.count(); i++) {
            if (particles.phaseVisit(i) == 2) {
                points[fresh++] = new double[]{particles.x(i), particles.y(i), particles.z(i)};
            }
        }
        assertEquals(expected, fresh, "No slot may be recycled within the retained burst");
        return points;
    }

    private static String emitter(String id, String shape, int burst, int capacity, String life, boolean trails) {
        return """
                {"id":"%s","duration":3,"emit":{"burst":%d,"motion":{"shape":"%s","seed":42,
                "spread":[1,0.15,1],"radialSpeed":2},"particle":{"capacity":%d,"lifetime":%s%s}}}
                """.formatted(id, burst, shape, capacity, life,
                trails ? ",\"trail\":{\"lifetime\":2,\"maxPoints\":8,\"spacing\":0.001}" : "");
    }

    @Test
    void rateOnlyRingKeepsLegacyPositionsAndRadialMotionBitForBit() {
        var old = points("RING", 0, 99, 64, 80, 1);
        var next = points("RING_STRATIFIED", 0, 99, 64, 80, 1);
        assertEquals(4, next.length);
        assertTrue(Arrays.deepEquals(old, next));
    }

    static SkillDefinition.ElementSpec element(String shape, int burst, long seed) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ring","phases":{"show":{"duration":3,"elements":[
                  {"id":"ember","duration":3,"emit":{"burst":%d,"motion":{"shape":"%s","seed":%d,
                  "spread":[1,0.15,1],"radialSpeed":2.0},
                  "particle":{"capacity":128,"lifetime":2}}}]}}}
                """.formatted(burst, shape, seed)).phase("show").elements().getFirst();
    }

    static double[][] points(String shape, int burst, long seed, int pool, double rate, int phase) {
        var e = element(shape, burst, seed);
        var sim = new ParticleSimulator(pool, 2);
        sim.beginTick(phase, 0.0);
        sim.emitForElement(0, phase, e.emitter(), e.material(), 0, 0, 0, 1, 1, 1, 1, 1, rate, 0.05, SpaceTransform.IDENTITY);
        if (rate > 0) sim.beginTick(phase, 0.05);
        var out = new ParticleBuffer(pool, pool);
        sim.exportTo(out, new TrailBuffer(16, 64));
        var coords = new double[out.count()][3];
        for (int i = 0; i < out.count(); i++) coords[i] = new double[]{out.x(i), out.y(i), out.z(i)};
        return coords;
    }

    private static void assertGaps(double[][] coords) {
        double[] angles = Arrays.stream(coords).mapToDouble(p -> Math.atan2(p[2], p[0])).sorted().toArray();
        double sector = (2.0 * Math.PI) / angles.length;
        for (int i = 0; i < angles.length; i++) {
            double next = i == angles.length - 1 ? angles[0] + 2.0 * Math.PI : angles[i + 1];
            double gap = next - angles[i];
            assertTrue(gap >= 0.5 * sector - 1e-12 && gap <= 1.5 * sector + 1e-12,
                    "Out-of-band angular gap: " + gap + " for sector " + sector);
        }
    }
}
