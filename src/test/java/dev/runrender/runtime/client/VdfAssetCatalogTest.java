package dev.runrender.runtime.client;

import dev.runrender.contract.VdfReadBudget;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class VdfAssetCatalogTest {
    private static final String VDF = """
            {"vdf_version":2,"id":"demo:flare","phases":{"show":{"duration":1,
              "elements":[{"id":"a","duration":1,"plane":{"width":1,"height":1}}]}}}
            """;

    @Test
    void readsOnlyOneBytePastLimitAndCountsUtf8Bytes() throws IOException {
        var stream = new ByteArrayInputStream(new byte[VdfReadBudget.MAX_FILE_BYTES + 10]);
        var budget = new VdfReadBudget();
        assertThrows(IOException.class, () -> budget.readJson(stream));
        assertEquals(9, stream.available());
        byte[] utf8 = "khói".getBytes(StandardCharsets.UTF_8);
        var last = new VdfReadBudget(VdfReadBudget.MAX_TOTAL_BYTES - utf8.length);
        assertEquals("khói", last.readJson(new ByteArrayInputStream(utf8)));
        assertTrue(last.exhausted());
        assertThrows(IOException.class, () -> last.readJson(stream));
        assertEquals(9, stream.available());
    }

    @Test
    void fullScanOpensOnlyTheFirstFilesInIdentifierOrder() {
        var opens = new AtomicInteger();
        byte[] bytes = VDF.getBytes(StandardCharsets.UTF_8);
        var resource = new Resource(null, () -> {
            opens.incrementAndGet();
            return new ByteArrayInputStream(bytes);
        });
        Map<Identifier, Resource> files = new java.util.LinkedHashMap<>();
        files.put(Identifier.parse("zzz:vdf/last.vdf.json"), resource);
        for (int i = VdfReadBudget.MAX_FILES; i > 0; i--) {
            files.put(Identifier.parse("demo:vdf/asset_" + i + ".vdf.json"), resource);
        }
        var rm = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("listResources")) throw new AssertionError(method);
                    return files;
                });
        var loaded = VdfAssetCatalog.loadFromResources(rm);
        assertEquals(VdfReadBudget.MAX_FILES, opens.get());
        assertEquals(opens.get(), loaded.size());
        assertFalse(loaded.containsKey(Identifier.parse("zzz:last")));
        assertTrue(loaded.get(Identifier.parse("demo:asset_1")).isValid());
        try {
            VdfAssetCatalog.applyPrepared(loaded);
            assertThrows(IOException.class, () -> VdfAssetCatalog.getOrLoad(singleResource(VDF), Identifier.parse("zzz:last")));
        } finally {
            VdfAssetCatalog.applyPrepared(Map.of());
        }
    }

    @Test
    void replacementReusesOldBytesAndFailureKeepsActiveAsset() throws IOException {
        var id = Identifier.parse("demo:flare");
        byte[] bytes = VDF.getBytes(StandardCharsets.UTF_8);
        var files = new HashMap<Identifier, VdfAssetCatalog.Entry>();
        var def = VdfJsonReader.load(VDF);
        int remaining = VdfReadBudget.MAX_TOTAL_BYTES - bytes.length;
        while (remaining > 0) {
            var key = Identifier.parse("demo:other_" + files.size());
            int size = Math.min(remaining, VdfReadBudget.MAX_FILE_BYTES);
            files.put(key, new VdfAssetCatalog.Entry(key, def, List.of("show"), false, null, size));
            remaining -= size;
        }
        files.put(id, new VdfAssetCatalog.Entry(id, def, List.of("show"), false, null, bytes.length));
        var snapshot = VdfAssetCatalog.applyPrepared(files);
        try {
            assertEquals(VdfReadBudget.MAX_TOTAL_BYTES, snapshot.sourceBytes());
            var replacement = VdfAssetCatalog.loadOrReload(singleResource(VDF), id);
            assertSame(replacement, VdfAssetCatalog.entry(id).definition());
            long generation = VdfAssetCatalog.generation();
            assertThrows(IOException.class, () -> VdfAssetCatalog.loadOrReload(singleResource(VDF + " "), id));
            assertThrows(IOException.class, () -> VdfAssetCatalog.getOrLoad(singleResource(VDF), Identifier.parse("demo:new")));
            assertEquals(generation, VdfAssetCatalog.generation());
            assertSame(replacement, VdfAssetCatalog.entry(id).definition());
        } finally {
            VdfAssetCatalog.applyPrepared(Map.of());
        }
    }

    @Test
    void previewReusesDefinitionFromPackScanAndRecompilesSameSizeEdit() throws IOException {
        var id = Identifier.parse("demo:flare");
        var bytes = VDF.getBytes(StandardCharsets.UTF_8);
        var resource = new Resource(null, () -> new ByteArrayInputStream(bytes));
        var resources = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("listResources")) throw new AssertionError(method);
                    return Map.of(Identifier.parse("demo:vdf/flare.vdf.json"), resource);
                });
        VdfAssetCatalog.reload(resources);
        try {
            long generation = VdfAssetCatalog.generation();
            var original = VdfAssetCatalog.entry(id);
            assertSame(original.definition(), VdfAssetCatalog.loadOrReload(singleResource(VDF), id));
            assertSame(original, VdfAssetCatalog.entry(id));
            assertEquals(generation, VdfAssetCatalog.generation());

            var edited = VDF.replace("show", "next");
            assertEquals(bytes.length, edited.getBytes(StandardCharsets.UTF_8).length);
            var replacement = VdfAssetCatalog.loadOrReload(singleResource(edited), id);
            assertNotSame(original.definition(), replacement);
            assertEquals("next", replacement.initialPhase());
            assertEquals(generation + 1, VdfAssetCatalog.generation());
            assertSame(replacement, VdfAssetCatalog.loadOrReload(singleResource(edited), id));
            assertThrows(RuntimeException.class,
                    () -> VdfAssetCatalog.loadOrReload(singleResource("not json"), id));
            assertSame(replacement, VdfAssetCatalog.getOrLoad(null, id));
            assertEquals(generation + 1, VdfAssetCatalog.generation());
        } finally {
            VdfAssetCatalog.applyPrepared(Map.of());
        }
    }

    static ResourceManager singleResource(String json) {
        return (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getResourceOrThrow")) throw new AssertionError(method);
                    return new Resource(null, () -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                });
    }

    @Test
    void auditReportsMissingAssetsAndMismatchesEvenWithOnlyOneVdf() {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"demo:skill","stage":{"motion":{"mode":"STATIONARY"}},
                 "vfx":{"asset":"demo:flare","charge_param":"missing"}}
                """);
        VdfAssetCatalog.applyPrepared(Map.of());
        var missing = SkillVdfContractAudit.auditLoadedAssets(List.of(skill));
        assertTrue(missing.stream().anyMatch(s -> s.contains("Missing VDF 'demo:flare'")), missing::toString);

        var id = Identifier.parse("demo:flare");
        var entry = new VdfAssetCatalog.Entry(id, VdfJsonReader.load(VDF), List.of("show"), false, null);
        VdfAssetCatalog.applyPrepared(Map.of(id, entry));
        var errors = SkillVdfContractAudit.auditLoadedAssets(List.of(skill));
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.getFirst().contains("$.vfx.charge_param"), errors::toString);
    }

    @Test
    void emptyCatalogIsCachedUntilExplicitReloadAndCanBecomeEmptyAgain() {
        var scans = new AtomicInteger();
        Map<Identifier, Resource> files = new HashMap<>();
        var rm = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("listResources")) throw new AssertionError(method);
                    scans.incrementAndGet();
                    return files;
                });
        VdfAssetCatalog.reload(rm);
        long initial = VdfAssetCatalog.generation();
        for (int i = 0; i < 60; i++) assertTrue(VdfAssetCatalog.list(rm).isEmpty());
        assertEquals(1, scans.get());
        assertEquals(initial, VdfAssetCatalog.generation());

        files.put(Identifier.parse("demo:vdf/flare.vdf.json"),
                new Resource(null, () -> new ByteArrayInputStream(VDF.getBytes(StandardCharsets.UTF_8))));
        VdfAssetCatalog.reload(rm);
        assertTrue(VdfAssetCatalog.list(rm).getFirst().isValid());
        assertNotNull(VdfAssetCatalog.entry(Identifier.parse("demo:flare")));
        files.clear();
        VdfAssetCatalog.reload(rm);
        assertTrue(VdfAssetCatalog.list(rm).isEmpty());
        assertEquals(3, scans.get());
        assertEquals(initial + 2, VdfAssetCatalog.generation());
    }
}
