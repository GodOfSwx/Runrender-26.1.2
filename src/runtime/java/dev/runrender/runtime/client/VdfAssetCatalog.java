package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.Util;
import net.minecraft.util.profiling.ProfilerFiller;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Discovers and parses v2 VDF assets from client ResourceManager cleanly with async prepare/apply snapshots. */
public final class VdfAssetCatalog {
    private static final Logger LOGGER = LogUtils.getLogger();

    public record Entry(
            Identifier id,
            SkillDefinition definition,
            List<String> phases,
            boolean hasVolume,
            String error
    ) {
        public boolean isValid() {
            return definition != null && error == null;
        }
    }

    public record CatalogSnapshot(Map<Identifier, Entry> byId, List<Entry> entries, long generation) {}

    private static volatile CatalogSnapshot snapshot = new CatalogSnapshot(Map.of(), List.of(), 0L);

    private VdfAssetCatalog() {}

    public static SimplePreparableReloadListener<Map<Identifier, Entry>> createReloadListener() {
        return new SimplePreparableReloadListener<>() {
            @Override
            protected Map<Identifier, Entry> prepare(ResourceManager rm, ProfilerFiller profiler) {
                return loadFromResources(rm);
            }

            @Override
            protected void apply(Map<Identifier, Entry> prepared, ResourceManager rm, ProfilerFiller profiler) {
                applyPrepared(prepared);
            }
        };
    }

    public static CompletableFuture<CatalogSnapshot> reloadAsync(ResourceManager rm, Executor mainThreadExecutor) {
        return CompletableFuture.supplyAsync(() -> loadFromResources(rm), Util.backgroundExecutor())
                .thenApplyAsync(VdfAssetCatalog::applyPrepared, mainThreadExecutor);
    }

    public static void reload(ResourceManager rm) {
        applyPrepared(loadFromResources(rm));
    }

    static synchronized CatalogSnapshot applyPrepared(Map<Identifier, Entry> prepared) {
        ObjMeshCache.clear();
        DistortionPipeline.clear();
        RibbonTextures.release();
        Map<Identifier, Entry> copy = Collections.unmodifiableMap(new LinkedHashMap<>(prepared));
        List<Entry> list = List.copyOf(copy.values());
        CatalogSnapshot next = new CatalogSnapshot(copy, list, snapshot.generation() + 1L);
        snapshot = next;
        SkillVdfContractAudit.auditLoadedCatalogs();
        return next;
    }

    static Map<Identifier, Entry> loadFromResources(ResourceManager rm) {
        if (rm == null) return Map.of();
        Map<Identifier, Resource> raw = rm.listResources("vdf", id -> id.getPath().endsWith(".vdf.json"));
        List<Identifier> keys = new ArrayList<>(raw.keySet());
        keys.sort(Comparator.comparing(Identifier::toString));

        Map<Identifier, Entry> parsed = new LinkedHashMap<>(keys.size());
        for (Identifier resId : keys) {
            String path = resId.getPath();
            String assetPath = path.substring("vdf/".length(), path.length() - ".vdf.json".length());
            Identifier assetId = Identifier.fromNamespaceAndPath(resId.getNamespace(), assetPath);
            try (var stream = raw.get(resId).open()) {
                String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                SkillDefinition def = VdfJsonReader.load(json);
                List<String> phases = new ArrayList<>(def.phases().keySet());
                boolean volume = hasAnyVolume(def);
                parsed.put(assetId, new Entry(assetId, def, List.copyOf(phases), volume, null));
            } catch (Exception ex) {
                LOGGER.warn("Failed to parse VDF {}: {}", resId, ex.getMessage());
                parsed.put(assetId, new Entry(assetId, null, List.of(), false, ex.getMessage()));
            }
        }
        return parsed;
    }

    public static List<Entry> list(ResourceManager rm) {
        CatalogSnapshot snap = snapshot;
        if (snap.entries().isEmpty() && rm != null) {
            synchronized (VdfAssetCatalog.class) {
                snap = snapshot;
                if (snap.entries().isEmpty()) {
                    snap = applyPrepared(loadFromResources(rm));
                }
            }
        }
        return snap.entries();
    }

    public static Entry entry(Identifier id) {
        return id == null ? null : snapshot.byId().get(id);
    }

    public static long generation() {
        return snapshot.generation();
    }

    public static SkillDefinition getOrLoad(ResourceManager rm, Identifier assetId) throws IOException {
        Entry cached = entry(assetId);
        if (cached != null) {
            if (cached.isValid()) {
                return cached.definition();
            }
            throw new IOException("Cached VDF asset '" + assetId + "' failed to load: " + cached.error());
        }
        return loadOrReload(rm, assetId);
    }

    public static SkillDefinition loadOrReload(ResourceManager rm, Identifier assetId) throws IOException {
        Identifier resId = Identifier.fromNamespaceAndPath(assetId.getNamespace(), "vdf/" + assetId.getPath() + ".vdf.json");
        try (var stream = rm.getResourceOrThrow(resId).open()) {
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            SkillDefinition def = VdfJsonReader.load(json);
            synchronized (VdfAssetCatalog.class) {
                CatalogSnapshot prev = snapshot;
                Map<Identifier, Entry> nextMap = new LinkedHashMap<>(prev.byId());
                nextMap.put(assetId, new Entry(
                        assetId, def, List.copyOf(def.phases().keySet()), hasAnyVolume(def), null));
                Map<Identifier, Entry> frozen = Collections.unmodifiableMap(nextMap);
                snapshot = new CatalogSnapshot(frozen, List.copyOf(frozen.values()), prev.generation() + 1L);
            }
            return def;
        }
    }

    private static boolean hasAnyVolume(SkillDefinition def) {
        for (SkillDefinition.PhaseSpec p : def.phases().values()) {
            for (SkillDefinition.ElementSpec e : p.elements()) {
                if (e.visual() instanceof VisualSpec.VolumeSmoke) return true;
            }
        }
        return false;
    }
}
