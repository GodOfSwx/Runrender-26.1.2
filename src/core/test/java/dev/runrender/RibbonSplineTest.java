package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VdfException;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.RibbonSpline;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonSplineTest {
    @Test
    void smoothCurvePreservesOriginalSamplesAndUsesCurvedInteriorPoints() {
        RibbonBuffer source = ribbon(3, 0, new double[][] {{0, 0}, {1, 0}, {2, 0.6}, {2.6, 1.6}});
        RibbonBuffer output = new RibbonSpline().smooth(source, 0);
        assertEquals(10, output.pointCount());
        for (int i = 0; i < 4; i++) {
            assertEquals(source.x(i), output.x(i * 3), 1e-12);
            assertEquals(source.z(i), output.z(i * 3), 1e-12);
        }
        assertNotEquals(0, output.z(1), 1e-5);
        assertEquals(4, source.pointCount());
        for (int i = 1; i < output.pointCount(); i++) {
            assertTrue(output.dist(i) > output.dist(i - 1));
            assertEquals(1f, output.ny(i), 1e-6);
        }
    }

    @Test
    void repeatedPointsAndReversalsStayFiniteAndReversalUsesChord() {
        RibbonBuffer repeated = ribbon(4, 0, new double[][] {{0, 0}, {0, 0}, {1, 0.1}, {2, 0.6}});
        var spline = new RibbonSpline();
        var out = spline.smooth(repeated, 0);
        for (int i = 0; i < out.pointCount(); i++) {
            assertTrue(Double.isFinite(out.x(i)) && Double.isFinite(out.z(i)));
        }
        RibbonBuffer folded = ribbon(3, 0, new double[][] {{0, 0}, {1, 0}, {0.1, 0.1}, {-1, 0.4}});
        out = spline.smooth(folded, 0);
        assertEquals(0.7, out.x(4), 1e-12);
        assertEquals(0.1 / 3, out.z(4), 1e-12);
    }

    @Test
    void curvesAfterFallbackMatchIsolatedControlWindows() {
        double[][] points = {{0, 0}, {0.4, 0.1}, {2, 1}, {3, 1}, {3, 1}, {4, 2}, {4.1, 3},
                {4, 5}, {3, 6}, {3.5, 4}, {3, 2}, {1.5, 1}, {0, 0}};
        for (int steps = 2; steps <= 4; steps++) {
            var whole = new RibbonSpline().smooth(ribbon(steps, 0, points), 0);
            // Probe adjacent curves, then resume after a duplicate (3-4) and a reversal (8-9).
            for (int a : new int[] {1, 5, 6, 9, 10}) {
                // Duplicating the first control point forces the previous span to use a chord.
                double[][] local = {points[a - 1], points[a - 1], points[a], points[a + 1], points[a + 2]};
                var isolated = new RibbonSpline().smooth(ribbon(steps, 0, local), 0);
                // Only the duplicated span has no interior points.
                int at = a < 4 ? steps * a : steps * (a - 1) + 1;
                for (int j = 0; j <= steps; j++) {
                    assertEquals(isolated.x(1 + steps + j), whole.x(at + j));
                    assertEquals(isolated.z(1 + steps + j), whole.z(at + j));
                }
            }
            assertEquals(11 * steps + 2, whole.pointCount());
        }
    }

    @Test
    void twoPointsRemainLinearAndCapReducesSubdivisionsWithoutDroppingEndpoints() {
        var spline = new RibbonSpline();
        assertEquals(2, spline.smooth(ribbon(4, 0, new double[][] {{0, 0}, {2, 1}}), 0).pointCount());
        double[][] many = new double[128][2];
        for (int i = 0; i < many.length; i++) many[i][0] = i;
        var out = spline.smooth(ribbon(4, 0, many), 0);
        assertEquals(255, out.pointCount());
        assertTrue(out.pointCount() <= RibbonSpline.MAX_OUTPUT_POINTS);
        for (int i = 0; i < many.length; i++) assertEquals(i, out.x(i * 2), 1e-12);
        assertEquals(2, RibbonSpline.subdivisionsFor(128, 4));
        assertEquals(4, RibbonSpline.subdivisionsFor(64, 4));
    }

    @Test
    void cutoffDoesNotRetaperSurvivingPointsAndAgeIsInterpolatedByRealIds() {
        var prev = RenderSnapshot.createDefault();
        var cur = RenderSnapshot.createDefault();
        var out = RenderSnapshot.createDefault();
        // Two surviving ids and a stationary head; the oldest point expired since prev.
        appendThreeOrTwo(prev.ribbons(), true);
        appendThreeOrTwo(cur.ribbons(), false);
        new FrameInterpolator().interpolate(prev, cur, 0.5, out);
        var before = out.ribbons();
        assertEquals(3, before.slashSubdivisions(0));
        assertEquals(12, before.pointSampleSeq(0));
        assertEquals(0.80, before.ageFraction(0), 1e-6);
        assertEquals(1, before.dist(0), 1e-6);
        var spline = new RibbonSpline();
        var after = spline.smooth(before, 0);
        assertEquals(2, after.pointCount());
        assertTrue(after.a(0) > 0.1 && after.a(0) < 0.9, "surviving tail fades but is not forced to zero");
        assertEquals(0f, after.a(1));
    }

    @Test
    void parserKeepsLegacyDefaultsAndRejectsUnsupportedSlashConfigurations() {
        assertEquals(VisualSpec.Ribbon.Style.AUTO, parse("\"facing\":\"TUBE\"").style());
        assertEquals(1, parse("").subdivisions());
        var spec = parse("\"style\":\"SLASH\",\"facing\":\"SURFACE\",\"subdivisions\":3,\"edgeSoftness\":0.7");
        assertEquals(VisualSpec.Ribbon.Style.SLASH, spec.style());
        assertEquals(3, spec.subdivisions());
        assertEquals(0.7, spec.edgeSoftness());
        assertThrows(VdfException.class, () -> parse("\"style\":\"SLASH\""));
        assertThrows(VdfException.class, () -> parse("\"style\":\"SLASH\",\"facing\":\"SURFACE\",\"maxPoints\":129"));
        assertThrows(VdfException.class, () -> parse("\"subdivisions\":0"));
        assertThrows(VdfException.class, () -> parse("\"edgeSoftness\":1.1"));
        assertThrows(VdfException.class, () -> parse("\"style\":\"UNKNOWN\""));
    }

    @Test
    void parsesEnhancedAliasesAndKeepsPlainAutoUnboundedByTheNewCap() {
        var wind = parse("\"facing\":\"cross\",\"style\":\"wind\",\"twistRate\":80,\"uvScroll\":-2");
        assertEquals(VisualSpec.Ribbon.Facing.CROSS, wind.facing());
        assertEquals(VisualSpec.Ribbon.Style.WIND, wind.style());
        assertEquals(80.0, wind.twistRate());
        assertEquals(-2.0, wind.uvScroll());
        assertTrue(wind.usesEnhancedRender());
        assertEquals(VisualSpec.Ribbon.Style.FLOW, parse("\"facing\":\"TUBE\",\"style\":\"FLOW\"").style());
        assertEquals(VisualSpec.Ribbon.Style.BEAM, parse("\"facing\":\"SURFACE\",\"style\":\"BEAM\"").style());
        assertFalse(parse("\"facing\":\"TUBE\",\"subdivisions\":3,\"maxPoints\":129").usesEnhancedRender());
        assertThrows(VdfException.class, () -> parse("\"style\":\"WIND\""));
        assertThrows(VdfException.class, () -> parse("\"facing\":\"CROSS\",\"maxPoints\":129"));
        assertThrows(VdfException.class, () -> parse("\"twistRate\":10"));
        assertThrows(VdfException.class, () -> parse("\"facing\":\"TUBE\",\"uvScroll\":65"));
        assertThrows(VdfException.class, () -> parse("\"facing\":\"TUBE\",\"twistRate\":1441"));
    }

    @Test
    void styledMetadataSurvivesExportCopyAndSubtickInterpolation() {
        var spec = parse("\"facing\":\"CROSS\",\"style\":\"WIND\",\"twistRate\":80,\"uvScroll\":-2,\"subdivisions\":3");
        var simulator = new dev.runrender.simulation.RibbonSimulator(1, 64);
        simulator.pushSample(6, 4, spec, VisualSpec.MaterialSpec.WHITE, 0, 0, 0, 1, 1, 1, 1);
        simulator.advanceAges(0.5);
        simulator.pushSample(6, 4, spec, VisualSpec.MaterialSpec.WHITE, 1, 1, 0, 1, 1, 1, 1);
        var cur = RenderSnapshot.createDefault();
        var copied = RenderSnapshot.createDefault();
        var out = RenderSnapshot.createDefault();
        simulator.exportTo(cur.ribbons());
        copied.ribbons().copyFrom(cur.ribbons());
        new FrameInterpolator().interpolate(copied, cur, 0.5, out);
        var rb = out.ribbons();
        assertEquals(1, rb.stripCount());
        assertEquals(RibbonBuffer.FACING_CROSS, rb.facingMode(0));
        assertEquals(VisualSpec.Ribbon.Style.WIND, rb.style(0));
        assertEquals(3, rb.subdivisions(0));
        assertEquals(-2f, rb.uvScroll(0));
        assertEquals(80f, rb.twistRate(0));
        assertEquals(0.5f, rb.ageFraction(0));
        rb.clear();
        int reused = rb.beginStrip(9, 2, false, null);
        assertEquals(VisualSpec.Ribbon.Style.AUTO, rb.style(reused));
        assertEquals(0, rb.subdivisions(reused));
        assertEquals(0f, rb.uvScroll(reused));
        assertEquals(0f, rb.twistRate(reused));
    }

    private static VisualSpec.Ribbon parse(String fields) {
        String json = """
                {"vdf_version":2,"id":"test:ribbon","phases":{"sweep":{"duration":1,
                "elements":[{"id":"blade","duration":1,"ribbon":{%s}}]}}}
                """.formatted(fields);
        return (VisualSpec.Ribbon) VdfJsonReader.load(json).phase("sweep").elements().getFirst().visual();
    }

    private static RibbonBuffer ribbon(int subdivisions, float softness, double[][] points) {
        var r = new RibbonBuffer(1, points.length);
        int s = r.beginStrip(0, 0, 0, false, null, RibbonBuffer.FACING_SURFACE, 8, 0);
        r.configureSlash(s, subdivisions, softness);
        for (int i = 0; i < points.length; i++) {
            r.appendPoint(s, points[i][0], 0, points[i][1], 0.4f, 1, 1, 1, 1, 0, 1, 0, i, i);
        }
        return r;
    }

    private static void appendThreeOrTwo(RibbonBuffer r, boolean three) {
        int s = r.beginStrip(0, 0, 0, false, null, RibbonBuffer.FACING_SURFACE, 8, 0);
        r.configureSlash(s, 3, 0.6f);
        if (three) {
            r.appendPoint(s, 0, 0, 0, 1, 1, 1, 1, 1, 0, 1, 0, 0, 11);
            r.setLastPointAge(0.99f);
        }
        r.appendPoint(s, 1, 0, 0, 1, 1, 1, 1, 1, 0, 1, 0, 1, 12);
        r.setLastPointAge(three ? 0.75f : 0.85f);
        r.appendPoint(s, 2, 0, 1, 1, 1, 1, 1, 1, 0, 1, 0, 2, 13);
    }
}
