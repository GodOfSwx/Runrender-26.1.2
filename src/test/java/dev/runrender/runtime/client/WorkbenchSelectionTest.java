package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchSelectionTest {
    private static final String SOURCE = """
            {"vdf_version":2,"id":"%s","phases":{"show":{"duration":2,
              "elements":[{"id":"p","duration":2,"plane":{"width":1,"height":1}}]}}}
            """;
    private static final Identifier A = Identifier.parse("test:a");
    private static final Identifier B = Identifier.parse("test:b");

    @BeforeEach
    void stackWithDoubleClickPlay() {
        ClientVfxManager.setStackMode(true);
        if (ClientVfxManager.isSingleClickPlay()) ClientVfxManager.toggleSingleClickPlay();
    }

    @AfterEach
    void reset() {
        ClientVfxManager.stopAllLocal();
        ClientVfxManager.setSelectedAsset(null);
        ClientVfxManager.resetWorkbenchTransform();
        ClientVfxManager.setStackMode(false);
        if (!ClientVfxManager.isSingleClickPlay()) ClientVfxManager.toggleSingleClickPlay();
        VdfAssetCatalog.applyPrepared(Map.of());
    }

    private static VdfAssetCatalog.Entry entry(Identifier id) {
        return new VdfAssetCatalog.Entry(id, VdfJsonReader.load(SOURCE.formatted(id)), List.of("show"), false, null);
    }

    private static VfxPlayback doubleClick(Identifier id, double x) {
        assertTrue(VdfWorkbenchScreen.selectEntry(entry(id), true));
        var playback = ClientVfxManager.spawnFromWorkbench(id, null, false, true,
                VdfAssetCatalogTest.singleResource(SOURCE.formatted(id)), new Vec3(x, 65, 8),
                VfxPlayback.Placement.horizontal(0), -1);
        assertNotNull(playback);
        return playback;
    }

    private static void singleClick(Identifier id) {
        assertFalse(VdfWorkbenchScreen.selectEntry(entry(id), false));
    }

    private static void assertTransform(VfxPlayback pb, double x, double y, double z, double yaw) {
        assertEquals(x, pb.offsetX());
        assertEquals(y, pb.offsetY());
        assertEquals(z, pb.offsetZ());
        assertEquals(yaw, pb.yawOffsetDeg());
    }

    @Test
    void timelineAndSingleAxisEditTargetSamePausedPreviewAndPreserveItsOtherAxes() {
        var a = doubleClick(A, 1);
        ClientVfxManager.setWorkbenchTransform(1, 2, 3, 45);
        a.setPaused(true);
        var b = doubleClick(B, 9);
        ClientVfxManager.setWorkbenchTransform(4, 5, 6, -30);

        singleClick(A);
        VdfWorkbenchScreen.stepSelected(1);
        assertEquals(0.05, a.phaseTime(), 1e-8);
        assertTrue(a.isPaused());
        assertEquals(0, b.phaseTime());
        VdfWorkbenchScreen.setAxis(0, 7);
        assertTransform(a, 7, 2, 3, 45);
        assertTransform(b, 4, 5, 6, -30);
        assertEquals(2, VdfWorkbenchScreen.readAxis(1));
        assertSame(a.editingAnchor(), ClientVfxManager.fixedMarkerAnchor(ClientVfxManager.selectedPlayback()));
        singleClick(B);
        assertEquals(-30, VdfWorkbenchScreen.readAxis(3));
        ClientVfxManager.resetWorkbenchTransform();
        assertTransform(b, 0, 0, 0, 0);
        assertTransform(a, 7, 2, 3, 45);
    }

    @Test
    void unplayedSelectionUsesDraftWithoutMovingOrReusingLastPreviewMarker() {
        var b = doubleClick(B, 9);
        ClientVfxManager.setWorkbenchTransform(4, 5, 6, -30);
        assertSame(b.editingAnchor(), ClientVfxManager.fixedMarkerAnchor(ClientVfxManager.selectedPlayback()));
        singleClick(A);
        VdfWorkbenchScreen.stepSelected(1);
        VdfWorkbenchScreen.setAxis(1, 8);
        assertEquals(0, b.phaseTime());
        assertTransform(b, 4, 5, 6, -30);
        assertNull(ClientVfxManager.selectedPlayback());
        assertNull(ClientVfxManager.fixedMarkerAnchor(null));
        assertTransform(doubleClick(A, 1), 4, 8, 6, -30);
    }

    @Test
    void restartUsesDisplayedTransformEvenWhenReplacingTheWholeStack() {
        doubleClick(A, 1);
        ClientVfxManager.setWorkbenchTransform(1, 2, 3, 45);
        doubleClick(B, 9);
        ClientVfxManager.setWorkbenchTransform(4, 5, 6, -30);
        ClientVfxManager.setStackMode(false);
        singleClick(A);
        assertTransform(doubleClick(A, 2), 1, 2, 3, 45);
        assertEquals(1, ClientVfxManager.activeLocalList().size());
    }

    @Test
    void duplicateAssetKeepsExplicitIdThroughReloadThenFallsBackOnlyWithinThatAsset() {
        var first = doubleClick(A, 1);
        var second = doubleClick(A, 2);
        ClientVfxManager.selectLocal(Math.toIntExact(first.id()));
        assertSame(first, ClientVfxManager.selectedPlayback());
        assertTrue(ClientVfxManager.reloadPreview(first, first.definition()));
        var replacement = ClientVfxManager.selectedPlayback();
        assertNotSame(first, replacement);
        assertEquals(first.id(), replacement.id());
        var b = doubleClick(B, 9);
        singleClick(A);
        assertSame(second, ClientVfxManager.selectedPlayback());
        ClientVfxManager.stopLocal(Math.toIntExact(second.id()));
        assertSame(replacement, ClientVfxManager.selectedPlayback());
        ClientVfxManager.stopLocal(Math.toIntExact(replacement.id()));
        assertNull(ClientVfxManager.selectedPlayback());
        VdfWorkbenchScreen.setAxis(3, 90);
        assertEquals(0, b.yawOffsetDeg());
    }
}
