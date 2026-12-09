package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class Batch3RuntimeTest {
    @Test
    void quadBatchDropsExcessQuadsAbovePerEffectVertexBudget() {
        var geom = new VfxGeometry(1L);
        var cam = new CameraRenderState();
        cam.pos = Vec3.ZERO;
        cam.orientation = new Quaternionf();
        geom.begin(cam);

        var batch = geom.batch(null, false);
        double[] basis = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        int maxQuads = VfxGeometry.MAX_VERTICES_PER_EFFECT / 4;
        for (int i = 0; i < maxQuads + 5; i++) {
            geom.plane(batch, 0, 0, 0, 1, 1, basis, 0, 0xFFFFFFFF);
        }
        assertEquals(VfxGeometry.MAX_VERTICES_PER_EFFECT, geom.batchVertexCount());
        assertEquals(5, geom.droppedQuads());
    }

    @Test
    void vdfAssetCatalogApplyPreparedSupportsLookupByIdAndIncrementsGeneration() {
        long genBefore = VdfAssetCatalog.generation();
        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:catalog_item",
                  "phases": { "p": { "duration": 1.0, "elements": [{ "id": "e", "duration": 1.0, "plane": { "width": 1, "height": 1 } }] } }
                }
                """);
        Identifier id = Identifier.parse("test:catalog_item");
        Map<Identifier, VdfAssetCatalog.Entry> prepared = new LinkedHashMap<>();
        prepared.put(id, new VdfAssetCatalog.Entry(id, def, List.of("p"), false, null));

        var snap = VdfAssetCatalog.applyPrepared(prepared);
        assertEquals(genBefore + 1L, snap.generation());
        assertSame(snap.byId().get(id), VdfAssetCatalog.entry(id));
        assertEquals(1, VdfAssetCatalog.list(null).size());
    }
}
