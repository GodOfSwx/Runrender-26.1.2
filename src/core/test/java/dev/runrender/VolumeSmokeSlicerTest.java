package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.VolumeBuffer;
import dev.runrender.presentation.VolumeSlicer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class VolumeSmokeSlicerTest {
    @Test
    void slicesSmokePlumeWithValidColorsAndBackToFrontDepthOrder() throws IOException {
        String json;
        try (InputStream in = VolumeSmokeSlicerTest.class.getResourceAsStream("/vdf/smoke_plume.vdf.json")) {
            assertNotNull(in);
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        SkillDefinition def = VdfJsonReader.load(json);
        SkillSession session = SkillSession.create(def);
        session.start();
        for (int i = 0; i < 10; i++) session.tick(0.05);

        VolumeBuffer vb = session.currentSnapshot().volumes();
        assertEquals(1, vb.count());

        VolumeSlicer slicer = new VolumeSlicer();
        VolumeSlicer.QuadOutput outA = new VolumeSlicer.QuadOutput(256);
        double camX = 3.0, camY = 1.5, camZ = 4.0;
        slicer.sliceInto(vb, camX, camY, camZ, outA);
        assertTrue(outA.quadCount() > 16, "Expected non-trivial volumetric smoke quads");

        // Verify valid colors/alphas and non-increasing distance to camera across emitted slice centers
        double firstDistSq = quadCenterDistSq(outA, 0, camX, camY, camZ);
        double lastDistSq = quadCenterDistSq(outA, outA.quadCount() - 1, camX, camY, camZ);
        assertTrue(firstDistSq >= lastDistSq - 0.1,
                "First emitted slice should be farthest from camera (back-to-front)");

        for (int v = 0; v < outA.quadCount() * 4; v++) {
            assertTrue(Float.isFinite(outA.vx(v)) && Float.isFinite(outA.vy(v)) && Float.isFinite(outA.vz(v)));
            assertTrue(outA.vr(v) >= 0f && outA.vr(v) <= 1f);
            assertTrue(outA.vg(v) >= 0f && outA.vg(v) <= 1f);
            assertTrue(outA.vb(v) >= 0f && outA.vb(v) <= 1f);
            assertTrue(outA.va(v) >= 0f && outA.va(v) <= 1f);
        }

        // Advance time and ensure drift changes smoke density field
        double totalAlphaA = sumAlpha(outA);
        for (int i = 0; i < 15; i++) session.tick(0.05);
        VolumeSlicer.QuadOutput outB = new VolumeSlicer.QuadOutput(256);
        slicer.sliceInto(session.currentSnapshot().volumes(), camX, camY, camZ, outB);
        assertTrue(outB.quadCount() > 16);
        double totalAlphaB = sumAlpha(outB);
        assertNotEquals(totalAlphaA, totalAlphaB, 1e-3);
    }

    private static double sumAlpha(VolumeSlicer.QuadOutput out) {
        double sum = 0.0;
        for (int v = 0; v < out.quadCount() * 4; v++) sum += out.va(v);
        return sum;
    }

    @Test
    void sortsMultipleSmokeVolumesFarthestFirstAcrossAllShapes() {
        VolumeBuffer buffer = new VolumeBuffer(4);
        VisualSpec.VolumeSmoke sphere = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.SPHERE, 1.0, 2.0, 1.5, 0.9, 0.5, 0.2,
                6, 5, new Vec3(0, 0.3, 0), 0.3, Curve.ONE, Curve.ONE,
                new Vec3(1, 0.8, 0.6), new Vec3(0.4, 0.4, 0.5));
        VisualSpec.VolumeSmoke cyl = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.CYLINDER, 0.9, 1.8, 1.5, 0.9, 0.5, 0.2,
                6, 5, Vec3.ZERO, 0.2, Curve.ONE, Curve.ONE,
                Vec3.ONE, new Vec3(0.5, 0.5, 0.5));
        VisualSpec.VolumeSmoke box = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.BOX, 0.9, 1.8, 1.5, 0.9, 0.5, 0.2,
                6, 5, Vec3.ZERO, 0.2, Curve.ONE, Curve.ONE,
                Vec3.ONE, new Vec3(0.5, 0.5, 0.5));
        VisualSpec.VolumeSmoke funnel = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.FUNNEL, 1.2, 3.6, 1.7, 1.3, 0.6, 0.3,
                8, 7, new Vec3(0, 0.6, 0), 0.5, Curve.ONE, Curve.ONE,
                new Vec3(0.8, 0.95, 1.0), new Vec3(0.35, 0.48, 0.60), 4.5);

        double[] id = new double[9];
        Orientation.setIdentity(id, 0);
        // Near at z=2, far at z=-8
        buffer.add(0, 1, sphere, 0, 0, 2, 1, 1, 1, id, 0, 0.5, 0.4);
        buffer.add(1, 1, cyl, 0, 0, -8, 1, 1, 1, id, 0, 0.5, 0.4);
        buffer.add(2, 1, box, 0, 0, -3, 1, 1, 1, id, 0, 0.5, 0.4);
        buffer.add(3, 1, funnel, 2, 0, -1, 1, 1, 1, id, 0, 0.5, 0.4);

        VolumeSlicer slicer = new VolumeSlicer();
        VolumeSlicer.QuadOutput out = new VolumeSlicer.QuadOutput(512);
        slicer.sliceInto(buffer, 0, 0, 8, out);

        assertTrue(out.quadCount() > 30);
        // Very first quad must come from far cylinder near z=-8, last quad near z=+2
        assertTrue(out.vz(0) < -4.0f, "Farthest volume should be emitted first");
        assertTrue(out.vz((out.quadCount() - 1) * 4) > 0.0f, "Nearest volume should be emitted last");
        var bounded = new VolumeSlicer.QuadOutput(256);
        slicer.sliceInto(buffer, 0, 0, 8, bounded, 17);
        assertEquals(17, bounded.quadCount());
        for (int i = 0; i < 17 * 4; i++) assertEquals(out.vz(i), bounded.vz(i));
        slicer.sliceInto(buffer, 0, 0, 8, bounded, 0);
        assertEquals(0, bounded.quadCount());
        slicer.sliceInto(buffer, 8, 8, 8, bounded, 1);
        assertEquals(1, bounded.quadCount());
    }

    @Test
    void overflowSlicesOnlyTheUnrenderedSuffixAtLowerDetail() {
        var smoke = new VisualSpec.VolumeSmoke(VisualSpec.VolumeSmoke.Shape.SPHERE,
                1.0, 2.0, 1.5, 0.9, 0.5, 0.2, 12, 9, Vec3.ZERO, 0.3, Curve.ONE, Curve.ONE, Vec3.ONE, Vec3.ONE);
        double[] identity = new double[9];
        Orientation.setIdentity(identity, 0);
        var both = new VolumeBuffer(2);
        both.add(0, 1, smoke, 0, 0, 3, 1, 1, 1, identity, 0, 0.5, 0.4);
        both.add(1, 1, smoke, 0, 0, 12, 1, 1, 1, identity, 0, 0.5, 0.4);
        var suffix = new VolumeBuffer(1);
        suffix.add(1, 1, smoke, 0, 0, 12, 1, 1, 1, identity, 0, 0.5, 0.4);
        var slicer = new VolumeSlicer();
        var out = new VolumeSlicer.QuadOutput(128);
        slicer.sliceInto(suffix, 0, 0, 0, out);
        int fullQuads = out.quadCount();
        slicer.sliceOverflow(both, 1, 0, 0, 0, out, 128);
        assertTrue(out.quadCount() > 0 && out.quadCount() < fullQuads);
        for (int v = 0; v < out.quadCount() * 4; v++) assertTrue(out.vz(v) > 10);
        slicer.sliceOverflow(both, 2, 0, 0, 0, out, 128);
        assertEquals(0, out.quadCount());
    }

    @Test
    void cameraRelativeOutputPreservesWorldLatticeNearTheBorderForOverflowAndFullSlices() {
        var spec = new VisualSpec.VolumeSmoke(VisualSpec.VolumeSmoke.Shape.SPHERE,
                .375, .75, 1.5, .9, .5, .2, 12, 9, Vec3.ZERO, .3, Curve.ONE, Curve.ONE, Vec3.ONE, Vec3.ONE);
        double q = Math.sqrt(.5);
        double[] basis = {q, 0, -q, 0, 1, 0, q, 0, q};
        var slicer = new VolumeSlicer();
        var world = new VolumeSlicer.QuadOutput(256);
        var relative = VolumeSlicer.QuadOutput.cameraRelative(128);
        var volumes = new VolumeBuffer(2);
        for (boolean overflow : new boolean[]{true, false, true}) {
            for (double shift : new double[]{0, -29_000_000, 20_000_000}) {
                volumes.clear();
                volumes.add(0, 1, spec, shift, 0, -shift + 2, 1, 1, 1, basis, 0, .5, .4);
                volumes.add(1, 1, spec, shift + .375, .25, -shift + .5, .8, 1.2, .9, basis, 0, .5, .4);
                if (overflow) {
                    if (shift == 0) slicer.sliceOverflow(volumes, 1, .125, .625, -4.25, world, 128);
                    slicer.sliceOverflow(volumes, 1, shift + .125, .625, -shift - 4.25, relative, 128);
                } else {
                    if (shift == 0) slicer.sliceInto(volumes, .125, .625, -4.25, world);
                    slicer.sliceInto(volumes, shift + .125, .625, -shift - 4.25, relative);
                }
                assertTrue(world.quadCount() > (overflow ? 0 : 256));
                assertEquals(world.quadCount(), relative.quadCount());
                for (int v = 0; v < world.quadCount() * 4; v++) {
                    assertEquals(world.vx(v) - .125, relative.vx(v), 1e-6);
                    assertEquals(world.vy(v) - .625, relative.vy(v), 1e-6);
                    assertEquals(world.vz(v) + 4.25, relative.vz(v), 1e-6);
                    assertEquals(world.vr(v), relative.vr(v));
                    assertEquals(world.vg(v), relative.vg(v));
                    assertEquals(world.vb(v), relative.vb(v));
                    assertEquals(world.va(v), relative.va(v));
                }
            }
        }
    }

    @Test
    void sculpturalVolumeShapesTorusGalaxyAndShockShellEmitValidHollowAndSpiralQuads() {
        VisualSpec.VolumeSmoke torus = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.TORUS, 3.0, 2.0, 1.5, 1.8, 0.9, 1.5,
                10, 9, new Vec3(0, 0.3, 0), 0.9, Curve.ONE, Curve.ONE,
                new Vec3(1.0, 0.55, 0.15), new Vec3(0.16, 0.14, 0.18), 4.0);
        VisualSpec.VolumeSmoke galaxy = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.GALAXY, 4.2, 1.6, 1.4, 1.8, 0.9, 1.6,
                10, 9, Vec3.ZERO, 0.8, Curve.ONE, Curve.ONE,
                new Vec3(1.0, 0.9, 0.7), new Vec3(0.22, 0.34, 0.8), 1.6);
        VisualSpec.VolumeSmoke shell = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL, 3.4, 6.8, 1.7, 1.7, 0.85, 1.7,
                10, 9, new Vec3(0, 0.4, 0), 1.0, Curve.ONE, Curve.ONE,
                new Vec3(0.75, 0.98, 1.0), new Vec3(0.15, 0.28, 0.55), 1.4);
        VisualSpec.VolumeSmoke aura = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.AURA, 1.45, 3.2, 1.6, 1.85, 0.72, 1.95,
                10, 9, new Vec3(0, 3.6, 0), 1.05, Curve.ONE, Curve.ONE,
                new Vec3(0.68, 0.97, 1.0), new Vec3(0.05, 0.34, 0.98), 1.55);

        double[] id = new double[9];
        Orientation.setIdentity(id, 0);
        VolumeSlicer slicer = new VolumeSlicer();
        VolumeSlicer.QuadOutput out = new VolumeSlicer.QuadOutput(1024);

        for (VisualSpec.VolumeSmoke spec : new VisualSpec.VolumeSmoke[]{torus, galaxy, shell, aura}) {
            VolumeBuffer buf = new VolumeBuffer(1);
            buf.add(0, 1, spec, 0, 2, 0, 1, 1, 1, id, 0, 0.5, 1.2);
            slicer.sliceInto(buf, 0, 3, -10, out);
            assertTrue(out.quadCount() > 30, "Shape " + spec.shape() + " should emit rich volumetric quads");
            for (int v = 0; v < out.quadCount() * 4; v++) {
                assertTrue(Float.isFinite(out.vx(v)) && Float.isFinite(out.vy(v)) && Float.isFinite(out.vz(v)));
                assertTrue(out.va(v) >= 0f && out.va(v) <= 1f);
            }
        }

        // Verify world-space slice rigidity: shifting camera laterally within same dominant axis
        // produces the exact same world-space slice vertex positions (no billboard rotation!)
        VolumeBuffer galBuf = new VolumeBuffer(1);
        galBuf.add(0, 1, galaxy, 0, 2, 0, 1, 1, 1, id, 0, 0.5, 1.2);
        VolumeSlicer.QuadOutput outA = new VolumeSlicer.QuadOutput(1024);
        VolumeSlicer.QuadOutput outB = new VolumeSlicer.QuadOutput(1024);
        slicer.sliceInto(galBuf, -2.0, 3.0, -10.0, outA);
        slicer.sliceInto(galBuf,  2.5, 3.5, -10.0, outB);
        assertEquals(outA.quadCount(), outB.quadCount());
        assertEquals(outA.vx(0), outB.vx(0), 1e-6f);
        assertEquals(outA.vy(0), outB.vy(0), 1e-6f);
        assertEquals(outA.vz(0), outB.vz(0), 1e-6f);
    }

    @Test
    void transparentGalaxyCornersKeepTheirHeatTintEvenWhenOnlyTheDiagonalIsVisible() {
        var galaxy = new VisualSpec.VolumeSmoke(VisualSpec.VolumeSmoke.Shape.GALAXY,
                1.35, 1.7, 2.1, 1.5, .64, 1.2, 6, 7, new Vec3(.07, .15, -.12),
                .38, Curve.ONE, Curve.ONE, new Vec3(.85, .54, .27), new Vec3(.23, .4, .39), 1.75);
        var volumes = new VolumeBuffer(1);
        volumes.add(0, 1, galaxy, 0, .25, 0, 1, .9, 1.25, null, 0, .5, .4);
        var slicer = new VolumeSlicer();
        var full = new VolumeSlicer.QuadOutput(256);
        var prefix = new VolumeSlicer.QuadOutput(256);
        slicer.sliceInto(volumes, 0, .25, -8.2, full);
        // The original eager shading computes RGB on every lattice vertex. Alpha alone
        // cannot tell us whether a corner will affect an adjacent quad's interpolation.
        assertEquals(100, full.quadCount());
        assertEquals(0f, full.va(0));
        assertEquals(0f, full.va(1));
        assertTrue(full.va(2) >= .002f);
        assertEquals(0f, full.va(3));
        assertEquals(.28477734f, full.vr(0), 1e-6f);
        assertEquals(.41337696f, full.vg(0), 1e-6f);
        assertEquals(.38095176f, full.vb(0), 1e-6f);

        // Reuse the same scratch at a smaller grid and different axis before truncating.
        slicer.sliceOverflow(volumes, 0, 8, .25, 0, prefix, 128);
        slicer.sliceInto(volumes, 0, .25, -8.2, prefix, 17);
        assertEquals(17, prefix.quadCount());
        for (int v = 0; v < prefix.quadCount() * 4; v++) {
            assertEquals(full.vx(v), prefix.vx(v));
            assertEquals(full.vy(v), prefix.vy(v));
            assertEquals(full.vz(v), prefix.vz(v));
            assertEquals(full.vr(v), prefix.vr(v));
            assertEquals(full.vg(v), prefix.vg(v));
            assertEquals(full.vb(v), prefix.vb(v));
            assertEquals(full.va(v), prefix.va(v));
        }
    }

    @Test
    void coarseTorusSamplesTheTubeInsteadOfOnlyTheHoleAndExterior() {
        verifyThinTorus(false, .2);
        verifyThinTorus(false, .08);
    }

    @Test
    void raymarchOverflowKeepsTheThinTorusWithoutExceedingTheCoarseBudget() {
        verifyThinTorus(true, .2);
        verifyThinTorus(true, .08);
    }

    private static void verifyThinTorus(boolean overflow, double height) {
        // Major radius 1.28, tube field radius 0.1. On the Y stack the nearest grid3/grid4
        // vertices miss the tube center by .72/.337 blocks, regardless of slice count.
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:thin_ring","phases":{"show":{"duration":2,"elements":[
                  {"id":"ring","duration":2,"volume":{"shape":"TORUS","radius":2,"height":%s,
                    "density":1,"slices":5,"grid":%d}}
                ]}}}
                """.formatted(height, overflow ? 9 : 3)));
        session.start();
        session.tick(.5);
        var vb = session.currentSnapshot().volumes();
        var slicer = new VolumeSlicer();
        var out = new VolumeSlicer.QuadOutput(128);
        for (double[] cam : new double[][]{{0,8,0}, {0,0,-8}, {8,0,0}, {-8,-8,0}, {0,8,8}}) {
            if (overflow) slicer.sliceOverflow(vb, 0, cam[0], cam[1], cam[2], out, 128);
            else slicer.sliceInto(vb, cam[0], cam[1], cam[2], out);
            assertTrue(out.quadCount() > 0, "Visible tube missed at " + java.util.Arrays.toString(cam));
            int stacks = cam[1] != 0 && (cam[0] != 0 || cam[2] != 0) ? 2 : 1;
            assertTrue(out.quadCount() <= (stacks == 1 ? 5 : 8) * (overflow ? 9 : 4));
            int sides = 0;
            for (int q = 0; q < out.quadCount(); q++) {
                int first = q * 4;
                for (int v = first; v < first + 4; v++) {
                    double x = out.vx(v), y = out.vy(v), z = out.vz(v);
                    assertTrue(Math.abs(y) <= height * .5 + 1e-6);
                    assertTrue(Math.hypot(Math.hypot(x, z) - 1.28, y) <= .100001);
                    // No quad may bridge the hole, even with transparent corners.
                    assertTrue(x * out.vx(first) + z * out.vz(first) >= -1e-6);
                    if (out.va(v) < .002f) continue;
                    if (x > 1) sides |= 1;
                    if (x < -1) sides |= 2;
                    if (z > 1) sides |= 4;
                    if (z < -1) sides |= 8;
                }
            }
            assertEquals(15, sides, "All four sides of the ring contribute");
        }
        if (overflow) slicer.sliceOverflow(vb, 0, 0, 8, 0, out, 3);
        else slicer.sliceInto(vb, 0, 8, 0, out, 3);
        assertEquals(3, out.quadCount());
        session.seekTo(0, .05);
        vb = session.currentSnapshot().volumes();
        assertEquals(1, vb.count());
        if (overflow) slicer.sliceOverflow(vb, 0, 0, 8, 0, out, 3);
        else slicer.sliceInto(vb, 0, 8, 0, out);
        assertEquals(0, out.quadCount(), "Do not override the authored density envelope");
    }

    private static double quadCenterDistSq(VolumeSlicer.QuadOutput out, int quadIdx, double cx, double cy, double cz) {
        int v = quadIdx * 4;
        double mx = (out.vx(v) + out.vx(v + 2)) * 0.5 - cx;
        double my = (out.vy(v) + out.vy(v + 2)) * 0.5 - cy;
        double mz = (out.vz(v) + out.vz(v + 2)) * 0.5 - cz;
        return mx * mx + my * my + mz * mz;
    }
}
