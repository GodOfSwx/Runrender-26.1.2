package dev.runrender;

import dev.runrender.model.EmitterSpec.MeshForwardAxis;
import dev.runrender.model.Orientation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

final class ParticleRollCacheTest {
    @Test
    void cachedRollMatchesDirectMathAcrossAxesSignedAnglesAndSlotReplacements() {
        var cache = new Orientation.RollCache();
        double[] reference = {17, 0.1, -0.0, 0.3, 0.4, 0.5, 0.6, -0.7, 0.8, -0.9, -17};
        double[] cached = reference.clone();
        // 0.125 and 0.25 map to the same slot. Both signs of zero must be no-ops.
        for (double angle : new double[]{0, -0.0, 0.125, 0.25, 0.125, -0.125, Math.nextUp(0.125),
                3.7 / 120, 4.06 / 120, 4.42 / 120, 3.7 / 240, -3.7 / 240, 0.0}) {
            for (MeshForwardAxis axis : new MeshForwardAxis[]{
                    MeshForwardAxis.POS_X, MeshForwardAxis.POS_Y, MeshForwardAxis.POS_Z, null}) {
                Orientation.rotateAxisColumnRoll(reference, 1, axis, angle);
                cache.rotate(cached, 1, axis, angle);
                assertArrayEquals(reference, cached);
            }
        }
    }
}
