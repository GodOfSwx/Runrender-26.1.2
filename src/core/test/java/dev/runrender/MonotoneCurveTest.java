package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.Curve;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MonotoneCurveTest {
    private static final String PEAK = """
            {"interpolation":"MONOTONE_CUBIC","keys":[[0,0],[0.5,1],[1,0]]}
            """.strip();

    @Test
    void nonUniformIntervalsShareTheWeightedHarmonicDerivative() {
        var curve = Curve.monotoneCubic(new double[]{0, .25, 1}, new double[]{0, 1, 2});
        // Secants 4 and 4/3, weights 7/12 and 5/12 => shared derivative 24/11.
        assertEquals(49.0 / 88, curve.sample(.125), 1e-14);
        assertEquals(1 + 51.0 / 88, curve.sample(.625), 1e-14);
        double h = 1e-7;
        assertEquals(24.0 / 11, (1 - curve.sample(.25 - h)) / h, 2e-6);
        assertEquals(24.0 / 11, (curve.sample(.25 + h) - 1) / h, 2e-6);
    }

    @Test
    void preservesKnotsPlateausAndSegmentBoundsEvenAtSubBinPeaks() {
        double[] t = {.01, .25, .5, .501, .502, .503, .85, .99};
        double[] v = {-4, -3.99, -0.0, 9, .25, .25, -1, -1.00001};
        var curve = Curve.monotoneCubic(t, v);
        assertEquals(9, curve.maximum());
        assertEquals(v[0], curve.sample(Double.NaN));
        assertEquals(v[0], curve.sample(Double.NEGATIVE_INFINITY));
        assertEquals(v[v.length - 1], curve.sample(Double.POSITIVE_INFINITY));
        for (int i = 0; i < t.length; i++) assertEquals(v[i], curve.sample(t[i]));
        for (int i = 1; i < t.length; i++) {
            double prev = v[i - 1];
            for (int j = 1; j < 1024; j++) {
                double x = curve.sample(t[i - 1] + (t[i] - t[i - 1]) * j / 1024);
                assertTrue(x >= Math.min(v[i - 1], v[i]) && x <= Math.max(v[i - 1], v[i]));
                assertTrue(v[i] >= v[i - 1] ? x >= prev : x <= prev);
                prev = x;
            }
        }
        t[3] = .75;
        v[3] = 0;
        assertEquals(9, curve.sample(.501));
    }

    @Test
    void handlesExtremeFiniteKeysWithoutLosingTheNeighboringShape() {
        var curve = Curve.monotoneCubic(new double[]{0, 4 * Double.MIN_VALUE, .5, 1},
                new double[]{-Double.MAX_VALUE, Double.MAX_VALUE, 0, 1});
        assertEquals(0, curve.sample(2 * Double.MIN_VALUE));
        assertEquals(Double.MAX_VALUE, curve.sample(4 * Double.MIN_VALUE));
        assertEquals(Double.MAX_VALUE / 2, curve.sample(.25));
        assertEquals(.375, curve.sample(.75));
        var line = Curve.monotoneCubic(new double[]{.06, 1}, new double[]{1e100, 0});
        double t = Math.nextDown(1.0);
        assertEquals(1e100 * ((1 - t) / .94), line.sample(t), 1e69);
        var tiny = Curve.monotoneCubic(new double[]{0, .5, 1}, new double[]{0, 1e-300, 2e-300});
        assertEquals(5e-301, tiny.sample(.25), 1e-315);
    }

    @Test
    void playbackAndSeekUseCubicOnlyWhenRequested() {
        var session = SkillSession.create(load("""
                "scale":[{"curve":%s},{"curve":[[0,0],[0.5,1],[1,0]]},{"curve":2}],
                "mesh":{"shape":"CUBE","dissolveOverLife":%s}
                """.formatted(PEAK, PEAK)));
        session.start();
        session.tick(.25);
        var frame = session.currentSnapshot().elements();
        assertEquals(.625, frame.scaleX(0));
        assertEquals(.5, frame.scaleY(0));
        assertEquals(2, frame.scaleZ(0));
        assertEquals(.625f, frame.meshDissolve(0));
        session.tick(.5);
        session.seekTo(.25, 1.0 / 120);
        assertEquals(.625, session.currentSnapshot().elements().scaleX(0), 1e-12);
        assertEquals(.625f, session.currentSnapshot().elements().meshDissolve(0));
    }

    @Test
    void supportsAllScalarEnvelopesButNotColorAndRetainsLinearSteps() {
        var element = load("""
                "ribbon":{"widthOverLife":%s},
                "emit":{"burst":1,"particle":{"lifetime":1,"sizeOverLife":%s,"alphaOverLife":%s,
                  "trail":{"widthOverLife":%s}}}
                """.formatted(PEAK, PEAK, PEAK, PEAK)).phases().get("p").elements().getFirst();
        var emitter = element.emitter();
        var ribbon = (VisualSpec.Ribbon) element.visual();
        var volume = volume(PEAK);
        for (Curve curve : new Curve[]{emitter.sizeOverLife(), emitter.alphaOverLife(), emitter.trail().widthOverLife(),
                ribbon.widthOverLife(), volume.densityOverLife(), volume.scaleOverLife()}) {
            assertEquals(.625, curve.sample(.25));
        }
        var step = volume("[[0,1],[0.5,1],[0.5,3],[1,3]]").densityOverLife();
        assertEquals(1, step.sample(.5));
        assertEquals(3, step.sample(Math.nextUp(.5)));
        assertThrows(VdfException.class, () -> load("\"ribbon\":{\"colorOverLife\":" + PEAK + "}"));
    }

    @Test
    void rejectsMalformedObjectsDuplicateTimesAndOutOfRangeDissolveKeys() {
        assertThrows(VdfException.class, () -> Curve.monotoneCubic(new double[]{0}, new double[]{1}));
        assertThrows(VdfException.class, () -> Curve.monotoneCubic(new double[]{0, 0}, new double[]{1, 2}));
        for (String bad : new String[]{"{}", "{\"keys\":[[0,0],[1,1]]}", "{\"interpolation\":\"MONOTONE_CUBIC\"}",
                PEAK.replace("MONOTONE_CUBIC", "LINEAR"), PEAK.replace("\"keys\"", "\"extra\":1,\"keys\""),
                PEAK.replace("[0.5,1],[1,0]", "[0.5,1],[0.5,0]"), PEAK.replace("0.5", "-0.5"),
                PEAK.replace("0.5", "1.5"), PEAK.replace("0.5", "1e999"), PEAK.replace("[0.5,1]", "[0.5]"),
                PEAK.replace(",[0.5,1],[1,0]", ""), PEAK.replace("[0,0]", "[0,\"0\"]")}) {
            assertThrows(VdfException.class, () -> volume(bad), bad);
        }
        var duplicate = assertThrows(VdfException.class, () -> volume(PEAK.replace("0.5", "0")));
        assertTrue(duplicate.path().endsWith("densityOverLife.keys[1][0]"));
        String over = PEAK.replace("[0.5,1]", "[0.5001,1.01],[0.5002,0]");
        assertThrows(VdfException.class, () -> load("\"shape\":\"CUBE\",\"dissolveOverLife\":" + over));
        assertThrows(VdfException.class, () -> load("\"mesh\":{\"shape\":\"CUBE\",\"dissolveOverLife\":" + over + "}"));
    }

    private static VisualSpec.VolumeSmoke volume(String curve) {
        var definition = load("\"volume\":{\"densityOverLife\":" + curve + ",\"scaleOverLife\":" + curve + "}");
        return (VisualSpec.VolumeSmoke) definition.phases().get("p").elements().getFirst().visual();
    }

    private static SkillDefinition load(String options) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:curve","phases":{"p":{"duration":1,"elements":[
                  {"id":"e","duration":1,%s}]}}}
                """.formatted(options));
    }
}
