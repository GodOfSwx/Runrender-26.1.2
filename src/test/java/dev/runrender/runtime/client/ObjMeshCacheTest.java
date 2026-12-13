package dev.runrender.runtime.client;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

final class ObjMeshCacheTest {
    private static final Identifier SHORT = Identifier.parse("demo:clock/face");
    private static final Identifier MODELS = Identifier.parse("demo:models/vfx/clock/face");
    private static final Identifier OBJ = Identifier.parse("demo:models/vfx/clock/face.obj");
    private static final Identifier MTL = Identifier.parse("demo:models/vfx/clock/paint.mtl");
    private static final Identifier VFX = Identifier.parse("demo:textures/vfx/paint.png");
    private static final Identifier TEXTURES = Identifier.parse("demo:textures/paint.png");
    private static final Identifier SIBLING = Identifier.parse("demo:models/vfx/clock/paint.png");

    private final List<Identifier> requests = new ArrayList<>();
    private final Map<Identifier, String> files = new HashMap<>(Map.of(
            OBJ, """
                    mtllib paint.mtl
                    v 0 0 0
                    v 1 0 0
                    v 1 1 0
                    vt 0 0.25
                    usemtl blue
                    f 1/1 2/1 3/1
                    """,
            MTL, """
                    newmtl blue
                    Kd 0.2 0.6 1
                    map_Kd Paint.png
                    """));
    private final ResourceManager resources = (ResourceManager) Proxy.newProxyInstance(
            ResourceManager.class.getClassLoader(), new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                if (method.getName().equals("listResources")) return Map.of();
                if (!method.getName().equals("getResource")) throw new AssertionError(method);
                Identifier id = (Identifier) args[0];
                requests.add(id);
                String text = files.get(id);
                return text == null ? Optional.empty() : Optional.of(new Resource(null,
                        () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
            });

    @AfterEach
    void clear() {
        ObjMeshCache.clear();
    }

    private void checkAliases(Identifier expected, Identifier... aliases) {
        ObjMesh mesh = ObjMeshCache.resolve(resources, aliases[0], false);
        assertEquals(1, mesh.triangleCount());
        assertEquals("Paint.png", mesh.defaultTextureMap());
        for (Identifier id : aliases) {
            assertSame(mesh, ObjMeshCache.resolve(resources, id, false));
            assertEquals(expected, ObjMeshCache.resolveDefaultTexture(resources, id, mesh.defaultTextureMap()));
        }
    }

    @Test
    void sharedMissingTextureIsRetriedAfterReloadAndHonorsSearchOrder() {
        assertEquals(VFX, ObjMeshCache.resolveDefaultTexture(null, SHORT, "Paint.png"));
        checkAliases(null, SHORT, OBJ, MODELS, SHORT);
        assertEquals(List.of(OBJ, MTL, VFX, TEXTURES, SIBLING), requests);

        files.put(SIBLING, "");
        files.put(VFX, "");
        requests.clear();
        VdfAssetCatalog.reload(resources);
        checkAliases(VFX, MODELS, SHORT, OBJ);
        assertEquals(List.of(OBJ, MTL, VFX), requests);
    }

    @Test
    void siblingTextureIsSharedAcrossAliasesAndUvVariantsButNotAfterReload() {
        files.put(SIBLING, "");
        checkAliases(SIBLING, OBJ, SHORT, MODELS);
        assertEquals(List.of(OBJ, MTL, VFX, TEXTURES, SIBLING), requests);
        requests.clear();
        ObjMesh flipped = ObjMeshCache.resolve(resources, SHORT, true);
        assertEquals(0.75f, flipped.uvs()[1]);
        assertEquals(SIBLING, ObjMeshCache.resolveDefaultTexture(resources, SHORT, flipped.defaultTextureMap()));
        assertEquals(List.of(OBJ, MTL), requests);

        files.remove(SIBLING);
        requests.clear();
        VdfAssetCatalog.reload(resources);
        checkAliases(null, SHORT, MODELS, OBJ);
        assertEquals(List.of(OBJ, MTL, VFX, TEXTURES, SIBLING), requests);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aLateBakeCannotRestoreThePreviousMeshAfterReload(boolean flipV) throws Exception {
        verifyLateLoad(flipV, "v 0 0 0\nv 4 0 0\nv 1 1 0\nf 1 2 3\n");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aLateMissCannotHideANewMeshAfterReload(boolean flipV) throws Exception {
        verifyLateLoad(flipV, null);
    }

    private void verifyLateLoad(boolean flipV, String oldObj) throws Exception {
        ObjMeshCache.clear();
        var old = crossReload(OBJ, oldObj, rm -> ObjMeshCache.resolve(rm, SHORT, flipV));
        if (oldObj == null) assertSame(ObjMesh.EMPTY, old);
        else assertEquals(4f, old.positions()[3]);
        requests.clear();
        var fresh = ObjMeshCache.resolve(resources, OBJ, flipV);
        assertNotSame(old, fresh);
        assertEquals(List.of(OBJ, MTL), requests);
        assertEquals("Paint.png", fresh.defaultTextureMap());
        assertEquals(1f, fresh.positions()[3]);
        assertEquals(flipV ? .75f : .25f, fresh.uvs()[1]);
        assertSame(fresh, ObjMeshCache.resolve(resources, SHORT, flipV));
        assertSame(fresh, ObjMeshCache.resolve(resources, MODELS, flipV));
        assertEquals(List.of(OBJ, MTL), requests);
    }

    @Test
    void aLateTextureMissStillCannotHideANewTextureAfterReload() throws Exception {
        files.put(VFX, "");
        assertNull(crossReload(VFX, null, rm -> ObjMeshCache.resolveDefaultTexture(rm, SHORT, VFX.toString())));
        assertEquals(VFX, ObjMeshCache.resolveDefaultTexture(resources, OBJ, VFX.toString()));
        assertEquals(VFX, ObjMeshCache.resolveDefaultTexture(resources, SHORT, VFX.toString()));
    }

    // Pause an old lookup after it selected its cache but before it can publish a hit or miss.
    private <T> T crossReload(Identifier expected, String oldText, Function<ResourceManager, T> lookup)
            throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var previous = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    assertEquals("getResource", method.getName());
                    assertEquals(expected, args[0]);
                    started.countDown();
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                    return oldText == null ? Optional.empty() : Optional.of(new Resource(null,
                            () -> new ByteArrayInputStream(oldText.getBytes(StandardCharsets.UTF_8))));
                });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> lookup.apply(previous));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                VdfAssetCatalog.reload(resources);
            } finally {
                resume.countDown();
            }
            return pending.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void explicitObjPathNamespaceAndDifferentMaterialMapsStayIndependent() {
        var explicit = Identifier.parse("demo:clock/face.obj");
        var sibling = Identifier.parse("demo:clock/paint.png");
        var other = Identifier.parse("other:clock/face");
        var direct = Identifier.parse("other:textures/blue.png");
        files.put(sibling, "");
        files.put(direct, "");
        files.put(SIBLING, "");
        assertEquals(SIBLING, ObjMeshCache.resolveDefaultTexture(resources, SHORT, "Paint.png"));
        assertEquals(sibling, ObjMeshCache.resolveDefaultTexture(resources, explicit, "Paint.png"));
        assertNull(ObjMeshCache.resolveDefaultTexture(resources, other, "Paint.png"));
        assertEquals(direct, ObjMeshCache.resolveDefaultTexture(resources, SHORT, direct.toString()));
        requests.clear();
        assertEquals(direct, ObjMeshCache.resolveDefaultTexture(resources, OBJ, direct.toString()));
        assertTrue(requests.isEmpty(), requests::toString);
    }

    @Test
    void zeroAndSubthresholdNormalsUseTheFaceNormalInBothBakes() {
        for (boolean flipV : new boolean[]{false, true}) {
            ObjMesh omitted = foldedFaces(null, flipV);
            checkFold(omitted, false, flipV);
            for (String normal : List.of("0 0 0", "0 0 5e-7", "0 0 1e-6")) {
                ObjMesh fallback = foldedFaces(normal, flipV);
                checkFold(fallback, false, flipV);
                assertArrayEquals(omitted.triIndices(), fallback.triIndices());
                assertArrayEquals(omitted.triNormals(), fallback.triNormals());
                assertArrayEquals(omitted.normals(), fallback.normals());
            }
        }
    }

    @Test
    void usableSharedNormalsRemainSmoothAndIndexedAcrossTheFold() {
        for (boolean flipV : new boolean[]{false, true}) {
            checkFold(foldedFaces("0 2e-6 0", flipV), true, flipV);
            checkFold(foldedFaces("0 7 0", flipV), true, flipV);
        }
    }

    private ObjMesh foldedFaces(String normal, boolean flipV) {
        // Adjacent triangles share the same two positions, material, UVs and optional vn.
        files.put(OBJ, """
                mtllib paint.mtl
                v 0 0 0
                v 1 0 0
                v 0 1 0
                v 0 0 1
                vt 0.25 0.125
                %1$s
                usemtl blue
                f 1/1%2$s 2/1%2$s 3/1%2$s
                f 1/1%3$s 4/1%3$s 2/1%3$s
                """.formatted(normal == null ? "" : "vn " + normal,
                normal == null ? "" : "/1", normal == null ? "" : "/-1"));
        ObjMeshCache.clear();
        ObjMesh mesh = ObjMeshCache.resolve(resources, SHORT, flipV);
        assertSame(mesh, ObjMeshCache.resolve(resources, OBJ, flipV));
        return mesh;
    }

    private static void checkFold(ObjMesh mesh, boolean smooth, boolean flipV) {
        assertEquals(2, mesh.triangleCount());
        assertEquals(2, mesh.quadCount());
        assertEquals("Paint.png", mesh.defaultTextureMap());
        for (int corner = 0; corner < 6; corner++) {
            int quad = corner / 3 * 4 + corner % 3;
            int indexed = mesh.triIndices()[corner];
            int axis = smooth || corner >= 3 ? 1 : 2; // +Z then +Y unless explicitly smoothed
            for (int d = 0; d < 3; d++) {
                assertEquals(d == axis ? 1f : 0f, mesh.normals()[3 * quad + d], 1e-6f);
                assertEquals(mesh.normals()[3 * quad + d], mesh.triNormals()[3 * indexed + d],
                        "normal at triangle corner " + corner + ", axis " + d);
                assertEquals(mesh.positions()[3 * quad + d], mesh.triPositions()[3 * indexed + d]);
                assertEquals(mesh.colors()[3 * quad + d], mesh.triColors()[3 * indexed + d]);
            }
            assertEquals(0.25f, mesh.triUvs()[2 * indexed]);
            assertEquals(flipV ? 0.875f : 0.125f, mesh.triUvs()[2 * indexed + 1]);
        }
        assertEquals(smooth ? 4 : 6, mesh.gpuVertexCount());
    }
}
