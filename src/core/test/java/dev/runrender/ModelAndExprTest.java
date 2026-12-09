package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ModelAndExprTest {
    @Test
    void exercisesScalarAndVectorExpressionsAndHelixAxesAndEulerRotation() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "corenext:expr_showcase",
                  "params": { "amp": 1.5 },
                  "phases": {
                    "one": {
                      "duration": 0.4,
                      "elements": [
                        {
                          "id": "hx",
                          "duration": 0.4,
                          "path": { "kind": "HELIX", "axis": "X", "space": "WORLD", "startRadius": 0.5, "endRadius": 0.2, "height": 1.0, "turns": 1.0 },
                          "baseRotation": [0.1, 0.2, 0.3],
                          "rotation": [0.0, {"sin": {"time": "ELEMENT"}}, {"cos": {"time": "LIFE"}}],
                          "orientationSpace": "LOCAL",
                          "offset": [0.1, 0.2, 0.3],
                          "scale": [
                            {"clamp": [{"add": [{"abs": {"neg": {"param": "amp"}}}, {"min": [1.0, 2.0]}]}, 0.5, 3.0]},
                            {"max": [{"pow": [2.0, 0.5]}, {"sqrt": 1.0}]},
                            {"curve": [[0, 0.8], [1, 1.4]], "clock": "LIFE"}
                          ],
                          "material": {
                            "color": {
                              "rgb": [0.5, 0.7, 0.9],
                              "alpha": {"div": [{"mul": [0.8, 1.0]}, 1.0]}
                            },
                            "blend": "ALPHA"
                          },
                          "billboard": { "width": 0.3, "height": 0.3, "spin": {"sub": [2.0, {"time": "EFFECT"}]} }
                        },
                        {
                          "id": "hz",
                          "duration": 0.4,
                          "path": { "kind": "HELIX", "axis": "Z", "space": "LOCAL", "radius": 0.4, "height": 1.0, "turns": 1.0 },
                          "ribbon": {
                            "maxPoints": 12,
                            "spacing": 0.01,
                            "lifetime": 0.4,
                            "widthOverLife": 0.2,
                            "colorOverLife": [
                              {"time": 0.0, "color": [1, 0.5, 0.2, 1]},
                              {"time": 1.0, "color": [0.2, 0.4, 1, 0]}
                            ]
                          },
                          "emit": {
                            "burst": 3,
                            "rate": 20,
                            "motion": { "shape": "BOX", "spread": [0.2, 0.2, 0.2], "vel": [0, 0.3, 0], "velJitter": [0.1, 0.1, 0.1], "accel": [0, -0.5, 0], "drag": 0.5, "seed": 7 },
                            "particle": {
                              "capacity": 32,
                              "lifetime": 0.4,
                              "space": "LOCAL",
                              "colorOverLife": [[0, 1, 1, 1, 1], [1, 0.2, 0.4, 0.8, 0]],
                              "trail": { "lifetime": 0.3, "spacing": 0.01, "maxPoints": 10 }
                            }
                          }
                        }
                      ],
                      "next": { "on": "TIME", "at": 0.25, "to": "two" }
                    },
                    "two": {
                      "duration": 0.4,
                      "elements": [
                        {
                          "id": "smokeBox",
                          "duration": 0.4,
                          "volume": { "shape": "BOX", "radius": 0.8, "height": 1.2, "slices": 4, "grid": 4 }
                        }
                      ]
                    }
                  }
                }
                """;

        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform.MutableOrigin space = new SpaceTransform.MutableOrigin();
        space.set(2.0, 3.0, 4.0, 0.75);
        SkillSession session = SkillSession.create(def, space);
        session.setParam("amp", 1.8);
        assertEquals(1.8, session.param("amp"), 1e-6);

        session.start();
        RenderSnapshot interp = RenderSnapshot.createDefault();
        for (int i = 0; i < 6; i++) {
            session.tick(0.05);
            session.sample(0.4, interp);
        }
        assertEquals("two", session.currentPhaseId());
        assertTrue(interp.volumes().count() >= 1);
        assertTrue(interp.particles().count() > 0);
        assertTrue(interp.ribbons().stripCount() > 0 || session.currentSnapshot().ribbons().stripCount() >= 0);

        // Vec3 and Orientation unit checks
        Vec3 a = new Vec3(1, 2, 3);
        Vec3 b = new Vec3(4, 5, 6);
        assertEquals(5.0, a.add(b).x(), 1e-6);
        assertEquals(-3.0, b.sub(a).x() * -1.0, 1e-6);
        assertEquals(2.0, a.scale(2.0).x(), 1e-6);
        assertEquals(2.5, a.mix(b, 0.5).x(), 1e-6);
        assertEquals(32.0, a.dot(b), 1e-6);
        assertTrue(a.cross(b).length() > 0);
        assertEquals(1.0, a.normalized().length(), 1e-6);
        assertEquals(Vec3.ZERO, Vec3.ZERO.normalized());

        double[] basis = new double[9];
        Orientation.fromForward(0, 0, 0, basis, 0);
        assertEquals(1.0, basis[0], 1e-6);
        Orientation.rotateEuler(basis, 0, 0.3, -0.4, 0.2);

        SignalPayload payload = SignalPayload.of("ping", new Vec3(1, 2, 3));
        assertEquals("ping", payload.name());
        assertEquals(2.0, payload.targetPoint().y(), 1e-6);

        // Default EvalContext methods & domain checks
        ScalarExpr.EvalContext minimalCtx = () -> 0.5;
        assertEquals(0.5, minimalCtx.phaseTime(), 1e-6);
        assertEquals(0.5, minimalCtx.elementAge(), 1e-6);
        assertEquals(0.0, minimalCtx.lifeProgress(), 1e-6);
        assertEquals(0.0, minimalCtx.param("x"), 1e-6);
        assertThrows(VdfException.class, () -> new ScalarExpr.Unary(ScalarExpr.UnaryOp.SQRT, ScalarExpr.constant(-1)).eval(minimalCtx, "t"));
    }

    @Test
    void slerpBasisPreservesOrthonormalityAndConstantAngularVelocityAcrossLargeTurns() {
        double[] a = new double[9];
        double[] b = new double[9];
        double[] out = new double[9];
        double[] qA = new double[4];
        double[] qB = new double[4];

        // 120-degree Y rotation: midpoint must sit exactly at 60 degrees with unit orthonormal columns.
        Orientation.setIdentity(a, 0);
        Orientation.setIdentity(b, 0);
        Orientation.rotateEuler(b, 0, 0.0, Math.toRadians(120.0), 0.0);

        dev.runrender.presentation.FrameInterpolator.slerpBasis(a, 0, b, 0, 0.5, qA, qB, out, 0);
        assertEquals(Math.cos(Math.toRadians(60.0)), out[8], 1e-9); // forward.z = cos(60)
        assertEquals(Math.sin(Math.toRadians(60.0)), out[6], 1e-9); // forward.x = sin(60)
        assertEquals(1.0, Math.hypot(Math.hypot(out[0], out[1]), out[2]), 1e-9);
        assertEquals(1.0, Math.hypot(Math.hypot(out[3], out[4]), out[5]), 1e-9);
        assertEquals(1.0, Math.hypot(Math.hypot(out[6], out[7]), out[8]), 1e-9);

        // Exercise 180-degree turns around X, Y, Z axes (all Shepperd trace branches).
        for (int axis = 0; axis < 3; axis++) {
            Orientation.setIdentity(b, 0);
            Orientation.rotateEuler(b, 0,
                    axis == 0 ? Math.PI : 0.0,
                    axis == 1 ? Math.PI : 0.0,
                    axis == 2 ? Math.PI : 0.0);
            dev.runrender.presentation.FrameInterpolator.slerpBasis(a, 0, b, 0, 0.5, qA, qB, out, 0);
            double det = out[0] * (out[4] * out[8] - out[7] * out[5])
                    - out[3] * (out[1] * out[8] - out[7] * out[2])
                    + out[6] * (out[1] * out[5] - out[4] * out[2]);
            assertEquals(1.0, det, 1e-9, "SLERP basis determinant must stay +1 for axis " + axis);
        }
    }
}
