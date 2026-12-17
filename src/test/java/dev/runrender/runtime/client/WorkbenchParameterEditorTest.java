package dev.runrender.runtime.client;

import dev.runrender.model.SkillDefinition;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static dev.runrender.runtime.client.VdfParameterScreen.Editor;
import static dev.runrender.runtime.client.WorkbenchParamPresets.Slot.A;
import static dev.runrender.runtime.client.WorkbenchParamPresets.Slot.B;
import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchParameterEditorTest {
    private static final Identifier ASSET = Identifier.parse("test:ab");
    private static final String SOURCE = WorkbenchParamPresetsTest.SOURCE;

    @AfterEach
    void reset() {
        ClientVfxManager.logout(null);
        ClientVfxManager.setSelectedAsset(null);
        VdfAssetCatalog.applyPrepared(Map.of());
    }

    private static VfxPlayback spawn() {
        var pb = ClientVfxManager.spawnFromWorkbench(ASSET, null, false, false,
                VdfAssetCatalogTest.singleResource(SOURCE), new Vec3(1, 64, 8),
                VfxPlayback.Placement.horizontal(15), -1);
        assertNotNull(pb);
        return pb;
    }

    private static SkillDefinition raw() {
        return VdfAssetCatalog.entry(ASSET).definition();
    }

    @Test
    void staleApplyAndResetCannotRestoreOldGeometryOrChangeDraftOrSlots() throws IOException {
        var original = spawn();
        var editor = new Editor(ASSET, raw(), original);
        var size = raw().params().get("size");
        assertNull(editor.commit(size, 2));
        var owned = ClientVfxManager.localPreview(original.id());
        assertNull(editor.preset(A, true));

        // Same parameter names and ranges, but another authoring edit changed the plane.
        VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(
                SOURCE.replace("\"width\":1", "\"width\":4")), ASSET);
        var rejection = editor.commit(size, 3);
        assertAll(
                () -> assertEquals(Editor.REOPEN, rejection),
                () -> assertSame(owned, ClientVfxManager.localPreview(original.id())),
                () -> assertEquals(2, editor.currentValue(size)));
        assertEquals(Editor.REOPEN, editor.commit(size, size.defaultValue()));
        assertEquals(Editor.REOPEN, editor.preset(A, false));
        assertEquals(Editor.REOPEN, editor.preset(B, true));
        assertFalse(ClientVfxManager.hasWorkbenchPreset(ASSET, B));
        assertSame(owned, ClientVfxManager.localPreview(original.id()));
        assertTrue(owned.isPaused());
        assertEquals(2, owned.paramValue("size"));
        assertEquals(2, editor.currentValue(size));
        editor.close();
        assertFalse(owned.isPaused(), "still owns the original pause");
    }

    @Test
    void lostPreviewCannotSilentlyBecomeADraftEditor() {
        var pb = spawn();
        var editor = new Editor(ASSET, raw(), pb);
        var size = raw().params().get("size");
        ClientVfxManager.stopLocal(Math.toIntExact(pb.id()));
        assertEquals(Editor.REOPEN, editor.commit(size, 3));
        assertEquals(Editor.REOPEN, editor.preset(B, true));
        assertFalse(ClientVfxManager.hasWorkbenchPreset(ASSET, B));
        assertEquals(1, editor.currentValue(size));
        editor.close();
    }

    @Test
    void sameIdReplacementIsNotOwnedEvenWhenDefinitionIsUnchanged() {
        var pb = spawn();
        var editor = new Editor(ASSET, raw(), pb);
        assertTrue(ClientVfxManager.reloadPreview(pb, raw()));
        var external = ClientVfxManager.localPreview(pb.id());
        assertNotSame(pb, external);
        assertTrue(external.isPaused());
        assertEquals(Editor.REOPEN, editor.commit(raw().params().get("size"), 3));
        assertEquals(Editor.REOPEN, editor.preset(A, true));
        assertSame(external, ClientVfxManager.localPreview(pb.id()));
        editor.close();
        assertTrue(external.isPaused());
    }

    @Test
    void closingStaleEditorDoesNotResumeAnExternalReplacement() {
        var pb = spawn();
        var editor = new Editor(ASSET, raw(), pb);
        assertTrue(ClientVfxManager.reloadPreview(pb, raw()));
        var external = ClientVfxManager.localPreview(pb.id());
        editor.close();
        assertTrue(external.isPaused());
    }

    @Test
    void ownApplyResetAndPresetTrackTheNewInstanceAcrossUnrelatedCatalogChanges() throws IOException {
        var pb = spawn();
        pb.stepTicks(3);
        var editor = new Editor(ASSET, raw(), pb);
        var size = raw().params().get("size");
        var other = Identifier.parse("test:other");
        VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(SOURCE.replace("test:ab", "test:other")), other);
        assertNull(editor.commit(size, 3));
        assertNull(editor.preset(A, true));
        assertNull(editor.commit(size, size.defaultValue()));
        assertEquals(1, editor.currentValue(size));
        assertNull(editor.preset(A, false));
        var last = ClientVfxManager.localPreview(pb.id());
        assertNotSame(pb, last);
        assertTrue(last.isPaused());
        assertEquals(0.15, last.phaseTime(), 1e-8);
        assertEquals(3, last.paramValue("size"));
        editor.close();
        assertFalse(last.isPaused());
        last.setPaused(true);
        editor.close();
        assertTrue(last.isPaused(), "a second close cannot reclaim a later pause");
        assertEquals(Editor.REOPEN, editor.commit(size, 1));
        assertSame(last, ClientVfxManager.localPreview(pb.id()));
    }

    @Test
    void equalReparsedDefinitionUsesFreshModelAndInitiallyPausedPreviewStaysPaused() throws IOException {
        var pb = spawn();
        pb.setPaused(true);
        var first = raw();
        var editor = new Editor(ASSET, first, pb);
        var size = first.params().get("size");
        // Different bytes, but an equivalent compiled model and parameter contract.
        var fresh = VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(SOURCE + " "), ASSET);
        assertNotSame(first, fresh);
        assertEquals(first, fresh);
        assertNull(editor.commit(size, 2));
        assertNull(editor.commit(size, size.defaultValue()));
        var last = ClientVfxManager.localPreview(pb.id());
        assertSame(fresh, last.definition());
        editor.close();
        assertTrue(last.isPaused());
    }

    @Test
    void draftEditsRequireAValidCatalogAndNoNewLivePreview() throws IOException {
        ClientVfxManager.setSelectedAsset(ASSET);
        var def = VdfAssetCatalog.loadOrReload(VdfAssetCatalogTest.singleResource(SOURCE), ASSET);
        var editor = new Editor(ASSET, def, null);
        var size = def.params().get("size");
        assertNull(editor.commit(size, 2));
        assertEquals(2, editor.currentValue(size));
        VdfAssetCatalog.applyPrepared(Map.of());
        assertEquals(Editor.REOPEN, editor.commit(size, 3));
        VdfAssetCatalog.applyPrepared(Map.of(ASSET, new VdfAssetCatalog.Entry(ASSET, null, List.of(), false, "error")));
        assertEquals(Editor.REOPEN, editor.commit(size, 4));
        var live = spawn();
        assertEquals(Editor.REOPEN, editor.commit(size, 5));
        assertEquals(2, editor.currentValue(size));
        assertEquals(2, live.paramValue("size"));
        editor.close();
    }
}
