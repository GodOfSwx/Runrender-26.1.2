package dev.runrender.runtime.client;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class TubeBandReservationTest {
    private static final Identifier TEXTURE = Identifier.parse("test:textures/tube.png");

    @Test
    void keepsRawVertexSequenceAndWholeBandAccounting() throws Exception {
        var camera = new CameraRenderState();
        camera.pos = new Vec3(23_500_000, 3.2, -19_000_000);
        camera.orientation = new Quaternionf();
        var geometry = new VfxGeometry(1);
        var batch = geometry.batch(TEXTURE, true);

        var legacyGeo = new VfxGeometry(2);
        var ctor = VfxGeometry.QuadBatch.class.getDeclaredConstructor(VfxGeometry.class, Identifier.class);
        ctor.setAccessible(true);
        var legacy = ctor.newInstance(null, TEXTURE); // Ownerless: always uses the original vertex writer.
        final int sides = 6;
        final int verticesPerBand = sides * 4;
        Field data = field("data");
        Field colors = field("colors");
        Field count = field("vertexCount");

        legacyGeo.begin(camera);
        populate(legacyGeo, camera.pos);
        int full = legacyGeo.finishTubeStrip(legacy, sides);
        assertTrue(full > 4 * sides); // The run exercises growth across the 64-vertex boundary.
        var refData = (float[]) data.get(legacy);
        var refColors = (int[]) colors.get(legacy);

        var budget = new VfxFrameBudget();
        for (int max : new int[]{0, verticesPerBand - 4, verticesPerBand * 3 + 4, full * 4}) {
            budget.reset();
            assertTrue(budget.tryVertices(VfxFrameBudget.MAX_VERTICES - max));
            geometry.begin(camera, budget);
            populate(geometry, camera.pos);
            int actual = geometry.finishTubeStrip(batch, sides);
            int n = actual * 4;
            assertEquals(max / verticesPerBand * sides, actual);
            assertEquals(n, geometry.batchVertexCount());
            assertEquals(n, count.getInt(batch));
            assertEquals(VfxFrameBudget.MAX_VERTICES - max + n, budget.usedVertices());
            assertEquals(max < full * 4 ? sides : 0, geometry.droppedQuads());
            assertEquals(max < full * 4, budget.limited());
            assertArrayEquals(Arrays.copyOf(refColors, n), Arrays.copyOf((int[]) colors.get(batch), n));
            float[] values = (float[]) data.get(batch);
            for (int i = 0; i < n * 5; i++) {
                assertEquals(Float.floatToRawIntBits(refData[i]), Float.floatToRawIntBits(values[i]),
                        "Raw XYZ/UV at index " + i);
            }
        }
    }

    private static Field field(String name) throws ReflectiveOperationException {
        var f = VfxGeometry.QuadBatch.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void populate(VfxGeometry geometry, Vec3 origin) {
        geometry.beginAnimatedRibbon(.84f, 37.0f, .44f, .8, false);
        for (int row = 0; row < 14; row++) {
            // A transparent gap, one coincident row, a bend, UV wrap and changing cross-section.
            int p = row == 7 ? row - 1 : row;
            int color = ((p == 2 || p == 3 ? 0 : p * 13 + 56) << 24) | (0x186D1A + p * 0x010701);
            geometry.stripPoint(origin.x + p * .087, origin.y + Math.sin(p * .19) * .27,
                    origin.z + 5.0 + p * .02, .11 + p * .007, color, 0, 1, 0, p * .145);
        }
    }
}
