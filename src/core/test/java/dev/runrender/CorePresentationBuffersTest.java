package dev.runrender;

import dev.runrender.model.Curve;
import dev.runrender.model.Orientation;
import dev.runrender.model.Vec3;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.ArcBuffer;
import dev.runrender.presentation.FrameBuffer;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.TrailBuffer;
import dev.runrender.presentation.VolumeBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CorePresentationBuffersTest {
    @Test
    void frameBufferGrowsCopiesAndAppliesAnchorDeltaAcrossVisualKinds() {
        var fb = new FrameBuffer(4);
        double[] basis = new double[9];
        Orientation.setIdentity(basis, 0);

        // Grow beyond initial capacity of 4 (covers ensureCapacity growth path)
        for (int i = 0; i < 6; i++) {
            byte kind = i == 0 ? FrameBuffer.KIND_RIBBON : FrameBuffer.KIND_PLANE;
            fb.writeElement(i, i, "el_" + i, true, kind, false, false, null, null,
                    0f, 0f, 1.0, 2.0, 3.0, 1.0, 1.0, 1.0, basis, 0.0,
                    1f, 1f, 1f, 1f, 1f, 1f, 0.1, 1.0);
        }
        assertEquals(6, fb.count());

        // 90 deg CCW rotation around +Y: +Z -> +X, +X -> -Z
        double[] rotY90 = {
                0, 0, -1,
                0, 1, 0,
                1, 0, 0
        };
        fb.applyAnchorDelta(0, 0, 0, 10, 20, 30, rotY90);

        // Ribbon slot (KIND_RIBBON) is skipped by applyAnchorDelta
        assertEquals(1.0, fb.x(0), 1e-9);
        assertEquals(2.0, fb.y(0), 1e-9);
        assertEquals(3.0, fb.z(0), 1e-9);

        // Plane slot receives rotated offset + new anchor + rotated basis
        assertEquals(13.0, fb.x(1), 1e-9);
        assertEquals(22.0, fb.y(1), 1e-9);
        assertEquals(29.0, fb.z(1), 1e-9);
        assertEquals(0.0, fb.basisAt(1, 0), 1e-9);
        assertEquals(-1.0, fb.basisAt(1, 2), 1e-9);

        var copy = new FrameBuffer(4);
        copy.copyFrom(fb);
        assertEquals(6, copy.count());
        assertEquals(13.0, copy.x(1), 1e-9);
    }

    @Test
    void volumeBufferGrowsMatchesCopiesAndAppliesAnchorDelta() {
        var vb = new VolumeBuffer(4);
        var spec = new VisualSpec.VolumeSmoke(
                VisualSpec.VolumeSmoke.Shape.SPHERE, 1.0, 1.0, 1.0, 1.0, 0.5, 0.1,
                4, 5, Vec3.ZERO, 0.0, Curve.ONE, Curve.ONE, Vec3.ONE, Vec3.ONE);
        double[] id = new double[9];
        Orientation.setIdentity(id, 0);

        for (int i = 0; i < 6; i++) {
            vb.add(i, 1, spec, 1.0, 0.0, 2.0, 1.0, 1.0, 1.0, i == 0 ? null : id, 0, 0.2, 0.5);
        }
        assertEquals(6, vb.count());
        assertEquals(4, vb.findMatching(4, 1));
        assertEquals(-1, vb.findMatching(99, 1));

        double[] rotY90 = {
                0, 0, -1,
                0, 1, 0,
                1, 0, 0
        };
        vb.applyAnchorDelta(0, 0, 0, 5, 6, 7, rotY90);
        assertEquals(7.0, vb.x(2), 1e-9);
        assertEquals(6.0, vb.y(2), 1e-9);
        assertEquals(6.0, vb.z(2), 1e-9);

        var copy = new VolumeBuffer(4);
        copy.copyFrom(vb);
        assertEquals(6, copy.count());
        assertEquals(7.0, copy.x(2), 1e-9);
        copy.clear();
        assertEquals(0, copy.count());
    }

    @Test
    void stripBuffersResolveKeysAfterDiscardAndRibbonInterpolatesBySampleSeqAcrossDrainEviction() {
        var trails = new TrailBuffer(4, 16);
        int discarded = trails.beginStrip(3, 1, 1, false, null);
        trails.appendPoint(discarded, 0, 0, 0, 0.2f, 1, 1, 1, 1);
        trails.discardStripIfSinglePoint(discarded);
        assertEquals(-1, trails.findMatchingStrip(3, 1, 1));

        int kept = trails.beginStrip(3, 2, 1, true, "tex");
        trails.appendPoint(kept, 0, 0, 0, 0.2f, 1, 1, 1, 1);
        trails.appendPoint(kept, 1, 0, 0, 0.2f, 1, 1, 1, 1);
        assertEquals(kept, trails.findMatchingStrip(3, 2, 1));
        assertEquals(-1, trails.findMatchingStrip(3, 1, 1));

        var arcs = new ArcBuffer(4, 16);
        int aBad = arcs.beginStrip(0, 1, 1, 2, true, false, null, 0.5f);
        arcs.appendNode(aBad, 0, 0, 0, 0.1f, 1, 1, 1, 1);
        arcs.discardStripIfShort(aBad);
        assertEquals(-1, arcs.findMatchingStrip(0, 1, 1, 2));
        int aGood = arcs.beginStrip(0, 1, 1, 3, true, true, null, 0.5f);
        arcs.appendNode(aGood, 0, 0, 0, 0.1f, 1, 1, 1, 1);
        arcs.appendNode(aGood, 1, 2, 3, 0.1f, 1, 1, 1, 1);
        assertEquals(aGood, arcs.findMatchingStrip(0, 1, 1, 3));

        // Ribbon trailing-drain eviction: prev has sampleSeq [10, 11, 12], curr evicted 10 -> [11, 12]
        RenderSnapshot prev = RenderSnapshot.createDefault();
        RenderSnapshot curr = RenderSnapshot.createDefault();
        RenderSnapshot out = RenderSnapshot.createDefault();
        RibbonBuffer pr = prev.ribbons();
        RibbonBuffer cr = curr.ribbons();
        int ps = pr.beginStrip(0, 1, 0, false, null, RibbonBuffer.FACING_CAMERA, 8, 0f);
        pr.appendPoint(ps, 0, 0, 0, 0.5f, 1, 1, 1, 0.4f, 0, 1, 0, 0f, 10);
        pr.appendPoint(ps, 5, 0, 0, 0.5f, 1, 1, 1, 0.8f, 0, 1, 0, 5f, 11);
        pr.appendPoint(ps, 10, 0, 0, 0.5f, 1, 1, 1, 1.0f, 0, 1, 0, 10f, 12);

        int cs = cr.beginStrip(0, 1, 0, false, null, RibbonBuffer.FACING_CAMERA, 8, 0f);
        cr.appendPoint(cs, 5, 0, 0, 0.5f, 1, 1, 1, 0.2f, 0, 1, 0, 5f, 11);
        cr.appendPoint(cs, 10, 0, 0, 0.5f, 1, 1, 1, 0.6f, 0, 1, 0, 10f, 12);

        new FrameInterpolator().interpolate(prev, curr, 0.5, out);
        RibbonBuffer or = out.ribbons();
        assertEquals(1, or.stripCount());
        assertEquals(2, or.stripLength(0));
        // Point sampleSeq=11 must stay at x=5 (no pop to x=0) and interpolate alpha 0.8 -> 0.2 => 0.5
        assertEquals(5.0, or.x(0), 1e-9);
        assertEquals(0.5f, or.a(0), 1e-6f);
        assertEquals(10.0, or.x(1), 1e-9);
        assertEquals(0.8f, or.a(1), 1e-6f);

        // Curve & ColorCurve LUT bounds and linear endpoints remain continuous
        Curve c = new Curve(new double[]{0.0, 1.0}, new double[]{2.0, 10.0});
        assertEquals(2.0, c.sample(0.0), 1e-6);
        assertEquals(6.0, c.sample(0.5), 1e-6);
        assertEquals(10.0, c.sample(1.0), 1e-6);
        Curve.ColorCurve cc = new Curve.ColorCurve(new double[]{0.0, 1.0}, new double[]{0, 0, 0, 0, 1, 0.5, 0.25, 1});
        float[] rgba = new float[4];
        cc.sample(0.5, rgba, 0);
        assertEquals(0.5f, rgba[0], 1e-5f);
        assertEquals(0.25f, rgba[1], 1e-5f);
    }
}
