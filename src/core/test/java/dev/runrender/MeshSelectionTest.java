package dev.runrender;

import dev.runrender.model.Orientation;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MeshSelectionTest {
    @Test void exactVelocityBasesAfterCompactionNewBirthPhaseAndOrientationChanges() {
        var prev = RenderSnapshot.createDefault();
        var curr = RenderSnapshot.createDefault();
        var eager = RenderSnapshot.createDefault();
        var scratch = RenderSnapshot.createDefault();
        var selection = new FrameInterpolator.MeshSelection();
        var regular = new FrameInterpolator();
        double[] basis = new double[9];
        for (int i = 4; i >= 0; i--) {
            add(prev.particles(), i, 1, 1, i == 3 ? ParticleBuffer.ORIENT_EULER : ParticleBuffer.ORIENT_VELOCITY, i);
        }
        for (int i = 0; i < 6; i++) {
            add(curr.particles(), i, i == 1 ? 2 : 1, i == 2 ? 2 : 1, ParticleBuffer.ORIENT_VELOCITY, i + .79);
        }
        for (double alpha : new double[]{-.1, 0, .38, .91, 1, 1.25}) {
            regular.interpolate(prev, curr, alpha, eager);
            selection.prepare(prev, curr, alpha, scratch);
            if (alpha == .38) assertNotEquals(eager.particles().rawBasis()[0], scratch.particles().rawBasis()[0]);
            for (int i : new int[]{4, 2, 3, 5, 0, 1, 4}) {
                selection.resolveVelocityBasis(i, basis);
                assertEquals(eager.particles().x(i), scratch.particles().x(i));
                for (int k = 0; k < 9; k++) {
                    assertEquals((double) eager.particles().rawBasis()[9 * i + k], basis[k]);
                    assertEquals(curr.particles().rawBasis()[9 * i + k], scratch.particles().rawBasis()[9 * i + k]);
                }
            }
        }
    }

    private static void add(ParticleBuffer p, int slot, int epoch, int visit, byte mode, double value) {
        double[] basis = new double[9];
        Orientation.setIdentity(basis, 0);
        Orientation.rotateEuler(basis, 0, value, value * .71, value * .23);
        p.add(slot, epoch, visit, false, null, value, 0, 0, 1, 1, 1, 1, 1,
                "test:tiny.obj", 0, 0, 0, .8f, .4f, false, 0, 0, 1, 1, mode, basis, 0);
    }
}
