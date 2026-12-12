package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.runtime.client.ClientEntityAttachedVfx.WeaponTrailSlot;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class AttachedTrailInterpolationTest {
    private static final double STEP = .05 / 6;
    private final VfxGeometry geometry = new VfxGeometry(1);
    private final CameraRenderState camera = new CameraRenderState();

    AttachedTrailInterpolationTest() {
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
    }

    private static WeaponTrailSlot history(int last) {
        var slot = new WeaponTrailSlot();
        slot.durationSec = 2;
        slot.primaryArgb = slot.edgeArgb = -1;
        for (int i = 0; i <= last; i++) slot.pushSample(i, 0, 0, i, 1, 0, i * STEP);
        slot.prevAgeSec = Math.max(0, last - 6) * STEP;
        slot.ageSec = Math.max(6, last) * STEP;
        return slot;
    }

    @Test
    void wrappedHistoryNeverRunsAheadOrBacktracksAndLiveEdgeReplacesAnExactSample() {
        var slot = history(48); // 40 retained samples, from 9 to 48.
        var times = slot.times.clone();
        for (float f : new float[]{1, 0, .25F, .5F, 1F / 6, 5F / 6, .4999F, .5001F, 1}) {
            double end = 42 + 6.0 * f;
            int segments = (int) Math.ceil(end - 1e-6) - 9;
            check(slot, f, new double[]{end, 2, 0, end, 3, 0}, 9, end, segments);
        }
        assertEquals(40, slot.sampleCount);
        assertEquals(9, slot.sampleHead);
        assertArrayEquals(times, slot.times);
    }

    @Test
    void noLivePoseKeepsTheLastDueSampleIncludingDuringFade() {
        var slot = history(6);
        check(slot, .25F, null, 0, 1, 1);
        check(slot, .5F, null, 0, 3, 3);
        slot.durationSec = .05;
        slot.prevAgeSec = .05;
        slot.ageSec = .10;
        check(slot, 1, null, 0, 6, 6);
        var faded = new Points();
        geometry.batch(null, false).render(new PoseStack().last(), faded);
        assertEquals(Math.round(255 * Math.pow(1 - .05 / .24, 2)), faded.alpha[faded.size - 2]);
    }

    @Test
    void noPhantomQuadBeforeTheFirstInterval() {
        check(history(-1), 0, new double[6], 0, 0, 0);
        check(history(0), 0, new double[6], 0, 0, 0);
        check(history(6), 0, new double[6], 0, 0, 0);
    }

    private void check(WeaponTrailSlot slot, float fraction, double[] live, int start, double end, int segments) {
        geometry.begin(camera);
        ClientEntityAttachedVfx.submitWeaponTrail(geometry, slot, slot.renderAge(fraction), live);
        for (boolean additive : new boolean[]{false, true}) {
            var points = new Points();
            geometry.batch(null, additive).render(new PoseStack().last(), points);
            assertEquals(segments * 4, points.size, "fraction=" + fraction);
            for (int i = 0; i < segments; i++) {
                int first = 4 * i;
                boolean last = i == segments - 1;
                assertEquals(start + i, points.x[first + 1], 1e-5);
                assertEquals(last ? end : start + i + 1, points.x[first + 2], 1e-5);
                assertEquals(last && live != null ? 3 : 1, points.y[first + 2], 1e-5);
            }
        }
    }

    private static final class Points implements VertexConsumer {
        final float[] x = new float[164], y = new float[164];
        final int[] alpha = new int[164];
        int size;
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x[size] = x;
            this.y[size++] = y;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setColor(int color) { alpha[size - 1] = color >>> 24; return this; }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
