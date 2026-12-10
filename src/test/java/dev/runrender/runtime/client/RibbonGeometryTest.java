package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.RibbonSpline;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonGeometryTest {
    @Test
    void demoKeepsSameSweepForBaselineAndAddsBoundedQuadsForSlash() throws IOException {
        var def = demo();
        var id = Identifier.parse("runrender:ribbon_test/crescent_slash");
        var v2 = create(1, id, def, "slash");
        var baseline = create(2, id, def, "baseline");
        for (int i = 0; i < 6; i++) {
            assertTrue(v2.tick(null));
            assertTrue(baseline.tick(null));
        }
        assertEquals(VisualSpec.Ribbon.Style.AUTO, ((VisualSpec.Ribbon) def.phase("baseline").elements().getFirst().visual()).style());
        int oldQuads = baseline.extract(cameraAt(new Vec3(0, 4, -5)), 0.5f).ribbonQuads;
        int improved = v2.extract(cameraAt(new Vec3(0, 4, -5)), 0.5f).ribbonQuads;
        assertTrue(oldQuads > 5);
        assertTrue(improved > oldQuads);
        assertTrue(improved <= RibbonSpline.MAX_OUTPUT_POINTS - 1);
        assertEquals(improved, v2.extract(cameraAt(new Vec3(8, 1, 3)), 0.5f).ribbonQuads);
        for (int i = 0; i < 18; i++) v2.tick(null);
        assertEquals(0, v2.extract(cameraAt(new Vec3(0, 4, -5)), 1.0f).ribbonQuads);
    }

    @Test
    void oneVanillaTexturedQuadPerSegmentAndFeatheredAsymmetricProfile() {
        var geometry = new VfxGeometry(1);
        geometry.begin(cameraAt(new Vec3(0, 3, -5)));
        var input = new RibbonBuffer(1, 3);
        int s = input.beginStrip(0, 0, 0, false, null, RibbonBuffer.FACING_SURFACE, 8, 0);
        input.configureSlash(s, 3, 0.48f);
        input.appendPoint(s, -1, 1, 0, 0.4f, 1, 1, 1, 1, 0, 1, 0, 0);
        input.appendPoint(s, 0, 1, 0.1, 0.4f, 1, 1, 1, 1, 0, 1, 0, 1);
        input.appendPoint(s, 1, 1, 0.5, 0.4f, 1, 1, 1, 1, 0, 1, 0, 2);
        var batch = geometry.batch(RibbonTextures.SLASH, false);
        assertSame(RenderTypes.entityTranslucentEmissive(RibbonTextures.SLASH), batch.renderType());
        assertEquals(6, VfxPlayback.submitSlash(geometry, batch, new RibbonSpline().smooth(input, 0)));
        assertEquals(6, geometry.texturedQuads());

        int sharp = RibbonTextures.slashPixel(0.83, 0.2);
        int soft = RibbonTextures.slashPixel(0.24, 0.2);
        assertTrue(ARGB.alpha(sharp) > ARGB.alpha(soft));
        assertTrue(ARGB.blue(sharp) > ARGB.blue(soft));
        assertEquals(0, ARGB.alpha(RibbonTextures.slashPixel(0, 0.2)));
        assertEquals(0, ARGB.alpha(RibbonTextures.slashPixel(1, 0.2)));
    }

    private static SkillDefinition demo() throws IOException {
        try (var stream = RibbonGeometryTest.class.getResourceAsStream(
                "/assets/runrender/vdf/ribbon_test/crescent_slash.vdf.json")) {
            assertNotNull(stream);
            return VdfJsonReader.load(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static VfxPlayback create(int id, Identifier asset, SkillDefinition def, String phase) {
        return new VfxPlayback(id, asset, def, phase, false, -1, false, Vec3.ZERO,
                VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
    }

    private static CameraRenderState cameraAt(Vec3 pos) {
        var state = new CameraRenderState();
        state.pos = pos;
        state.orientation = new Quaternionf();
        return state;
    }
}
