package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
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

    private static VfxPlayback start(Identifier id, ResourceManager resources, String phase, boolean lock) {
        return ClientVfxManager.spawnFromWorkbench(id, phase, lock, true, resources,
                new Vec3(2, 65, 8), VfxPlayback.Placement.horizontal(0), -1);
    }

    @Test
    void brokenReplacementKeepsPausedPreviewAndDrawerIntentUntilSuccessfulRetry() {
        ClientVfxManager.setStackMode(false);
        var a = doubleClick(A, 1);
        a.setPaused(true);
        VdfWorkbenchScreen.stepSelected(3);
        ClientVfxManager.setWorkbenchTransform(1, 2, 3, 45);
        double cursor = a.phaseTime();
        var anchor = a.editingAnchor();

        assertTrue(VdfWorkbenchScreen.selectEntry(entry(B), true));
        VdfWorkbenchScreen.setAxis(1, 8);
        assertNull(start(B, VdfAssetCatalogTest.singleResource("{"), null, false));
        assertEquals(B, ClientVfxManager.getSelectedAsset());
        assertNull(ClientVfxManager.selectedPlayback(), "B has no preview; its controls must not edit A");
        assertSame(a, ClientVfxManager.localPreview(a.id()));
        assertTrue(a.isPaused());
        assertEquals(cursor, a.phaseTime());
        assertSame(anchor, a.editingAnchor());
        assertTransform(a, 1, 2, 3, 45);

        singleClick(A);
        assertSame(a, ClientVfxManager.selectedPlayback());
        VdfWorkbenchScreen.stepSelected(1);
        assertEquals(cursor + 0.05, a.phaseTime(), 1e-8);
        var b = doubleClick(B, 2);
        assertEquals(a.id() + 1, b.id());
        assertTransform(b, 1, 8, 3, 45);
        assertEquals(SkillSession.State.COMPLETED, a.state());
        assertEquals(List.of(b), ClientVfxManager.activeLocalList());
    }

    @Test
    void missingFileAtCapacityEvictsNothingUntilAValidStartReplacesOnlyTheOldest() {
        for (int i = 0; i < 16; i++) doubleClick(A, i);
        var before = ClientVfxManager.activeLocalList();
        assertEquals(16, before.size());
        var oldest = before.getFirst();
        ClientVfxManager.selectLocal(Math.toIntExact(oldest.id()));
        ClientVfxManager.setWorkbenchTransform(4, 5, 6, -35);
        assertNull(start(A, ResourceManager.Empty.INSTANCE, null, false));
        assertEquals(before, ClientVfxManager.activeLocalList());
        assertSame(oldest, ClientVfxManager.selectedPlayback());
        assertEquals(SkillSession.State.RUNNING, oldest.state());
        var replacement = doubleClick(A, 17);
        var after = ClientVfxManager.activeLocalList();
        assertEquals(16, after.size());
        assertEquals(before.subList(1, 16), after.subList(0, 15));
        assertSame(replacement, after.getLast());
        assertSame(replacement, ClientVfxManager.selectedPlayback());
        assertEquals(SkillSession.State.COMPLETED, oldest.state());
        assertEquals(before.getLast().id() + 1, replacement.id());
        assertTransform(replacement, 4, 5, 6, -35);
    }

    @Test
    void constructorFailureDoesNotConsumeAnIdOrChangeSelection() {
        var a = doubleClick(A, 1);
        var noOutput = VdfAssetCatalogTest.singleResource("""
                {"vdf_version":2,"id":"test:a","phases":{"show":{"elements":[{"id":"p","kind":"NONE"}]}}}
                """);
        assertNull(start(A, noOutput, null, false));
        assertNull(VdfAssetCatalog.entry(A).definition().phase("show").elements().getFirst().visual());
        assertSame(a, ClientVfxManager.selectedPlayback());
        assertEquals(a.id() + 1, doubleClick(A, 2).id());
    }

    @Test
    void removedPhaseKeepsOldPreviewButDoesNotRollBackValidCatalogEdit() {
        ClientVfxManager.setStackMode(false);
        var a = doubleClick(A, 1);
        var edited = VdfAssetCatalogTest.singleResource(SOURCE.formatted(A).replace("show", "next"));
        for (boolean lock : new boolean[]{true, false}) {
            assertNull(start(A, edited, "show", lock));
            assertNotNull(VdfAssetCatalog.entry(A).definition().phase("next"));
            assertSame(a, ClientVfxManager.selectedPlayback());
            assertEquals("show", a.currentPhase());
        }
        var next = start(A, edited, "next", true);
        assertNotNull(next);
        assertEquals(a.id() + 1, next.id());
        assertTrue(next.isPhaseLocked());
        assertEquals("next", next.currentPhase());
    }

    @Test
    void failedInitialEvaluationOfRequestedPhaseCannotDisplaceAHealthyPreview() {
        ClientVfxManager.setStackMode(false);
        var a = doubleClick(A, 1);
        var failing = VdfAssetCatalogTest.singleResource("""
                {"vdf_version":2,"id":"test:a","initial_phase":"show","phases":{
                  "show":{"elements":[{"id":"p","plane":{}}]},
                  "broken":{"elements":[{"id":"q","plane":{},"scale":[{"div":[1,{"time":"EFFECT"}]},1,1]}]}}}
                """);
        assertNull(start(A, failing, "broken", false));
        assertNotNull(VdfAssetCatalog.entry(A).definition().phase("broken"));
        assertSame(a, ClientVfxManager.selectedPlayback());
        assertEquals(SkillSession.State.RUNNING, a.state());
        var healthy = start(A, failing, "show", true);
        assertNotNull(healthy);
        assertEquals(a.id() + 1, healthy.id());
        assertEquals(0, healthy.phaseTime(), "preparation must not advance the preview");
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
