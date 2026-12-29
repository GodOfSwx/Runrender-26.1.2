package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

final class GpuMeshTextureAlphaTest {
    private static final Identifier GLASS = Identifier.parse("minecraft:textures/block/white_stained_glass.png");
    private final SimpleTexture bound = new SimpleTexture(GLASS);
    private int opens;

    @AfterEach void clear() {
        ObjMeshCache.clear();
    }

    @Test void auditCardsWithOpaqueTintUseReadOnlyDepthAndSortBackToFrontFromEitherSide() throws IOException {
        var def = VdfJsonReader.load(readFixture("vdf/texture_alpha.vdf.json"));
        var card = ObjMesh.parse(readFixture("models/vfx/alpha_card.obj"), null, false);
        ObjMeshCache.putForTest(Identifier.parse("doma_audit:models/vfx/alpha_card.obj"), false, card);
        var effect = new VfxPlayback(1, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(effect.tick(null));
        var resources = texture(png(255, 0, 102));
        var camera = new CameraRenderState();
        for (int z : new int[]{-5, 5}) {
            camera.pos = new Vec3(0, 0, z);
            var view = new Matrix4f().rotationY(z < 0 ? (float) Math.PI : 0f);
            var geometry = effect.extract(camera, 1, true);
            assertEquals(2, geometry.gpuMeshDrawCount());
            int[] order = {0, 1};
            long[] keys = new long[2];
            for (int i = 0; i < 2; i++) {
                var draw = geometry.gpuMeshDraw(i);
                assertEquals(GLASS, draw.texture);
                assertEquals(255, ARGB.alpha(draw.argb));
                boolean translucent = GpuMeshCache.needsTranslucentPass(draw, bound, resources);
                assertTrue(translucent);
                for (boolean cull : new boolean[]{false, true}) {
                    var pipeline = GpuMeshCache.selectPipeline(draw.additive, translucent, cull);
                    assertFalse(pipeline.getDepthStencilState().writeDepth());
                    assertEquals(cull, pipeline.isCull());
                }
                var modelView = new Matrix4f(view).translate(draw.relX, draw.relY, draw.relZ);
                keys[i] = GpuMeshCache.buildTranslucentSortKey(modelView, true, 1);
            }
            GpuMeshCache.sortDrawOrder(order, keys, 2);
            assertArrayEquals(z < 0 ? new int[]{1, 0} : new int[]{0, 1}, order);
        }
        assertEquals(1, opens);
    }

    @Test void offAxisLayersSortBySignedViewDepthRatherThanSphericalDistance() {
        var near = new Matrix4f().translation(12, 0, -10);
        var far = new Matrix4f().translation(0, 0, -12);
        var behind = new Matrix4f().translation(-20, 0, 30);
        var view = new Matrix4f();
        for (int turn = 0; turn < 2; turn++) {
            if (turn != 0) view.rotationY((float) (Math.PI / 2));
            int[] order = {0, 1, 2};
            long[] keys = {
                    GpuMeshCache.buildTranslucentSortKey(new Matrix4f(view).mul(near), true, 1),
                    GpuMeshCache.buildTranslucentSortKey(new Matrix4f(view).mul(far), true, 1),
                    GpuMeshCache.buildTranslucentSortKey(new Matrix4f(view).mul(behind), true, 1)
            };
            GpuMeshCache.sortDrawOrder(order, keys, keys.length);
            assertArrayEquals(turn == 0 ? new int[]{1, 0, 2} : new int[]{0, 1, 2}, order);
        }
    }

    @Test void opaqueAndCutoutKeepDepthAndReloadInvalidatesPositiveAndNegativeResults() throws IOException {
        var draw = opaqueDraw();
        for (int alpha : new int[]{255, 0, 254, 0}) {
            ObjMeshCache.clear();
            var resources = texture(png(255, alpha));
            for (int i = 0; i < 512; i++) {
                boolean translucent = GpuMeshCache.needsTranslucentPass(draw, bound, resources);
                var pipeline = GpuMeshCache.selectPipeline(false, translucent, true);
                assertEquals(alpha != 254, pipeline.getDepthStencilState().writeDepth());
            }
        }
        assertEquals(4, opens);
    }

    @Test void whiteCustomAdditiveTintAndFlatDissolveNeverNeedToProbe() throws IOException {
        var draw = opaqueDraw();
        var resources = texture(png(102));
        draw.texture = null;
        assertFalse(GpuMeshCache.needsTranslucentPass(draw, bound, resources));
        draw.texture = GLASS;
        assertFalse(GpuMeshCache.needsTranslucentPass(draw, new SimpleTexture(GLASS) {}, resources));
        draw.argb = 0x80ffffff;
        draw.additive = true;
        assertFalse(GpuMeshCache.needsTranslucentPass(draw, bound, resources));
        draw.additive = false;
        assertTrue(GpuMeshCache.needsTranslucentPass(draw, bound, resources));
        draw.argb = 0xffffffff;
        draw.mesh = ObjMesh.parse("v 0 0 0\nv 1 0 0\nv 0 0 1\nf 1 2 3\n", null, false);
        draw.dissolve = 0.5f;
        assertTrue(GpuMeshCache.needsTranslucentPass(draw, bound, resources));
        assertEquals(0, opens);
    }

    @Test void oversizedAlphaCapableTextureUsesReadOnlyDepthButRgbDoesNot() throws IOException {
        var draw = opaqueDraw();
        var rgba = new BufferedImage(2048, 1024, BufferedImage.TYPE_INT_ARGB);
        rgba.setRGB(0, 0, 0x80ffffff);
        var alphaResources = texture(png(rgba));
        assertEquals(ObjMeshCache.TextureAlpha.OVER_BUDGET, ObjMeshCache.textureAlpha(alphaResources, GLASS));
        boolean translucent = GpuMeshCache.needsTranslucentPass(draw, bound, alphaResources);
        assertTrue(translucent);
        assertFalse(GpuMeshCache.selectPipeline(false, translucent, true).getDepthStencilState().writeDepth());
        assertEquals(1, opens);

        ObjMeshCache.clear();
        var rgb = new BufferedImage(2048, 1024, BufferedImage.TYPE_INT_RGB);
        var rgbResources = texture(png(rgb));
        assertEquals(ObjMeshCache.TextureAlpha.OPAQUE_OR_CUTOUT, ObjMeshCache.textureAlpha(rgbResources, GLASS));
        translucent = GpuMeshCache.needsTranslucentPass(draw, bound, rgbResources);
        assertFalse(translucent);
        assertTrue(GpuMeshCache.selectPipeline(false, translucent, true).getDepthStencilState().writeDepth());
        assertEquals(2, opens);
    }

    @Test void alphaCapablePngOverEncodedBudgetUsesTheSameConservativePath() throws IOException {
        byte[] source = png(102);
        int header = 33;
        int chunkBytes = 4 * 1024 * 1024;
        byte[] expanded = new byte[source.length + chunkBytes + 12];
        var out = ByteBuffer.wrap(expanded);
        out.put(source, 0, header).putInt(chunkBytes);
        int crcStart = out.position();
        out.putInt(0x72725061); // rrPa: private, safe-to-copy ancillary chunk
        out.position(out.position() + chunkBytes);
        var crc = new CRC32();
        crc.update(expanded, crcStart, chunkBytes + 4);
        out.putInt((int) crc.getValue()).put(source, header, source.length - header);

        var resources = texture(expanded);
        assertEquals(ObjMeshCache.TextureAlpha.OVER_BUDGET, ObjMeshCache.textureAlpha(resources, GLASS));
        assertTrue(GpuMeshCache.needsTranslucentPass(opaqueDraw(), bound, resources));
        assertEquals(1, opens);
    }

    @Test void badResourceRetainsTintOnlyPolicyUntilReload() throws IOException {
        var draw = opaqueDraw();
        var invalid = texture(new byte[]{1, 2, 3});
        assertEquals(ObjMeshCache.TextureAlpha.UNAVAILABLE, ObjMeshCache.textureAlpha(invalid, GLASS));
        assertFalse(GpuMeshCache.needsTranslucentPass(draw, bound, invalid));
        var valid = texture(png(102));
        assertFalse(GpuMeshCache.needsTranslucentPass(draw, bound, valid));
        ObjMeshCache.clear();
        assertTrue(GpuMeshCache.needsTranslucentPass(draw, bound, valid));
        assertEquals(2, opens);
    }

    @Test void oversizedHeaderOnlyAndMalformedPngsRetainTintOnlyPolicy() throws IOException {
        byte[] valid = png(new BufferedImage(1025, 1024, BufferedImage.TYPE_INT_ARGB));
        byte[] headerOnly = Arrays.copyOf(valid, 33);
        byte[] badCrc = valid.clone();
        badCrc[32] ^= 1;
        byte[] badChunk = valid.clone();
        badChunk[37] = '!';
        for (byte[] malformed : new byte[][]{headerOnly, badCrc, badChunk}) {
            ObjMeshCache.clear();
            var resources = texture(malformed);
            assertEquals(ObjMeshCache.TextureAlpha.UNAVAILABLE, ObjMeshCache.textureAlpha(resources, GLASS));
            assertFalse(GpuMeshCache.needsTranslucentPass(opaqueDraw(), bound, resources));
        }
        assertEquals(3, opens);
    }

    private static String readFixture(String relative) throws IOException {
        try (var resource = GpuMeshTextureAlphaTest.class
                .getResourceAsStream("/fixtures/audit-client-motion/" + relative)) {
            assertNotNull(resource, "Missing audit client fixture " + relative);
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static VfxGeometry.GpuMeshDraw opaqueDraw() {
        var draw = new VfxGeometry.GpuMeshDraw();
        draw.texture = GLASS;
        draw.argb = 0xffffffff;
        return draw;
    }

    private ResourceProvider texture(byte[] bytes) {
        return id -> {
            assertEquals(GLASS, id);
            return Optional.of(new Resource(null, () -> {
                opens++;
                return new ByteArrayInputStream(bytes);
            }));
        };
    }

    private static byte[] png(int... alpha) throws IOException {
        var image = new BufferedImage(alpha.length, 1, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < alpha.length; x++) image.setRGB(x, 0, alpha[x] << 24 | 0x00ffffff);
        return png(image);
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        return bytes.toByteArray();
    }
}
