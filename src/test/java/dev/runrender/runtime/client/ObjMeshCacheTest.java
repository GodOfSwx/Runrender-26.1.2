package dev.runrender.runtime.client;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
}
