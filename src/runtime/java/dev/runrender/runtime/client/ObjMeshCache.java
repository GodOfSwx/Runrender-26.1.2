package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.PngInfo;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Thread-safe cache of baked {@link ObjMesh} instances resolved from client resource packs. */
public final class ObjMeshCache {
    private static final Logger LOGGER = LogUtils.getLogger();
    // Bound both the encoded input and the decoded RGBA image on the first texture bind.
    private static final int MAX_ALPHA_PROBE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ALPHA_PROBE_PIXELS = 1024 * 1024;
    private static volatile Generation generation = new Generation();

    private static final class Generation {
        final Map<Identifier, Boolean> translucent = new ConcurrentHashMap<>();
        final Map<Identifier, ObjMesh> normal = new ConcurrentHashMap<>();
        final Map<Identifier, ObjMesh> flipped = new ConcurrentHashMap<>();
        final Map<Identifier, Map<String, Optional<Identifier>>> textures = new ConcurrentHashMap<>();
    }

    private ObjMeshCache() {}

    public static void clear() {
        // In-flight loads may finish, but hits, misses and aliases stay in the retired maps.
        generation = new Generation();
        GpuMeshCache.clear();
    }

    public static void putForTest(Identifier id, boolean flipV, ObjMesh mesh) {
        Identifier normalized = normalizeResourceId(id);
        meshCache(flipV).put(normalized, mesh != null ? mesh : ObjMesh.EMPTY);
    }

    static int cachedMeshCountForTest() {
        var current = generation;
        return current.normal.size() + current.flipped.size();
    }

    /** One classification per pack generation, shared by explicit and OBJ map_Kd textures. */
    static boolean hasTranslucentTexels(ResourceProvider resources, Identifier id) {
        var cache = generation.translucent;
        Boolean cached = cache.get(id);
        if (cached != null) return cached;
        // Construct the capturing loader only on a miss. Retired loads cannot populate the next generation.
        return cache.computeIfAbsent(id, key -> probeAlpha(resources, key));
    }

    private static boolean probeAlpha(ResourceProvider resources, Identifier id) {
        try (var input = resources.open(id)) {
            byte[] bytes = input.readNBytes(MAX_ALPHA_PROBE_BYTES + 1);
            if (bytes.length > MAX_ALPHA_PROBE_BYTES) return false;
            var info = PngInfo.fromBytes(bytes);
            if (info.width() <= 0 || info.height() <= 0
                    || (long) info.width() * info.height() > MAX_ALPHA_PROBE_PIXELS) return false;
            try (var image = NativeImage.read(bytes)) {
                // Alpha 0/255 alone is a cutout: the shader already discards the holes.
                return image.computeTransparency().hasTranslucent();
            }
        } catch (IOException | RuntimeException ignored) {
            // Missing, unsupported or unreadable pack resources retain the original tint-only policy.
            return false;
        }
    }

    public static Identifier resolveDefaultTexture(ResourceManager rm, Identifier objId, String mapKd) {
        if (objId == null || mapKd == null || mapKd.isBlank()) return null;
        if (rm == null) {
            return guessDefaultTextureId(objId, mapKd);
        }
        var cache = generation.textures;
        var textures = cache.get(objId);
        Identifier normalized = null;
        if (textures == null) {
            // As with baked meshes, share hits and misses but keep raw-ID hot lookups allocation-free.
            normalized = normalizeResourceId(objId);
            textures = cache.computeIfAbsent(normalized, ignored -> new ConcurrentHashMap<>());
            if (!normalized.equals(objId)) cache.putIfAbsent(objId, textures);
        }
        var cached = textures.get(mapKd);
        if (cached == null) {
            if (normalized == null) normalized = normalizeResourceId(objId);
            Optional<Identifier> loaded = findTextureResource(rm, normalized, mapKd);
            var existingTex = textures.putIfAbsent(mapKd, loaded);
            cached = existingTex != null ? existingTex : loaded;
        }
        return cached.orElse(null);
    }

    private static Identifier guessDefaultTextureId(Identifier objId, String mapKd) {
        if (mapKd.indexOf(':') >= 0) return Identifier.tryParse(mapKd.toLowerCase(Locale.ROOT));
        String cleaned = mapKd.replace('\\', '/');
        int slash = cleaned.lastIndexOf('/');
        String file = (slash >= 0 ? cleaned.substring(slash + 1) : cleaned).toLowerCase(Locale.ROOT);
        return Identifier.tryParse(objId.getNamespace() + ":textures/vfx/" + file);
    }

    private static Optional<Identifier> findTextureResource(ResourceManager rm, Identifier objId, String mapKd) {
        String cleaned = mapKd.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (cleaned.indexOf(':') >= 0) {
            Identifier direct = Identifier.tryParse(cleaned);
            return direct != null && rm.getResource(direct).isPresent() ? Optional.of(direct) : Optional.empty();
        }
        int slash = cleaned.lastIndexOf('/');
        String file = slash >= 0 ? cleaned.substring(slash + 1) : cleaned;
        String objPath = objId.getPath();
        int objSlash = objPath.lastIndexOf('/');
        String objDir = objSlash >= 0 ? objPath.substring(0, objSlash + 1) : "";
        String[] candidates = {
                objId.getNamespace() + ":textures/vfx/" + file,
                objId.getNamespace() + ":textures/" + file,
                objId.getNamespace() + ":" + objDir + file
        };
        for (String raw : candidates) {
            Identifier candidate = Identifier.tryParse(raw);
            if (candidate != null && rm.getResource(candidate).isPresent()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public static ObjMesh resolve(ResourceManager rm, Identifier id, boolean flipV) {
        if (id == null) return ObjMesh.EMPTY;
        var cache = meshCache(flipV);
        ObjMesh cached = cache.get(id);
        if (cached != null) return cached;
        Identifier normalized = normalizeResourceId(id);
        ObjMesh mesh = cache.get(normalized);
        if (mesh == null) {
            mesh = loadMesh(cache, rm, normalized, flipV);
        }
        if (mesh != null && !normalized.equals(id)) cache.putIfAbsent(id, mesh);
        return mesh == null ? ObjMesh.EMPTY : mesh;
    }

    private static Map<Identifier, ObjMesh> meshCache(boolean flipV) {
        var current = generation;
        return flipV ? current.flipped : current.normal;
    }

    private static ObjMesh loadMesh(Map<Identifier, ObjMesh> cache, ResourceManager rm, Identifier normalized, boolean flipV) {
        ObjMesh existing = cache.get(normalized);
        if (existing != null) return existing;
        ObjMesh loaded;
        if (ProceduralMesh3D.isProcedural(normalized)) {
            loaded = ProceduralMesh3D.build(normalized, flipV);
        } else if (rm == null) {
            return null;
        } else {
            loaded = loadUncached(rm, normalized, flipV);
        }
        ObjMesh raced = cache.putIfAbsent(normalized, loaded);
        return raced != null ? raced : loaded;
    }

    public static Identifier normalizeResourceId(Identifier id) {
        if (ProceduralMesh3D.isProcedural(id)) return id;
        String path = id.getPath();
        if (path.endsWith(".obj")) return id;
        String expanded = path.startsWith("models/") ? path + ".obj" : "models/vfx/" + path + ".obj";
        return Identifier.fromNamespaceAndPath(id.getNamespace(), expanded);
    }

    private static ObjMesh loadUncached(ResourceManager rm, Identifier objId, boolean flipV) {
        Optional<Resource> resOpt = rm.getResource(objId);
        if (resOpt.isEmpty()) {
            LOGGER.warn("OBJ mesh resource not found: {}", objId);
            return ObjMesh.EMPTY;
        }
        try (var stream = resOpt.get().open()) {
            String objSource = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            String mtlName = ObjMesh.extractFirstMtllib(objSource);
            String mtlSource = loadSiblingMtl(rm, objId, mtlName);
            return ObjMesh.parse(objSource, mtlSource, flipV);
        } catch (Exception ex) {
            LOGGER.warn("Failed to load OBJ mesh {}: {}", objId, ex.getMessage());
            return ObjMesh.EMPTY;
        }
    }

    private static String loadSiblingMtl(ResourceManager rm, Identifier objId, String mtlName) {
        if (mtlName == null) return null;
        Identifier mtlId;
        if (mtlName.indexOf(':') >= 0) {
            mtlId = Identifier.tryParse(mtlName);
        } else {
            String p = objId.getPath();
            int slash = p.lastIndexOf('/');
            String baseDir = slash >= 0 ? p.substring(0, slash + 1) : "";
            mtlId = Identifier.tryParse(objId.getNamespace() + ":" + baseDir + mtlName);
        }
        if (mtlId == null) return null;
        Optional<Resource> mtlOpt = rm.getResource(mtlId);
        if (mtlOpt.isEmpty()) return null;
        try (var stream = mtlOpt.get().open()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            LOGGER.warn("Failed to load sibling MTL {}: {}", mtlId, ex.getMessage());
            return null;
        }
    }
}
