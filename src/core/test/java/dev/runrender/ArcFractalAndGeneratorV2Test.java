package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ArcBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.ArcFractal;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.TerrainSample;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ArcFractalAndGeneratorV2Test {
    @Test
    void midpointDisplacementProducesSharpNonCollinearElbowsAndFixedEndpoints() {
        int segs = 16;
        double[] x = new double[segs + 1];
        double[] y = new double[segs + 1];
        double[] z = new double[segs + 1];
        int[] lo = new int[66];
        int[] hi = new int[66];
        double[] amp = new double[66];
        double[] u = new double[3];
        double[] v = new double[3];

        ArcFractal.subdivideChord(0, 0, 0, 0, 0, 12.0, segs, 0.24, 0.58, 0.35,
                7331L, 0, 1, 0, x, y, z, lo, hi, amp, u, v);

        assertEquals(0.0, x[0], 1e-12);
        assertEquals(0.0, y[0], 1e-12);
        assertEquals(0.0, z[0], 1e-12);
        assertEquals(0.0, x[segs], 1e-12);
        assertEquals(0.0, y[segs], 1e-12);
        assertEquals(12.0, z[segs], 1e-12);

        double maxLateral = 0.0;
        double maxBend = 0.0;
        for (int k = 1; k < segs; k++) {
            maxLateral = Math.max(maxLateral, Math.hypot(x[k], y[k]));
            double ax = x[k] - x[k - 1], ay = y[k] - y[k - 1], az = z[k] - z[k - 1];
            double bx = x[k + 1] - x[k], by = y[k + 1] - y[k], bz = z[k + 1] - z[k];
            double al = Math.hypot(Math.hypot(ax, ay), az);
            double bl = Math.hypot(Math.hypot(bx, by), bz);
            double dot = (ax * bx + ay * by + az * bz) / (al * bl);
            maxBend = Math.max(maxBend, 1.0 - dot);
        }
        assertTrue(maxLateral > 0.6, "Expected distinct lateral fractal elbows, got " + maxLateral);
        assertTrue(maxBend > 0.15, "Expected sharp angular kinks, got max (1-dot)=" + maxBend);

        // Thermal shimmer should drift slightly without jumping to a different channel
        double[] x2 = new double[segs + 1];
        double[] y2 = new double[segs + 1];
        double[] z2 = new double[segs + 1];
        ArcFractal.subdivideChord(0, 0, 0, 0, 0, 12.0, segs, 0.24, 0.58, 0.37,
                7331L, 0, 1, 0, x2, y2, z2, lo, hi, amp, u, v);
        double maxShift = 0.0;
        for (int k = 1; k < segs; k++) {
            maxShift = Math.max(maxShift, Math.hypot(Math.hypot(x2[k] - x[k], y2[k] - y[k]), z2[k] - z[k]));
        }
        assertTrue(maxShift > 1e-4 && maxShift < 0.6, "Expected smooth thermal drift, got " + maxShift);
    }

    @Test
    void surfaceArcStaysNearSphericalShell() {
        int segs = 12;
        double[] x = new double[segs + 1];
        double[] y = new double[segs + 1];
        double[] z = new double[segs + 1];
        int[] lo = new int[66];
        int[] hi = new int[66];
        double[] amp = new double[66];
        double[] u = new double[3];
        double[] v = new double[3];

        double surfR = 2.4;
        ArcFractal.subdivideSurfaceArc(1, 0, 0, 0, 1, 0, surfR, 1.8, segs, 0.24, 0.58, 0.4,
                42L, 0, 2, 0, x, y, z, lo, hi, amp, u, v);
        for (int k = 0; k <= segs; k++) {
            double r = Math.hypot(Math.hypot(x[k], y[k]), z[k]);
            assertTrue(Math.abs(r - surfR) < surfR * 0.12, "Surface node radius drifted: " + r);
        }
    }

    @Test
    void cadenceFollowsFourPhysicalLightningStages() {
        double[] out = new double[4];
        long h = ArcFractal.hash(7331L, 0, 1, 409);

        // Stage 1: Leader growing
        ArcFractal.evaluateCadence(0.08, 0.20, 2, h, out);
        assertTrue(out[0] > 0.2 && out[0] < 0.85, "Leader should be mid-flight: " + out[0]);
        assertTrue(out[2] < 0.85, "Leader heat should stay below return stroke peak");

        // Stage 2: Return stroke peak right after leader finishes
        ArcFractal.evaluateCadence(0.21, 0.20, 2, h, out);
        assertEquals(1.0, out[0], 1e-9);
        assertTrue(out[1] > 0.90, "Return stroke intensity should peak: " + out[1]);
        assertTrue(out[2] > 0.92, "Return stroke heat should be incandescent: " + out[2]);
        assertTrue(out[3] > 1.20, "Return stroke width should briefly expand: " + out[3]);

        // Stage 4: Afterglow cools white core before outer plasma vanishes
        ArcFractal.evaluateCadence(0.84, 0.20, 2, h, out);
        assertEquals(1.0, out[0], 1e-9);
        assertEquals(0.0, out[2], 1e-6, "White core should extinguish in late afterglow");
        assertTrue(out[1] > 0.05, "Colored outer plasma should linger in afterglow");
    }

    @Test
    void generatorEmitsMultiTierBranchesHeatAndSmoothInterpolatedLeader() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:arc_v2_tree",
                  "phases": {
                    "strike": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "bolt",
                          "duration": 2.0,
                          "material": { "color": [0.3, 0.75, 1.0, 1.0], "blend": "ADDITIVE" },
                          "arc": {
                            "distribution": "AXIAL",
                            "arcCount": 2,
                            "segments": 16,
                            "minRadius": 0.2,
                            "maxRadius": 10.0,
                            "width": 0.08,
                            "glowWidth": 4.5,
                            "coreRatio": 0.4,
                            "jitter": 0.25,
                            "roughness": 0.6,
                            "forkChance": 0.95,
                            "branchDepth": 3,
                            "leaderFraction": 0.25,
                            "restrikeCount": 2,
                            "taper": 0.4,
                            "pulseFrequency": 1.0,
                            "seed": 1234
                          }
                        },
                        {
                          "id": "radial",
                          "duration": 2.0,
                          "material": { "color": [0.3, 0.85, 1.0, 1.0], "blend": "ADDITIVE" },
                          "arc": {
                            "distribution": "RADIAL",
                            "arcCount": 3,
                            "segments": 10,
                            "minRadius": 0.1,
                            "maxRadius": 2.0,
                            "forkChance": 0.8,
                            "branchDepth": 2,
                            "pulseFrequency": 2.0,
                            "surfaceFollow": true,
                            "surfaceSpan": 1.4,
                            "surfaceColor": [0.7, 0.3, 1.0],
                            "seed": 77
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        VisualSpec.Arc parsed = (VisualSpec.Arc) def.phases().get("strike").elements().get(0).visual();
        assertEquals(3, parsed.branchDepth());
        assertEquals(0.6, parsed.roughness(), 1e-9);
        assertEquals(0.25, parsed.leaderFraction(), 1e-9);
        assertEquals(2, parsed.restrikeCount());
        assertEquals(0.4, parsed.taper(), 1e-9);

        SkillSession session = SkillSession.create(def, new SpaceTransform.MutableOrigin());
        session.start();
        RenderSnapshot interp = RenderSnapshot.createDefault();

        boolean sawDepth2Plus = false;
        boolean sawGlowRatio = false;
        boolean sawHighHeat = false;
        boolean sawCooling = false;

        for (int step = 0; step < 80; step++) {
            session.tick(0.015);
            session.sample(0.5, interp);
            ArcBuffer ab = interp.arcs();
            for (int s = 0; s < ab.stripCount(); s++) {
                if (ab.branchDepth(s) >= 2) sawDepth2Plus = true;
                if (Math.abs(ab.glowRatio(s) - 4.5f) < 0.05f) sawGlowRatio = true;
                int start = ab.nodeStart(s);
                int len = ab.nodeCount(s);
                for (int k = 0; k < len; k++) {
                    float h = ab.heat(start + k);
                    float a = ab.a(start + k);
                    if (h > 0.88f && a > 0.5f) sawHighHeat = true;
                    if (h < 0.15f && a > 0.05f) sawCooling = true;
                }
            }
        }
        assertTrue(sawDepth2Plus, "Expected recursive branches of depth >= 2");
        assertTrue(sawGlowRatio, "Expected glowRatio preserved through FrameInterpolator");
        assertTrue(sawHighHeat, "Expected incandescent return-stroke heat > 0.88");
        assertTrue(sawCooling, "Expected cooled plasma afterglow with low heat and visible alpha");
    }

    @Test
    void groundDistributionSpreadsHorizontallyAndClimbsSteppedTerrain() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:ground_spread",
                  "phases": {
                    "impact": {
                      "duration": 1.2,
                      "elements": [{
                        "id": "roots",
                        "duration": 1.2,
                        "ground": { "enabled": true, "offsetY": 0.08, "stepUp": 3.0, "maxDrop": 5.0, "alignNormal": false },
                        "material": { "color": [0.3, 0.85, 1.0, 1.0], "blend": "ADDITIVE" },
                        "arc": {
                          "distribution": "GROUND",
                          "arcCount": 8,
                          "segments": 12,
                          "minRadius": 0.2,
                          "maxRadius": 6.5,
                          "jitter": 0.28,
                          "roughness": 0.6,
                          "forkChance": 0.85,
                          "branchDepth": 3,
                          "leaderFraction": 0.25,
                          "restrikeCount": 2,
                          "pulseFrequency": 0.95,
                          "seed": 991
                        }
                      }]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform steppedTerrain = new SpaceTransform() {
            private final MutableOrigin inner = new MutableOrigin();

            @Override public void resolvePoint(dev.runrender.model.CoordSpace s, double[] p, int o) { inner.resolvePoint(s, p, o); }
            @Override public void resolveVector(dev.runrender.model.CoordSpace s, double[] v, int o) { inner.resolveVector(s, v, o); }
            @Override public void resolveBasis(dev.runrender.model.CoordSpace s, double[] b, int o) { inner.resolveBasis(s, b, o); }
            @Override public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = wx > 2.0 ? 2.0 : 0.0; // 2-block stair step at x > 2
                out.normalX = 0.0; out.normalY = 1.0; out.normalZ = 0.0;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, steppedTerrain);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        for (int i = 0; i < 8; i++) {
            session.tick(0.05);
        }
        session.sample(1.0, snap);
        ArcBuffer ab = snap.arcs();
        assertTrue(ab.stripCount() > 8, "Expected main ground roots plus Lichtenberg branches, got " + ab.stripCount());

        boolean sawStairClimb = false;
        boolean sawFlatGround = false;
        for (int s = 0; s < ab.stripCount(); s++) {
            int start = ab.nodeStart(s);
            int len = ab.nodeCount(s);
            for (int k = 0; k < len; k++) {
                double wx = ab.x(start + k);
                double wy = ab.y(start + k);
                if (wx > 2.2) {
                    assertTrue(wy >= 2.05, "Node on elevated step must climb above y=2.0, got y=" + wy);
                    sawStairClimb = true;
                } else if (wx < 1.8) {
                    assertTrue(wy >= 0.05 && wy < 1.5, "Node on lower floor must hug y=0.0, got y=" + wy);
                    sawFlatGround = true;
                }
            }
        }
        assertTrue(sawStairClimb, "Expected ground lightning to spread onto elevated step");
        assertTrue(sawFlatGround, "Expected ground lightning on lower floor");
    }

    @Test
    void groundSpreadClipsAtCliffEdgeAndHidesInMidAir() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:ground_clip",
                  "phases": {
                    "impact": {
                      "duration": 1.2,
                      "elements": [{
                        "id": "roots",
                        "duration": 1.2,
                        "ground": { "enabled": true, "offsetY": 0.06, "stepUp": 2.0, "maxDrop": 3.0, "alignNormal": false, "whenMissing": "HIDE" },
                        "material": { "color": [0.3, 0.85, 1.0, 1.0], "blend": "ADDITIVE" },
                        "arc": {
                          "distribution": "GROUND",
                          "arcCount": 8,
                          "segments": 14,
                          "minRadius": 0.15,
                          "maxRadius": 7.5,
                          "jitter": 0.25,
                          "roughness": 0.6,
                          "forkChance": 0.8,
                          "branchDepth": 2,
                          "leaderFraction": 0.2,
                          "restrikeCount": 1,
                          "pulseFrequency": 0.95,
                          "seed": 555
                        }
                      }]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);

        // 1. Narrow platform (|x| <= 2.5): visible nodes must clip cleanly at the cliff edge
        SpaceTransform narrowPlatform = new SpaceTransform() {
            private final MutableOrigin inner = new MutableOrigin();

            @Override public void resolvePoint(dev.runrender.model.CoordSpace s, double[] p, int o) { inner.resolvePoint(s, p, o); }
            @Override public void resolveVector(dev.runrender.model.CoordSpace s, double[] v, int o) { inner.resolveVector(s, v, o); }
            @Override public void resolveBasis(dev.runrender.model.CoordSpace s, double[] b, int o) { inner.resolveBasis(s, b, o); }
            @Override public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                if (Math.abs(wx) <= 2.5) {
                    out.found = true;
                    out.surfaceY = 0.0;
                    out.normalX = 0.0; out.normalY = 1.0; out.normalZ = 0.0;
                    return true;
                }
                out.reset();
                return false;
            }
        };
        SkillSession platformSession = SkillSession.create(def, narrowPlatform);
        platformSession.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        for (int i = 0; i < 8; i++) platformSession.tick(0.05);
        platformSession.sample(1.0, snap);
        ArcBuffer ab = snap.arcs();
        assertTrue(ab.stripCount() > 0, "Expected arcs on solid platform");
        for (int s = 0; s < ab.stripCount(); s++) {
            int start = ab.nodeStart(s);
            int len = ab.nodeCount(s);
            for (int k = 0; k < len; k++) {
                if (ab.a(start + k) > 1e-4f) {
                    assertTrue(Math.abs(ab.x(start + k)) <= 2.55,
                            "Visible node must never float past cliff edge into mid-air, got x=" + ab.x(start + k));
                }
            }
        }

        // 2. Pure mid-air (no surface anywhere): must emit zero ground spread strips
        SpaceTransform midAir = new SpaceTransform() {
            private final MutableOrigin inner = new MutableOrigin();

            @Override public void resolvePoint(dev.runrender.model.CoordSpace s, double[] p, int o) { inner.resolvePoint(s, p, o); }
            @Override public void resolveVector(dev.runrender.model.CoordSpace s, double[] v, int o) { inner.resolveVector(s, v, o); }
            @Override public void resolveBasis(dev.runrender.model.CoordSpace s, double[] b, int o) { inner.resolveBasis(s, b, o); }
            @Override public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.reset();
                return false;
            }
        };
        SkillSession airSession = SkillSession.create(def, midAir);
        airSession.start();
        for (int i = 0; i < 8; i++) airSession.tick(0.05);
        airSession.sample(1.0, snap);
        assertEquals(0, snap.arcs().stripCount(), "Ground spread must not spawn in mid-air without a surface");
    }

    @Test
    void axialSkyBoltWithGroundOffsetLandsFlushOnSurfaceWhenCastAboveGround() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:sky_contact",
                  "phases": {
                    "strike": {
                      "duration": 0.5,
                      "elements": [{
                        "id": "bolt",
                        "duration": 0.45,
                        "path": { "kind": "POINT", "space": "WORLD", "offset": [0.0, 0.0, 0.0] },
                        "baseRotationDeg": [-90, 0, 0],
                        "ground": { "enabled": true, "offsetY": 16.0, "stepUp": 4.0, "maxDrop": 12.0, "alignNormal": false, "whenMissing": "ORIGINAL" },
                        "material": { "color": [0.3, 0.8, 1.0, 1.0], "blend": "ADDITIVE" },
                        "arc": {
                          "distribution": "AXIAL",
                          "arcCount": 1,
                          "segments": 16,
                          "minRadius": 0.0,
                          "maxRadius": 16.0,
                          "forkChance": 0.0,
                          "leaderFraction": 0.14,
                          "pulseFrequency": 2.25,
                          "seed": 7331
                        }
                      }]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform hoveringOverFloor = new SpaceTransform() {
            private final MutableOrigin inner = new MutableOrigin();
            { inner.set(0.0, 4.0, 0.0, 0.0); } // cast while hovering 4 blocks above floor at y=0

            @Override public void resolvePoint(dev.runrender.model.CoordSpace s, double[] p, int o) { inner.resolvePoint(s, p, o); }
            @Override public void resolveVector(dev.runrender.model.CoordSpace s, double[] v, int o) { inner.resolveVector(s, v, o); }
            @Override public void resolveBasis(dev.runrender.model.CoordSpace s, double[] b, int o) { inner.resolveBasis(s, b, o); }
            @Override public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                if (refY >= 0.0 && refY - 0.0 <= maxDrop) {
                    out.found = true;
                    out.surfaceY = 0.0;
                    out.normalX = 0.0; out.normalY = 1.0; out.normalZ = 0.0;
                    return true;
                }
                out.reset();
                return false;
            }
        };
        SkillSession session = SkillSession.create(def, hoveringOverFloor);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        // Verify stability across 8 consecutive ticks (including early leader ticks at 0.01..0.05s)
        // so ground.offsetY=16 > maxDrop=12 never oscillates back to floor on substep 2+.
        for (int t = 0; t < 8; t++) {
            session.tick(0.02);
            session.sample(1.0, snap);
            ArcBuffer ab = snap.arcs();
            assertEquals(1, ab.stripCount());
            int start = ab.nodeStart(0);
            assertEquals(16.0, ab.y(start), 1e-6, "Top of sky bolt must stay locked at surfaceY + 16 on tick " + t);
        }
        ArcBuffer ab = snap.arcs();
        int start = ab.nodeStart(0);
        int last = start + ab.nodeCount(0) - 1;
        assertEquals(16.0, ab.y(start), 1e-6, "Top of sky bolt must start at surfaceY + 16");
        assertEquals(0.0, ab.y(last), 1e-6, "Bottom tip of sky bolt must touch exact surfaceY with zero gap");
        assertEquals(0.0, ab.x(last), 1e-6);
        assertEquals(0.0, ab.z(last), 1e-6);
    }

    @Test
    void fastGroundSpreadStartsFromCenterInsteadOfPoppingFullLengthAtHighFrequency() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:ground_leader_seq",
                  "phases": {
                    "strike": {
                      "duration": 0.5,
                      "elements": [{
                        "id": "spread",
                        "duration": 0.36,
                        "material": { "color": [0.3, 0.85, 1.0, 1.0], "blend": "ADDITIVE" },
                        "arc": {
                          "distribution": "GROUND",
                          "arcCount": 8,
                          "segments": 14,
                          "minRadius": 0.0,
                          "maxRadius": 7.5,
                          "forkChance": 0.5,
                          "branchDepth": 2,
                          "leaderFraction": 0.40,
                          "pulseFrequency": 2.75,
                          "seed": 4201
                        }
                      }]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SkillSession session = SkillSession.create(def, new SpaceTransform.MutableOrigin());
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        // At t = 0.02s (early leader), bolts should still be near origin (< 4.5 blocks), not popped to 7.5 blocks
        session.tick(0.02);
        session.sample(1.0, snap);
        double earlyMaxR = maxVisibleHorizontalRadius(snap.arcs());

        // At t = 0.18s (post-leader full reach), bolts should have raced outward past 5.0 blocks
        for (int i = 0; i < 8; i++) session.tick(0.02);
        session.sample(1.0, snap);
        double fullMaxR = maxVisibleHorizontalRadius(snap.arcs());

        assertTrue(earlyMaxR > 0.2 && earlyMaxR < 4.5,
                "Expected ground spread still growing near center at 0.02s, got maxR=" + earlyMaxR);
        assertTrue(fullMaxR > earlyMaxR + 2.0,
                "Expected ground spread to extend outward over time (early=" + earlyMaxR + ", full=" + fullMaxR + ")");
    }

    private static double maxVisibleHorizontalRadius(ArcBuffer ab) {
        double maxR = 0.0;
        for (int s = 0; s < ab.stripCount(); s++) {
            int start = ab.nodeStart(s);
            int len = ab.nodeCount(s);
            for (int k = 0; k < len; k++) {
                if (ab.a(start + k) > 1e-3f) {
                    maxR = Math.max(maxR, Math.hypot(ab.x(start + k), ab.z(start + k)));
                }
            }
        }
        return maxR;
    }

    @Test
    void rejectsOutOfRangeV2ArcParameters() {
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:bad_arc",
                  "phases": { "p": { "duration": 1.0, "elements": [{ "id": "a", "arc": { "branchDepth": 5 } }] } }
                }
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:bad_arc2",
                  "phases": { "p": { "duration": 1.0, "elements": [{ "id": "a", "arc": { "roughness": 0.1 } }] } }
                }
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:bad_arc3",
                  "phases": { "p": { "duration": 1.0, "elements": [{ "id": "a", "arc": { "leaderFraction": 0.9 } }] } }
                }
                """));
    }
}
