package dev.runrender.engine;

import dev.runrender.engine.model.GroundAlignmentSpec;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.BallisticMotionMath.Outcome;
import dev.runrender.engine.rules.BallisticMotionMath.StepResult;
import dev.runrender.engine.rules.ProjectileKinematics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class BallisticMotionMathTest {
    private static final BallisticMotionMath.SegmentSweepProbe EMPTY_WORLD = new BallisticMotionMath.SegmentSweepProbe() {
        @Override public boolean isLoaded(double x, double y, double z) { return true; }
        @Override public void sweep(double x0, double y0, double z0, double x1, double y1, double z1,
                                    double hitRadius, ProjectileKinematics.ProbeHit out) {}
    };

    @Test
    void gravityWithStopAtHoverStopsExactlyOneBlockAboveGroundWithoutBlockDetonation() {
        GroundAlignmentSpec ground = GroundAlignmentSpec.hoverLanding(1.0, 0.25, 6.0);
        double flatGroundY = 64.0;
        BallisticMotionMath.GroundProbe flatProbe = (x, refY, z, stepUp, maxDrop) -> flatGroundY;

        // Track block detonation separately to prove stop_at_hover never triggers block explosion above ground.
        int[] blockHits = {0};
        BallisticMotionMath.SegmentSweepProbe floorBlockProbe = new BallisticMotionMath.SegmentSweepProbe() {
            @Override public boolean isLoaded(double x, double y, double z) { return true; }
            @Override public void sweep(double x0, double y0, double z0, double x1, double y1, double z1,
                                        double hitRadius, ProjectileKinematics.ProbeHit out) {
                if (y1 - hitRadius <= flatGroundY) {
                    blockHits[0]++;
                    out.hit = out.isBlock = true;
                    out.x = x1; out.y = flatGroundY; out.z = z1; out.t = 1.0;
                }
            }
        };

        var hitScratch = new ProjectileKinematics.ProbeHit();
        var step = new StepResult();
        double x = 0.0, y = 66.0, z = 0.0;
        double vx = 0.65, vy = 0.30, vz = 0.0;
        Outcome terminal = Outcome.CONTINUE;
        for (int tick = 0; tick < 60 && terminal == Outcome.CONTINUE; tick++) {
            BallisticMotionMath.stepGravity(x, y, z, vx, vy, vz, 0.05, 0.35, ground,
                    flatProbe, floorBlockProbe, hitScratch, step);
            terminal = step.outcome;
            x = step.x; y = step.y; z = step.z;
            vx = step.vx; vy = step.vy; vz = step.vz;
        }

        assertEquals(Outcome.HOVER_LANDED, terminal);
        assertTrue(step.stoppedAtHover);
        assertEquals(flatGroundY + 1.0, y, 1.0e-6);
        assertEquals(0, blockHits[0], "stop_at_hover at 1.0 above ground must hover-stop before reaching ground block");
    }

    @Test
    void hoverCrossingRespectsSteppedTerrainMidTickWithoutTunnelingPastStep() {
        GroundAlignmentSpec ground = GroundAlignmentSpec.hoverLanding(1.0, 1.0, 6.0);
        // Terrain has a +0.6 block step rising at x >= 0.45 inside a single 0.90-block tick.
        BallisticMotionMath.GroundProbe staircase = (x, refY, z, stepUp, maxDrop) -> x < 0.45 ? 64.0 : 64.6;
        var hitScratch = new ProjectileKinematics.ProbeHit();
        var step = new StepResult();

        // Start at y = 65.40 (above 64.0+1.0 = 65.0) moving horizontally & slightly down across the x = 0.45 step.
        // Without sub-stepping, a naive check against y=64+1=65 would let the projectile tunnel straight to x=0.90, y=65.25
        // inside the step's 65.60 hover cushion (or into solid stone).
        BallisticMotionMath.stepGravity(0.0, 65.40, 0.0, 0.90, -0.10, 0.0, 0.05, 0.25,
                ground, staircase, EMPTY_WORLD, hitScratch, step);

        assertEquals(Outcome.HOVER_LANDED, step.outcome);
        assertTrue(step.stoppedAtHover);
        assertTrue(step.x <= 0.68, "Must stop right at the step edge substep instead of tunneling to x=0.90; x=" + step.x);
        assertEquals(64.6 + 1.0, step.y, 1.0e-6);
    }

    @Test
    void gravityClipsOnlyLastSubstepAndRetainsBoundaryContact() {
        var hit = new ProjectileKinematics.ProbeHit();
        var step = new StepResult();
        var probe = new BallisticMotionMath.SegmentSweepProbe() {
            int checks;
            int sweeps;
            @Override public boolean isLoaded(double x, double y, double z) {
                checks++;
                return x <= 0.625;
            }
            @Override public void sweep(double x0, double y0, double z0, double x1, double y1, double z1,
                                        double hitRadius, ProjectileKinematics.ProbeHit out) {
                out.clear();
                assertEquals(Math.min(++sweeps * 0.25, 0.625), x1);
                if (x1 == 0.625) {
                    out.hit = out.isBlock = true;
                    out.t = 1;
                    out.x = x1;
                }
            }
        };
        BallisticMotionMath.stepGravity(0, 0, 0, 1, 0.1, 0, 0.1, 0, 0.625,
                null, null, probe, hit, step);
        assertEquals(Outcome.BLOCK_HIT, step.outcome);
        assertEquals(3, probe.sweeps);
        assertEquals(0.625, step.x);
        assertEquals(0.625, step.segmentTravelled);
        assertEquals(1.0, step.vx);
        int checks = probe.checks;
        BallisticMotionMath.stepGravity(step.x, 0, 0, 1, 0, 0, 0.1, 0, 0,
                null, null, probe, hit, step);
        assertEquals(Outcome.EXPIRED, step.outcome);
        assertEquals(0.625, step.x);
        assertEquals(0, step.segmentTravelled);
        assertEquals(checks, probe.checks);
        assertEquals(3, probe.sweeps);
    }

    @Test
    void gravityDistinguishesAnApexFromExpiryAndKeepsHoverAtRange() {
        var hit = new ProjectileKinematics.ProbeHit();
        var step = new StepResult();
        BallisticMotionMath.stepGravity(0, 1.5, 0, 0, 0.1, 0, 0.1, 0, 0.5,
                null, null, EMPTY_WORLD, hit, step);
        assertEquals(Outcome.CONTINUE, step.outcome);
        assertEquals(0, step.segmentTravelled);
        var hover = GroundAlignmentSpec.hoverLanding(1, 0.25, 6);
        for (double budget : new double[] {0.4, 0.5}) {
            BallisticMotionMath.stepGravity(0, 1.5, 0, 0, 0, 0, 1, 0, budget,
                    hover, (x, y, z, up, down) -> 0, EMPTY_WORLD, hit, step);
            assertEquals(budget == 0.5 ? Outcome.HOVER_LANDED : Outcome.EXPIRED, step.outcome);
            assertEquals(1.5 - budget, step.y, 1e-12);
            assertEquals(budget, step.segmentTravelled, 1e-12);
            assertEquals(budget == 0.5 ? 0 : -1, step.vy);
        }
    }

    @Test
    void arcBezierReachesTargetOrHoverCushionWithoutTunnelingSteppedStaircase() {
        GroundAlignmentSpec ground = GroundAlignmentSpec.hoverLanding(1.0, 0.5, 6.0);
        BallisticMotionMath.GroundProbe stepped = (x, refY, z, stepUp, maxDrop) -> x < 7.0 ? 64.0 : 64.75;
        double[] posScratch = new double[3];
        var hitScratch = new ProjectileKinematics.ProbeHit();
        var step = new StepResult();

        double arcLen = BallisticMotionMath.approximateArcLength(0, 65.5, 0, 10, 64.0, 0, 4.0);
        assertTrue(arcLen > 10.0);

        double s = 0.0;
        double ds = 0.8 / arcLen;
        double x = 0, y = 65.5, z = 0;
        Outcome outcome = Outcome.CONTINUE;
        while (s < 1.0 && outcome == Outcome.CONTINUE) {
            double nextS = Math.min(1.0, s + ds);
            BallisticMotionMath.stepArcSegment(x, y, z, 0, 65.5, 0, 10, 64.0, 0, 4.0,
                    s, nextS, 0.25, ground, stepped, EMPTY_WORLD, hitScratch, posScratch, step);
            outcome = step.outcome;
            x = step.x; y = step.y; z = step.z;
            s = nextS;
        }
        assertEquals(Outcome.HOVER_LANDED, outcome);
        assertTrue(step.stoppedAtHover);
        double expectedGround = x < 7.0 ? 64.0 : 64.75;
        assertEquals(expectedGround + 1.0, y, 1.0e-6);
    }

    @Test
    void steerDirectionRespectsTurnRateLimitAndHandlesOppositeVectorsSafely() {
        double[] out = new double[3];
        // Current +Z, target +X (90 deg away), turn limit 30 deg -> cosine with +Z should be cos(30 deg)
        BallisticMotionMath.steerDirection(0, 0, 1, 1, 0, 0, 30.0, out);
        assertEquals(Math.sin(Math.toRadians(30.0)), out[0], 1.0e-6);
        assertEquals(0.0, out[1], 1.0e-6);
        assertEquals(Math.cos(Math.toRadians(30.0)), out[2], 1.0e-6);

        // Exact 180-deg flip must respect maxTurnDeg (not snap 90 deg) and stay normalized without NaN
        BallisticMotionMath.steerDirection(0, 0, 1, 0, 0, -1, 15.0, out);
        assertTrue(Double.isFinite(out[0]) && Double.isFinite(out[1]) && Double.isFinite(out[2]));
        assertEquals(1.0, Math.hypot(Math.hypot(out[0], out[1]), out[2]), 1.0e-6);
        assertEquals(Math.cos(Math.toRadians(15.0)), out[2], 1.0e-6);
        assertEquals(Math.sin(Math.toRadians(15.0)), Math.hypot(out[0], out[1]), 1.0e-6);

        // Zero turn limit at 180-deg flip must preserve current heading
        BallisticMotionMath.steerDirection(0, 0, 1, 0, 0, -1, 0.0, out);
        assertEquals(0.0, out[0], 1.0e-6);
        assertEquals(0.0, out[1], 1.0e-6);
        assertEquals(1.0, out[2], 1.0e-6);
    }
}
