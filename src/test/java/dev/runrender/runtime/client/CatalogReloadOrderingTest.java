package dev.runrender.runtime.client;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class CatalogReloadOrderingTest {
    private static final Identifier ID = Identifier.parse("demo:flare");
    private static final String VDF = """
            {"vdf_version":2,"id":"demo:flare","phases":{"show":{"duration":1,
              "elements":[{"id":"a","duration":1,"plane":{"width":1,"height":1}}]}}}
            """;

    private static final PreparableReloadListener.PreparationBarrier READY =
            new PreparableReloadListener.PreparationBarrier() {
                @Override public <T> CompletableFuture<T> wait(T object) {
                    return CompletableFuture.completedFuture(object);
                }
            };

    @AfterEach
    void clear() {
        VdfAssetCatalog.applyPrepared(Map.of());
    }

    private static ResourceManager catalog(String phase) {
        byte[] json = VDF.replace("show", phase).getBytes(StandardCharsets.UTF_8);
        var file = new Resource(null, () -> new ByteArrayInputStream(json));
        return (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("listResources")) throw new AssertionError(method);
                    return Map.of(Identifier.parse("demo:vdf/flare.vdf.json"), file);
                });
    }

    // Hold only the render-thread apply: preparation runs through the same path as the Workbench.
    private record Pending(CompletableFuture<VdfAssetCatalog.CatalogSnapshot> result, Runnable apply) {
        static Pending start(String phase) throws InterruptedException {
            return start(catalog(phase));
        }

        static Pending start(ResourceManager resources) throws InterruptedException {
            var queue = new LinkedBlockingQueue<Runnable>();
            var result = VdfAssetCatalog.reloadAsync(resources, queue::add);
            Runnable apply = queue.poll(10, TimeUnit.SECONDS);
            assertNotNull(apply);
            return new Pending(result, apply);
        }

        VdfAssetCatalog.CatalogSnapshot finish() {
            apply.run();
            return result.join();
        }
    }

    @Test
    void olderWorkbenchApplyCannotPublishOrClearTheNewerMeshCache() throws InterruptedException {
        long before = VdfAssetCatalog.generation();
        var old = Pending.start("old");
        var latest = Pending.start("latest").finish();
        assertEquals(before + 1, latest.generation());
        ObjMeshCache.putForTest(ID, false, ObjMesh.EMPTY);
        var stale = old.finish();
        assertEquals(1, ObjMeshCache.cachedMeshCountForTest());
        assertSame(latest.byId().get(ID), VdfAssetCatalog.entry(ID));
        assertEquals(before + 1, VdfAssetCatalog.generation());
        assertNull(stale, "stale callback must not refresh a preview");
    }

    @Test
    void failedLatestScanKeepsPreviousSnapshotAndDoesNotReviveOlderRequests() throws InterruptedException {
        VdfAssetCatalog.reload(catalog("current"));
        long before = VdfAssetCatalog.generation();
        var old = Pending.start("old");
        var failed = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    throw new IllegalStateException("unavailable pack");
                });
        var latest = Pending.start(failed);
        var error = assertThrows(CompletionException.class, latest::finish);
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertNull(old.finish());
        assertEquals(before, VdfAssetCatalog.generation());
        assertEquals("current", VdfAssetCatalog.entry(ID).phases().getFirst());

        var staleFailure = Pending.start(failed);
        VdfAssetCatalog.reload(catalog("next"));
        assertNull(staleFailure.finish(), "retired failures must not raise a Workbench error");
        assertEquals("next", VdfAssetCatalog.entry(ID).phases().getFirst());
    }

    @Test
    void packOwnershipFollowsRequestOrderNotWorkerOrderOrSingleAssetReads() throws IOException {
        var listener = VdfAssetCatalog.createReloadListener();
        var background = new ArrayDeque<Runnable>();
        var main = new ArrayDeque<Runnable>();
        var old = listener.reload(new PreparableReloadListener.SharedState(catalog("old")),
                background::add, READY, main::add);
        var fresh = listener.reload(new PreparableReloadListener.SharedState(catalog("fresh")),
                background::add, READY, main::add);
        background.removeLast().run();
        VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(VDF), ID);
        main.remove().run();
        fresh.join();
        assertEquals("fresh", VdfAssetCatalog.entry(ID).phases().getFirst());
        long generation = VdfAssetCatalog.generation();
        background.remove().run();
        main.remove().run();
        old.join();
        assertEquals("fresh", VdfAssetCatalog.entry(ID).phases().getFirst());
        assertEquals(generation, VdfAssetCatalog.generation());
    }

    @Test
    void packReloadSingleAssetChangeAndLogoutEachRetirePendingWorkbenchRequests() throws Exception {
        var manual = Pending.start("old");
        VdfAssetCatalog.createReloadListener().reload(new PreparableReloadListener.SharedState(catalog("pack")),
                Runnable::run, READY, Runnable::run).join();
        assertNull(manual.finish());
        assertEquals("pack", VdfAssetCatalog.entry(ID).phases().getFirst());

        manual = Pending.start("old");
        var fresh = VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(VDF), ID);
        assertNull(manual.finish());
        assertSame(fresh, VdfAssetCatalog.entry(ID).definition());

        manual = Pending.start("old");
        VdfAssetCatalog.releaseRenderResources();
        assertNull(manual.finish());
        assertSame(fresh, VdfAssetCatalog.entry(ID).definition());
    }
}
