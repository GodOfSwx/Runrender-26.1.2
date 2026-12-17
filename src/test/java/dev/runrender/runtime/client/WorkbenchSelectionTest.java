package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
    void playCreatesIndependentSessionsButReusesUnchangedCompiledDefinition() {
        var json = SOURCE.formatted(A);
        var resources = VdfAssetCatalogTest.singleResource(json);
        var first = start(A, resources, null, false);
        assertNotNull(first);
        first.stepTicks(2);
        long generation = VdfAssetCatalog.generation();
        var second = start(A, resources, null, false);
        assertNotNull(second);
        assertNotEquals(first.id(), second.id());
        assertSame(first.definition(), second.definition());
        assertEquals(generation, VdfAssetCatalog.generation());
        assertEquals(0.1, first.effectTime(), 1e-8);
        assertEquals(0, second.effectTime(), 1e-8);

        var edited = start(A, VdfAssetCatalogTest.singleResource(json.replace("show", "next")), null, false);
        assertNotNull(edited);
        assertNotSame(second.definition(), edited.definition());
        assertEquals("next", edited.currentPhase());
        assertEquals(generation + 1, VdfAssetCatalog.generation());
    }

    private static VfxPlayback pausedAfterHandoff() {
        var playback = start(A, VdfAssetCatalogTest.singleResource("""
                {"vdf_version":2,"id":"test:a","initial_phase":"depart","phases":{
                  "depart":{"duration":0.1,"elements":[{"id":"orb","duration":0.1,
                    "path":{"kind":"LINEAR","to":[0,0,8]},"plane":{}}],
                    "next":{"on":"COMPLETE","to":"arrival","anchor":"orb"}},
                  "arrival":{"duration":12,"elements":[{"id":"light","duration":12,"plane":{}}]}}}
                """), null, false);
        assertNotNull(playback);
        playback.stepTicks(200);
        playback.setPaused(true);
        assertEquals("arrival", playback.currentPhase());
        assertEquals(10, playback.effectTime(), 1e-8);
        return playback;
    }

    // Each replay to this cursor crosses exactly one handoff. Observe it without replacing its behavior.
    private static List<Vec3> observeReplays(VfxPlayback playback) throws ReflectiveOperationException {
        var sessionField = VfxPlayback.class.getDeclaredField("session");
        sessionField.setAccessible(true);
        var session = (SkillSession) sessionField.get(playback);
        var listenerField = SkillSession.class.getDeclaredField("anchorListener");
        listenerField.setAccessible(true);
        var original = (SkillSession.AnchorHandoffListener) listenerField.get(session);
        List<Vec3> handoffs = new ArrayList<>();
        session.setAnchorHandoffListener((from, to, anchor, x, y, z) -> {
            handoffs.add(new Vec3(x, y, z));
            original.onAnchorHandoff(from, to, anchor, x, y, z);
        });
        return handoffs;
    }

    @Test
    void firstOpenKeepsThePlayingPreviewAheadOfTheFirstPinnedEntry() {
        var b = doubleClick(B, 9);
        b.setPaused(true);
        b.stepTicks(3);
        ClientVfxManager.setSelectedAsset(null);
        ClientVfxManager.rememberCommandPreview(Math.toIntExact(b.id()));
        ClientVfxManager.togglePin(A);
        try {
            int offset = VdfWorkbenchScreen.selectOnOpen(List.of(entry(A), entry(B)), 1);
            assertEquals(B, ClientVfxManager.getSelectedAsset());
            assertSame(b, ClientVfxManager.selectedPlayback());
            assertEquals(1, offset);
            assertTrue(ClientVfxManager.isPinned(A));
            assertTrue(b.isPaused());
            assertEquals(0.15, b.effectTime(), 1e-8);
            assertEquals(List.of(b), ClientVfxManager.activeLocalList());
        } finally {
            ClientVfxManager.togglePin(A);
        }
    }

    @Test
    void commandIdBeatsAnOlderSelectionEvenWhenSearchHidesItButNotANewerDrawerChoice() {
        var a = doubleClick(A, 1);
        var b = start(B, VdfAssetCatalogTest.singleResource(SOURCE.formatted(B)), "show", true);
        assertNotNull(b);
        singleClick(A);
        ClientVfxManager.rememberCommandPreview(Math.toIntExact(b.id()));
        String previousQuery = ClientVfxManager.getSearchText();
        ClientVfxManager.setSearchText("test:a");
        try {
            assertEquals(0, VdfWorkbenchScreen.selectOnOpen(List.of(entry(A)), 1));
            assertSame(b, ClientVfxManager.selectedPlayback());
            assertEquals(B, ClientVfxManager.getSelectedAsset());
            assertEquals("show", ClientVfxManager.getSelectedPhaseFilter());
            assertEquals("test:a", ClientVfxManager.getSearchText());
            singleClick(A);
            VdfWorkbenchScreen.selectOnOpen(List.of(entry(A)), 1);
            assertSame(a, ClientVfxManager.selectedPlayback());
            assertNull(ClientVfxManager.getSelectedPhaseFilter());
        } finally {
            ClientVfxManager.setSearchText(previousQuery);
        }
    }

    @Test
    void stoppedCommandFallsBackToAnotherPreviewOnlyIfNoDrawerAssetWasChosen() {
        var a = doubleClick(A, 1);
        var b = doubleClick(B, 2);
        ClientVfxManager.setSelectedAsset(null);
        ClientVfxManager.stopLocal(Math.toIntExact(b.id()));
        VdfWorkbenchScreen.selectOnOpen(List.of(entry(B), entry(A)), 2);
        assertSame(a, ClientVfxManager.selectedPlayback());
        assertEquals(A, ClientVfxManager.getSelectedAsset());
        singleClick(B);
        ClientVfxManager.rememberCommandPreview(Math.toIntExact(a.id()));
        ClientVfxManager.stopLocal(Math.toIntExact(a.id()));
        VdfWorkbenchScreen.selectOnOpen(List.of(entry(A), entry(B)), 2);
        assertEquals(B, ClientVfxManager.getSelectedAsset());
        assertNull(ClientVfxManager.selectedPlayback());
    }

    @Test
    void brokenOrRemovedCatalogEntryDoesNotDetachTheLivePreview() {
        var b = doubleClick(B, 9);
        ClientVfxManager.setSelectedAsset(null);
        assertNull(start(B, VdfAssetCatalogTest.singleResource("{"), null, false));
        VdfAssetCatalog.applyPrepared(Map.of(A, entry(A)));
        VdfWorkbenchScreen.selectOnOpen(VdfAssetCatalog.list(null), 3);
        assertSame(b, ClientVfxManager.selectedPlayback());
        assertEquals(B, ClientVfxManager.getSelectedAsset());
        assertNull(VdfAssetCatalog.entry(B));
        assertTrue(ClientVfxManager.reloadPreview(b, entry(B).definition()));
        assertEquals(b.id(), ClientVfxManager.selectedPlayback().id());
    }

    @Test
    void openingWithoutAPreviewDefaultsOnlyAnEmptySelectionAndNeverStealsAnUnplayedDraft() {
        VdfWorkbenchScreen.selectOnOpen(List.of(), 1);
        assertNull(ClientVfxManager.getSelectedAsset());
        VdfWorkbenchScreen.selectOnOpen(List.of(entry(B), entry(A)), 1);
        assertEquals(B, ClientVfxManager.getSelectedAsset());
        var b = doubleClick(B, 3);
        singleClick(A);
        VdfWorkbenchScreen.selectOnOpen(List.of(entry(B)), 1);
        assertEquals(A, ClientVfxManager.getSelectedAsset());
        assertNull(ClientVfxManager.selectedPlayback());
        assertSame(b, ClientVfxManager.localPreview(b.id()));
    }

    @Test
    void pausedTransformReplaysOnceWithFinalXyzAndYawAndExtractsAtTheSameCursor() throws Exception {
        var playback = pausedAfterHandoff();
        var marker = playback.editingAnchor();
        var handoffs = observeReplays(playback);
        double cursor = playback.phaseTime();
        // The draft already matches the requested edit, but the selected playback does not.
        doubleClick(B, 9);
        ClientVfxManager.setWorkbenchTransform(1.5, 2, 3, 90);
        singleClick(A);
        ClientVfxManager.setWorkbenchTransform(1.5, 2, 3, 90);
        assertEquals(1, handoffs.size());
        assertEquals("arrival", playback.currentPhase());
        assertEquals(cursor, playback.phaseTime(), 1e-8);
        assertEquals(10, playback.effectTime(), 1e-8);
        assertTrue(playback.isPaused());
        assertSame(marker, playback.editingAnchor());
        var expected = marker.position(1.5, 2, 3).add(-8, 0, 0);
        assertEquals(0, expected.distanceTo(handoffs.getFirst()), 1e-7);
        assertEquals(0, expected.distanceTo(playback.worldAnchorPosition()), 1e-7);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var geometry = playback.extract(camera, 0.125F, false);
        assertEquals(4, geometry.batchVertexCount());
        assertTrue(geometry.hasDynamicLight());
        assertEquals(expected.x, geometry.dynLightX(), 1e-7);
        assertEquals(expected.y, geometry.dynLightY(), 1e-7);
        assertEquals(expected.z, geometry.dynLightZ(), 1e-7);
    }

    @Test
    void snappedSliderRepeatsAndLiveEditsNeverReplayTheTimeline() throws Exception {
        var playback = pausedAfterHandoff();
        var handoffs = observeReplays(playback);
        VdfWorkbenchScreen.setAxis(0, 0);
        VdfWorkbenchScreen.setAxis(3, 0);
        assertEquals(0, handoffs.size());
        VdfWorkbenchScreen.setAxis(0, 0.1);
        VdfWorkbenchScreen.setAxis(0, 0.1);
        assertEquals(1, handoffs.size());
        VdfWorkbenchScreen.setAxis(3, -35);
        VdfWorkbenchScreen.setAxis(3, -35);
        assertEquals(2, handoffs.size());
        assertTransform(playback, 0.1, 0, 0, -35);
        ClientVfxManager.resetWorkbenchTransform();
        ClientVfxManager.resetWorkbenchTransform();
        assertEquals(3, handoffs.size());
        assertTransform(playback, 0, 0, 0, 0);
        playback.setPaused(false);
        ClientVfxManager.setWorkbenchTransform(1, 2, 3, 45);
        assertEquals(3, handoffs.size());
        assertFalse(playback.isPaused());
        assertTransform(playback, 1, 2, 3, 45);
    }

    @Test
    void unlockingLaterPhaseRestoresFullPausedTimelineAndAnchorWithoutSpawningAnotherPreview() {
        var playback = start(A, VdfAssetCatalogTest.singleResource("""
                {"vdf_version":2,"id":"test:a","initial_phase":"flight","phases":{
                  "flight":{"duration":0.58,"elements":[{"id":"orb","duration":0.58,
                    "path":{"kind":"LINEAR","to":[0,0,8]},"plane":{}}],
                    "next":{"on":"COMPLETE","to":"impact","anchor":"orb"}},
                  "impact":{"duration":0.47,"elements":[{"id":"light","duration":0.47,"plane":{}}]}}}
                """), "impact", true);
        assertNotNull(playback);
        assertEquals("impact", ClientVfxManager.getSelectedPhaseFilter());
        playback.scrubTimeline(0.5);
        assertEquals(0.47, playback.timelineDuration(), 1e-9);
        VdfWorkbenchScreen.toggleLockPhase();
        assertSame(playback, ClientVfxManager.selectedPlayback());
        assertFalse(ClientVfxManager.isLockPhaseMode());
        assertNull(ClientVfxManager.getSelectedPhaseFilter());
        assertFalse(playback.isPhaseLocked());
        assertTrue(playback.isPaused());
        assertEquals(1.05, playback.timelineDuration(), 1e-9);
        assertEquals(0.0, playback.timelineTime(), 1e-9);
        assertEquals("flight", playback.currentPhase());
        Vec3 origin = playback.worldAnchorPosition();
        playback.scrubTimeline(0.8);
        assertEquals("impact", playback.currentPhase());
        assertTrue(playback.worldAnchorPosition().distanceTo(origin) > 7.9);
        playback.scrubTimeline(0.1);
        assertEquals("flight", playback.currentPhase());
        assertEquals(origin, playback.worldAnchorPosition());
    }

    @Test
    void togglingLockDuringPlaybackKeepsThePhaseSelectionInSyncAcrossAssets() {
        var a = doubleClick(A, 1);
        VdfWorkbenchScreen.toggleLockPhase();
        assertTrue(a.isPhaseLocked());
        assertEquals("show", ClientVfxManager.getSelectedPhaseFilter());
        var b = doubleClick(B, 2);
        assertFalse(ClientVfxManager.isLockPhaseMode());
        singleClick(A);
        assertEquals("show", ClientVfxManager.getSelectedPhaseFilter());
        VdfWorkbenchScreen.toggleLockPhase();
        assertFalse(a.isPhaseLocked());
        assertEquals(SkillSession.State.RUNNING, a.state());
        assertNull(ClientVfxManager.getSelectedPhaseFilter());
        assertFalse(b.isPhaseLocked());
    }

    @Test
    void standaloneSettersAndResetKeepAnIsolatedPreviewOnItsCurrentLoop() {
        var playback = start(A, VdfAssetCatalogTest.singleResource(SOURCE.formatted(A)), "show", true);
        assertNotNull(playback);
        playback.stepTicks(45);
        playback.setPaused(true);
        playback.setYawOffsetDeg(180);
        playback.setPositionOffset(0.5, 1, 2);
        assertTransform(playback, 0.5, 1, 2, 180);
        playback.setYawOffsetDeg(-180);
        assertTransform(playback, 0.5, 1, 2, -180);
        playback.resetTransform();
        assertTransform(playback, 0, 0, 0, 0);
        assertTrue(playback.isPaused());
        assertTrue(playback.isLooping());
        assertTrue(playback.isPhaseLocked());
        assertEquals(2.25, playback.effectTime(), 1e-8);
        assertEquals(0.25, playback.phaseTime(), 1e-8);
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
