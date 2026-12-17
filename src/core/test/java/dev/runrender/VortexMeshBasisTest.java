package dev.runrender;

import dev.runrender.model.EmitterSpec.MeshForwardAxis;
import dev.runrender.model.Orientation;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class VortexMeshBasisTest {
    @Test
    void experimentalLengthsPreserveTheVisualBasisAcrossLongSequences() {
        var rng = new Random(791125L);
        for (var axis : MeshForwardAxis.values()) {
            double[] original = new double[9], fast = new double[9];
            Orientation.initVelocityBasis(1, 2, 3, .35, axis, original, 0);
            System.arraycopy(original, 0, fast, 0, 9);
            for (int i = 0; i < 3000; i++) {
                double a = i * .01;
                double x = Math.cos(a) + .005 * rng.nextDouble();
                double y = .3 + .005 * rng.nextDouble();
                double z = Math.sin(a) + .005 * rng.nextDouble();
                Orientation.rotateAxisColumnRoll(original, 0, axis, .035);
                Orientation.rotateAxisColumnRoll(fast, 0, axis, .035);
                Orientation.alignBasisShortestArc(original, 0, axis, x, y, z);
                Orientation.alignVortexMeshBasis(fast, 0, axis, x, y, z, x*x+y*y+z*z);
                assertArrayEquals(original, fast, 2e-10);
                for (int k = 0; k < 9; k += 3) {
                    double a2 = fast[k]*fast[k]+fast[k+1]*fast[k+1]+fast[k+2]*fast[k+2];
                    assertEquals(1.0, a2, 2e-12);
                }
            }
        }
    }

    @Test
    void degenerateAndAntipodalInputsKeepTheOriginalArithmetic() {
        var axis = MeshForwardAxis.POS_Z;
        for (var v : new double[][]{{0,0,0}, {0,0,1}, {0,0,-1}, {1e-6,0,-1},
                {Double.MIN_VALUE,0,0}, {1e-10,1e-10,0}, {1e200,2e200,3e200}}) {
            double[] ref = {1,0,0,0,1,0,0,0,1}, fast = ref.clone();
            Orientation.alignBasisShortestArc(ref, 0, axis, v[0], v[1], v[2]);
            Orientation.alignVortexMeshBasis(fast, 0, axis, v[0], v[1], v[2],
                    v[0]*v[0]+v[1]*v[1]+v[2]*v[2]);
            assertArrayEquals(ref, fast);
        }
    }
}
