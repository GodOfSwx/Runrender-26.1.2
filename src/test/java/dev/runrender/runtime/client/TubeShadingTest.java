package dev.runrender.runtime.client;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class TubeShadingTest {
    @Test
    void channelRoundingMatchesBothSidesOfEveryHalfStep() throws Throwable {
        var lookup = MethodHandles.privateLookupIn(VfxGeometry.class, MethodHandles.lookup());
        var round = lookup.findStatic(VfxGeometry.class, "roundTubeChannel",
                MethodType.methodType(int.class, int.class, double.class));
        assertEquals(0, (int) round.invokeExact(0, 2.0));
        for (int channel = 1; channel <= 255; channel++) {
            for (int step = 0; step < channel; step++) {
                double mid = (step + 0.5) / channel;
                double shade = Math.nextDown(mid);
                for (int i = 0; i < 3; i++, shade = Math.nextUp(shade)) {
                    double s = Math.clamp(shade, 0.25, 1.0);
                    assertEquals((int) Math.round(channel * s), (int) round.invokeExact(channel, s * 2.0));
                }
            }
        }
    }

    @Test
    void straightTubeKeepsExactArgbAtAllSidesAndAcrossTransparentGaps() throws Exception {
        var camera = new CameraRenderState();
        camera.pos = new Vec3(23_500_000, 3.2, -19_000_000);
        camera.orientation = new Quaternionf();
        var geometry = new VfxGeometry(1);
        var batch = geometry.batch(null, true);
        var colors = VfxGeometry.QuadBatch.class.getDeclaredField("colors");
        colors.setAccessible(true);
        for (int sides = 3; sides <= 24; sides++) {
            geometry.begin(camera);
            geometry.beginStrip();
            for (int row = 0; row < 256; row++) {
                geometry.stripPoint(camera.pos.x, camera.pos.y, camera.pos.z + row, 1, color(row));
            }
            int quads = geometry.finishTubeStrip(batch, sides);
            int[] actual = (int[]) colors.get(batch);
            int index = 0;
            for (int row = 1; row < 256; row++) {
                int a = color(row - 1), b = color(row);
                if (((a | b) >>> 24) == 0) continue;
                for (int side = 0; side < sides; side++) {
                    int next = (side + 1) % sides;
                    assertEquals(reference(a, side, sides), actual[index++]);
                    assertEquals(reference(a, next, sides), actual[index++]);
                    assertEquals(reference(b, next, sides), actual[index++]);
                    assertEquals(reference(b, side, sides), actual[index++]);
                }
            }
            assertEquals(index, quads * 4);
            assertEquals(index, geometry.batchVertexCount());
        }
    }

    private static int color(int row) {
        int alpha = row == 90 || row == 91 ? 0 : (row * 73 + 1) & 255;
        return (alpha << 24) | (row << 16) | ((255 - row) << 8) | ((row * 137) & 255);
    }

    // A +Z centerline has an untwisted (-X, -Y) cross-section. Use the pre-optimization
    // lighting formula directly, independently of both the reserved and fallback writers.
    private static int reference(int argb, int side, int sides) {
        double angle = side * Math.TAU / sides;
        double dot = -Math.cos(angle) * 0.36 - Math.sin(angle) * 0.86;
        double shade = Math.clamp(0.68 + 0.32 * dot, 0.25, 1.0);
        int r = (int) Math.round(((argb >>> 16) & 255) * shade);
        int g = (int) Math.round(((argb >>> 8) & 255) * shade);
        int b = (int) Math.round((argb & 255) * shade);
        return (argb & 0xff000000) | (r << 16) | (g << 8) | b;
    }
}
