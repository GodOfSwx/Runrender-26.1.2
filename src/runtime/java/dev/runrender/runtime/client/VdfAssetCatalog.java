package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.contract.VdfReadBudget;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Util;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

/** Discovers and parses v2 VDF assets from client ResourceManager cleanly with async prepare/apply snapshots. */
public final class VdfAssetCatalog {
    private static final Logger LOGGER = LogUtils.getLogger();

    public record Entry(
            Identifier id,
            SkillDefinition definition,
            List<String> phases,
            boolean hasVolume,
            String error,
            int sourceBytes
    ) {
        public Entry(Identifier id, SkillDefinition definition, List<String> phases, boolean hasVolume, String error) {
            this(id, definition, phases, hasVolume, error, 0);
        }

        public boolean isValid() {
            return definition != null && error == null;
        }
    }

    public record CatalogSnapshot(Map<Identifier, Entry> byId, List<Entry> entries, long generation, int sourceBytes) {
        public CatalogSnapshot(Map<Identifier, Entry> byId, List<Entry> entries, long generation) {
            this(byId, entries, generation, entries.stream().mapToInt(Entry::sourceBytes).sum());
        }
    }

    private static volatile CatalogSnapshot snapshot = new CatalogSnapshot(Map.of(), List.of(), 0L);
    // A complete scan may be empty. Loading a single preview also advances generation.
    private static volatile boolean scanned;

    // Guarded by the catalog monitor. A pack reload owns the resource lifecycle:
    // a single preview or a Workbench refresh must not cancel its apply.
    private static long packRequest;
    private static long workbenchRequest;

    private VdfAssetCatalog() {}

    public static PreparableReloadListener createReloadListener() {
        // Claim before scheduling prepare: background workers may run in reverse order.
        return (state, background, barrier, main) -> {
            long request = beginPackReload();
            return CompletableFuture.supplyAsync(() -> loadFromResources(state.resourceManager()), background)
                    .thenCompose(barrier::wait)
                    .thenAcceptAsync(prepared -> applyPackReload(request, prepared), main);
        };
    }

    private static synchronized long beginPackReload() {
        workbenchRequest++;
        return ++packRequest;
    }

    private static synchronized void applyPackReload(long request, Map<Identifier, Entry> prepared) {
        if (request == packRequest) applyPrepared(prepared);
    }

    /** A superseded Workbench request completes with null, without touching render resources. */
    public static CompletableFuture<CatalogSnapshot> reloadAsync(ResourceManager rm, Executor mainThreadExecutor) {
        long request;
        synchronized (VdfAssetCatalog.class) {
            request = ++workbenchRequest;
        }
        return CompletableFuture.supplyAsync(() -> loadFromResources(rm), Util.backgroundExecutor())
                .handleAsync((prepared, error) -> {
                    synchronized (VdfAssetCatalog.class) {
                        if (request != workbenchRequest) return null;
                        if (error instanceof CompletionException failure) throw failure;
                        if (error != null) throw new CompletionException(error);
                        return applyPrepared(prepared);
                    }
                }, mainThreadExecutor);
    }

    public static void reload(ResourceManager rm) {
        long request = beginPackReload();
        applyPackReload(request, loadFromResources(rm));
    }

    static synchronized CatalogSnapshot applyPrepared(Map<Identifier, Entry> prepared) {
        Map<Identifier, Entry> copy = Collections.unmodifiableMap(new LinkedHashMap<>(prepared));
        List<Entry> list = List.copyOf(copy.values());
        CatalogSnapshot next = new CatalogSnapshot(copy, list, snapshot.generation() + 1L);
        releaseRenderResources();
        snapshot = next;
        scanned = true;
        SkillVdfContractAudit.auditLoadedCatalogs();
        return next;
    }

    static synchronized void releaseRenderResources() {
        // Logout and publication both retire callbacks from the previous resource set.
        workbenchRequest++;
        ObjMeshCache.clear();
        VfxGeometry.clearTextureCache();
        DistortionPipeline.clear();
        VolumeRaymarchPipeline.clear();
        SoftVolumePipeline.clear();
        ArcGlowTextures.release();
        RibbonTextures.release();
        ClientTerrainEffects.releaseTextures();
    }

    static Map<Identifier, Entry> loadFromResources(ResourceManager rm) {
        if (rm == null) return Map.of();
        Map<Identifier, Resource> raw = rm.listResources("vdf", id -> id.getPath().endsWith(".vdf.json"));
        // ResourceManager already materialized the map. Keep the extra sorted index bounded.
        var keys = new TreeSet<>(Comparator.comparing(Identifier::getNamespace).thenComparing(Identifier::getPath));
        for (Identifier id : raw.keySet()) {
            keys.add(id);
            if (keys.size() > VdfReadBudget.MAX_FILES) keys.pollLast();
        }
        if (keys.size() < raw.size()) {
            LOGGER.warn("VDF catalog contains {} files, loading the first {} in identifier order", raw.size(), keys.size());
        }

        var budget = new VdfReadBudget();
        Map<Identifier, Entry> parsed = new LinkedHashMap<>(keys.size());
        for (Identifier resId : keys) {
            if (budget.exhausted()) {
                LOGGER.warn("VDF catalog limit reached after {} of {} files ({} bytes), starting at {}",
                        parsed.size(), keys.size(), budget.bytesUsed(), resId);
                break;
            }
            String path = resId.getPath();
            String assetPath = path.substring("vdf/".length(), path.length() - ".vdf.json".length());
            Identifier assetId = Identifier.fromNamespaceAndPath(resId.getNamespace(), assetPath);
            try (var stream = raw.get(resId).open()) {
                parsed.put(assetId, readEntry(assetId, stream, budget));
            } catch (Exception ex) {
                LOGGER.warn("Failed to parse VDF {}: {}", resId, ex.getMessage());
                parsed.put(assetId, new Entry(assetId, null, List.of(), false, ex.getMessage()));
            }
        }
        return parsed;
    }

    static boolean hasScanned() {
        return scanned;
    }

    public static List<Entry> list(ResourceManager rm) {
        if (rm != null && !scanned) {
            synchronized (VdfAssetCatalog.class) {
                if (!scanned) reload(rm);
            }
        }
        return snapshot.entries();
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

    private static Entry readEntry(Identifier id, java.io.InputStream stream, VdfReadBudget budget) throws IOException {
        int before = budget.bytesUsed();
        SkillDefinition def = VdfJsonReader.load(budget.readJson(stream));
        return new Entry(id, def, List.copyOf(def.phases().keySet()), hasAnyVolume(def), null,
                budget.bytesUsed() - before);
    }

    public static SkillDefinition loadOrReload(ResourceManager rm, Identifier assetId) throws IOException {
        CatalogSnapshot prev = snapshot;
        Entry existing = prev.byId().get(assetId);
        if (existing == null && prev.entries().size() >= VdfReadBudget.MAX_FILES) {
            throw new IOException("VDF catalog already contains " + VdfReadBudget.MAX_FILES + " files");
        }
        var budget = new VdfReadBudget(prev.sourceBytes() - (existing == null ? 0 : existing.sourceBytes()));
        if (budget.exhausted()) throw new IOException("VDF byte budget exhausted");
        Identifier resId = Identifier.fromNamespaceAndPath(assetId.getNamespace(), "vdf/" + assetId.getPath() + ".vdf.json");
        Entry next;
        try (var stream = rm.getResourceOrThrow(resId).open()) {
            next = readEntry(assetId, stream, budget);
        }
        synchronized (VdfAssetCatalog.class) {
            if (snapshot != prev) throw new IOException("VDF catalog changed while loading " + assetId);
            Map<Identifier, Entry> nextMap = new LinkedHashMap<>(prev.byId());
            nextMap.put(assetId, next);
            workbenchRequest++;
            snapshot = new CatalogSnapshot(Collections.unmodifiableMap(nextMap), List.copyOf(nextMap.values()),
                    prev.generation() + 1L, budget.bytesUsed());
        }
        return next.definition();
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
