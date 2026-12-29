package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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

    @Test
    void vdfAssetCatalogGetOrLoadUsesCacheWithoutIncrementingGeneration() throws IOException {
        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:cached_item",
                  "phases": { "p": { "duration": 1.0, "elements": [{ "id": "e", "duration": 1.0, "plane": { "width": 1, "height": 1 } }] } }
                }
                """);
        Identifier id = Identifier.parse("test:cached_item");
        Identifier brokenId = Identifier.parse("test:broken_item");
        Map<Identifier, VdfAssetCatalog.Entry> prepared = new LinkedHashMap<>();
        prepared.put(id, new VdfAssetCatalog.Entry(id, def, List.of("p"), false, null));
        prepared.put(brokenId, new VdfAssetCatalog.Entry(brokenId, null, List.of(), false, "syntax error"));

        var snap = VdfAssetCatalog.applyPrepared(prepared);
        long genAfterApply = snap.generation();

        SkillDefinition loaded = VdfAssetCatalog.getOrLoad(null, id);
        assertSame(def, loaded);
        assertEquals(genAfterApply, VdfAssetCatalog.generation());

        IOException err = assertThrows(IOException.class, () -> VdfAssetCatalog.getOrLoad(null, brokenId));
        assertTrue(err.getMessage().contains("syntax error"));
        assertEquals(genAfterApply, VdfAssetCatalog.generation());
    }

    @Test
    void vfxGeometrySeparatesTexturedAdditiveBatchFromAlphaBatch() {
        var geom = new VfxGeometry(2L);
        Identifier tex = Identifier.withDefaultNamespace("textures/misc/white.png");
        var alphaBatch = geom.batch(tex, false);
        var additiveBatch = geom.batch(tex, true);
        assertNotSame(alphaBatch, additiveBatch);
        assertSame(additiveBatch, geom.batch(tex, true));
        assertSame(additiveBatch, geom.meshBatch(tex, true));
    }

    @Test
    void shaderPackCompatSwitchesBetweenCustomGpuAndVanillaFallbackAcrossModes() {
        try {
            ShaderPackCompat.setMode(ShaderPackCompat.Mode.AUTO);
            ShaderPackCompat.setTestDetectorOverride(() -> false);
            assertFalse(ShaderPackCompat.isShaderPackActive());
            assertTrue(ShaderPackCompat.useCustomGpuPipelines());

            ShaderPackCompat.setTestDetectorOverride(() -> true);
            assertTrue(ShaderPackCompat.isShaderPackActive());
            assertFalse(ShaderPackCompat.useCustomGpuPipelines());

            ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_GPU);
            assertTrue(ShaderPackCompat.useCustomGpuPipelines());

            ShaderPackCompat.setTestDetectorOverride(() -> false);
            ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
            assertFalse(ShaderPackCompat.useCustomGpuPipelines());
        } finally {
            ShaderPackCompat.resetForTest();
        }
    }

    @Test
    void cameraShakeMapsSemanticVfxCues() {
        for (String path : List.of("explosion_burst", "nebula_vortex/supernova_shell",
                "nebula_vortex/vortex_ring", "impact_slam", "beam_ray")) {
            assertTrue(ClientCameraShake.baseTraumaForCue(Identifier.parse("runrender:" + path)) > 0.0F,
                    "Expected positive camera shake trauma for cue: " + path);
        }
    }

    @Test
    void gpuMeshCacheStateSortingOrdersSolidBeforeAdditiveAndGroupsIdenticalState() {
        int[] order = {0, 1, 2, 3, 4};
        long[] keys = {
                GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(true, true), 1, 10, 1),   // 0: additive mesh 1
                GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(false, true), 2, 20, 1),  // 1: solid-cull mesh 2
                GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(false, true), 1, 10, 1),  // 2: solid-cull mesh 1
                GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(true, true), 1, 10, 1),   // 3: additive mesh 1
                GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(false, false), 1, 10, 1)  // 4: solid-nocull mesh 1
        };
        GpuMeshCache.sortDrawOrder(order, keys, order.length);
        // Expected order: solid-cull mesh 1 (2), solid-cull mesh 2 (1), solid-nocull mesh 1 (4), additive mesh 1 (0 & 3)
        assertEquals(2, order[0]);
        assertEquals(1, order[1]);
        assertEquals(4, order[2]);
        assertTrue((order[3] == 0 && order[4] == 3) || (order[3] == 3 && order[4] == 0));
    }

    @Test
    void distortionCameraProximityAttenuatesExpandingRingApproachingNearPlane() {
        double centerOnly = DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 4.0);
        assertEquals(1.0, centerOnly, 1.0e-6);
        double ringTouchingNearPlane = DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 4.0, 3.9);
        assertEquals(0.0, ringTouchingNearPlane, 1.0e-6);
        double ringFar = DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 6.0, 2.0);
        assertEquals(1.0, ringFar, 1.0e-6);
    }

    @Test
    void engineClientStateDoesNotRearmExpiredControlLockFromTrailingHudSync() {
        try {
            EngineClientState.clear();
            var locked = new dev.runrender.runtime.network.EnginePayloads.HudSync(
                    "runrender:test", "Test", 0, 0, 0, 0, 0,
                    false, 100.0, 100.0, "", 0, 1, 1, 1, 0, 0.0,
                    0, 0L, "", false, 0b11, 200L, 4);
            EngineClientState.applySync(locked);
            assertTrue(EngineClientState.isMoveLocked());
            // Expire locally at server tick 200.
            EngineClientState.tickClientState(200L);
            assertFalse(EngineClientState.isMoveLocked());

            // Trailing HudSync with the same expiresServerTick must NOT re-arm the lock.
            var trailing = new dev.runrender.runtime.network.EnginePayloads.HudSync(
                    "runrender:test", "Test", 0, 0, 0, 0, 0,
                    false, 100.0, 100.0, "", 0, 1, 1, 1, 0, 0.0,
                    0, 0L, "", false, 0b11, 200L, 1);
            EngineClientState.applySync(trailing);
            assertFalse(EngineClientState.isMoveLocked());
        } finally {
            EngineClientState.clear();
        }
    }

    @Test
    void vfxPayloadsStartHandlesNullHistoryAndRejectsNonFiniteCoords() {
        Identifier asset = Identifier.parse("runrender:astral_orbit");
        var ok = new dev.runrender.runtime.network.VfxPayloads.Start(
                1L, asset, "", false, 10L, 100L,
                dev.runrender.runtime.network.VfxPayloads.ANCHOR_WORLD, -1,
                1.0, 2.0, 3.0, 0.0f, 0.0f,
                java.util.Map.of(), null, 0.0, false, null, 0.0, 0.0, null);
        assertTrue(ok.history().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> new dev.runrender.runtime.network.VfxPayloads.Start(
                2L, asset, "", false, 10L, 100L,
                dev.runrender.runtime.network.VfxPayloads.ANCHOR_WORLD, -1,
                Double.NaN, 2.0, 3.0, 0.0f, 0.0f,
                java.util.Map.of(), List.of(), 0.0, false, null, 0.0, 0.0, null));
    }

    @Test
    void gpuMeshCachePreservesLegacyStd140OffsetsAndZeroesDissolveSlots() {
        var draw = new VfxGeometry.GpuMeshDraw();
        draw.relX = 1.5f;
        draw.relY = 2.5f;
        draw.relZ = -3.5f;
        draw.sx = 2.0;
        draw.sy = 3.0;
        draw.sz = 4.0;
        draw.basis[0] = 1f; draw.basis[4] = 1f; draw.basis[8] = 1f;
        draw.shading = 0.75f;
        draw.rimStrength = 0.5f;
        draw.additive = true;

        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(GpuMeshCache.MESH_PARAMS_UBO_SIZE).order(java.nio.ByteOrder.nativeOrder());
        GpuMeshCache.packMeshParamsForTest(draw, buf);
        assertEquals(176, buf.position());
        // Column 3 of worldMat (translation) is at bytes 48..63
        assertEquals(1.5f, buf.getFloat(48), 1e-6f);
        assertEquals(2.5f, buf.getFloat(52), 1e-6f);
        assertEquals(-3.5f, buf.getFloat(56), 1e-6f);
        assertEquals(1.0f, buf.getFloat(60), 1e-6f);
        // The original vec4(shading, rimStrength, additive, 0) stays at bytes 128..143.
        assertEquals(0.75f, buf.getFloat(128), 1e-6f);
        assertEquals(0.5f, buf.getFloat(132), 1e-6f);
        assertEquals(1.0f, buf.getFloat(136), 1e-6f);
        assertEquals(0.0f, buf.getFloat(140), 1e-6f);
        for (int i = 144; i < 176; i += Float.BYTES) {
            assertEquals(0.0f, buf.getFloat(i), 1e-6f);
        }
    }

    @Test
    void vfxGeometryReusesStaticTexturedRenderTypesAcrossInstances() {
        Identifier tex = Identifier.withDefaultNamespace("textures/misc/white.png");
        var g1 = new VfxGeometry(10L);
        var g2 = new VfxGeometry(11L);
        assertSame(g1.meshBatch(tex, false).renderType(), g2.meshBatch(tex, false).renderType());
        assertSame(g1.meshBatch(tex, true).renderType(), g2.meshBatch(tex, true).renderType());
    }

    @Test
    void combatDockSyncAndToastRoundTripAndPassiveFlashState() {
        var active = List.of(
                new dev.runrender.runtime.network.EnginePayloads.ActiveSlotHud(
                        "runrender:astral_orbit", "skill.runrender.astral_orbit",
                        dev.runrender.runtime.network.EnginePayloads.MODE_TOGGLE,
                        20.0, 0, 40, 1, 1, 0L, 0, 0, 0L, true),
                new dev.runrender.runtime.network.EnginePayloads.ActiveSlotHud(
                        "runrender:tempest_combo", "skill.runrender.tempest_combo",
                        dev.runrender.runtime.network.EnginePayloads.MODE_COMBO,
                        16.0, 15, 60, 1, 2, 240L, 2, 3, 250L, false)
        );
        var passives = List.of(
                new dev.runrender.runtime.network.EnginePayloads.PassiveSlotHud(
                        "runrender:astral_resonance", "passive.runrender.astral_resonance", 12, 40)
        );
        var dock = new dev.runrender.runtime.network.EnginePayloads.DockSync(
                active, 1, 0, 11, passives,
                dev.runrender.runtime.network.EnginePayloads.STATUS_SILENCE_BIT);

        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(),
                net.minecraft.core.RegistryAccess.EMPTY,
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        dev.runrender.runtime.network.EnginePayloads.DockSync.STREAM_CODEC.encode(buf, dock);
        var decodedDock = dev.runrender.runtime.network.EnginePayloads.DockSync.STREAM_CODEC.decode(buf);
        assertEquals(dock, decodedDock);

        var toast = new dev.runrender.runtime.network.EnginePayloads.CombatToast(
                dev.runrender.runtime.network.EnginePayloads.TOAST_REACTION,
                "runrender:storm_shatter", 14.0);
        var tBuf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(),
                net.minecraft.core.RegistryAccess.EMPTY,
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        dev.runrender.runtime.network.EnginePayloads.CombatToast.STREAM_CODEC.encode(tBuf, toast);
        assertEquals(toast, dev.runrender.runtime.network.EnginePayloads.CombatToast.STREAM_CODEC.decode(tBuf));

        try {
            EngineClientState.clear();
            EngineClientState.applyDock(decodedDock);
            assertEquals(2, EngineClientState.dock().activeSlots().size());
            assertEquals(1, EngineClientState.dock().passives().size());

            // Reaction toast takes priority over passive toast while still flashing the passive tile.
            EngineClientState.applyCombatToast(toast);
            var pToast = new dev.runrender.runtime.network.EnginePayloads.CombatToast(
                    dev.runrender.runtime.network.EnginePayloads.TOAST_PASSIVE,
                    "runrender:astral_resonance", 0.0);
            EngineClientState.applyCombatToast(pToast);
            assertEquals(toast, EngineClientState.activeToast());
            assertTrue(EngineClientState.passiveFlashAlpha("runrender:astral_resonance", System.currentTimeMillis()) > 0.0f);
        } finally {
            EngineClientState.clear();
        }
    }

    @Test
    void hudMonogramExtractsTwoUppercaseLettersCleanly() {
        assertEquals("QĐ", EngineHudLayer.monogramFor("Quỹ Đạo Tinh Tú"));
        assertEquals("LT", EngineHudLayer.monogramFor("Liên Trảm Bão Tố"));
        assertEquals("AO", EngineHudLayer.monogramFor("runrender:astral_orbit"));
        assertEquals("SK", EngineHudLayer.monogramFor("   "));
        assertEquals("M4", EngineHudLayer.abbreviateKeyName("Button 4"));
        assertEquals("LMB", EngineHudLayer.abbreviateKeyName("Left Button"));
        assertEquals("SHF", EngineHudLayer.abbreviateKeyName("Left Shift"));
        assertEquals("R", EngineHudLayer.abbreviateKeyName("R"));
    }

    @Test
    void entityStatusVisualsPayloadAndClientCacheRoundTrip() {
        var payload = new dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals(
                42,
                dev.runrender.runtime.network.EnginePayloads.VISUAL_FROST_BIT
                        | dev.runrender.runtime.network.EnginePayloads.VISUAL_SHIELD_BIT);
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(),
                net.minecraft.core.RegistryAccess.EMPTY,
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        try {
            dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals.STREAM_CODEC.encode(buf, payload);
            var decoded = dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals.STREAM_CODEC.decode(buf);
            assertEquals(payload, decoded);

            ClientEntityStatusVisuals.clear();
            assertEquals(0, ClientEntityStatusVisuals.getMask(42));
            ClientEntityStatusVisuals.apply(42, decoded.visualMask());
            assertEquals(decoded.visualMask(), ClientEntityStatusVisuals.getMask(42));
            ClientEntityStatusVisuals.apply(42, 0);
            assertEquals(0, ClientEntityStatusVisuals.getMask(42));
        } finally {
            ClientEntityStatusVisuals.clear();
            buf.release();
        }
    }

    @Test
    void softVolumeFadeCurveIsSmoothMonotonicAndClamped() {
        double range = SoftVolumePipeline.DEFAULT_SOFT_FADE_RANGE;
        assertEquals(0.0, SoftVolumePipeline.computeSoftFadeForTest(4.0, 5.0, range), 1e-9);
        assertEquals(0.0, SoftVolumePipeline.computeSoftFadeForTest(5.0, 5.0, range), 1e-9);
        assertEquals(0.5, SoftVolumePipeline.computeSoftFadeForTest(5.0 + range * 0.5, 5.0, range), 1e-9);
        assertEquals(1.0, SoftVolumePipeline.computeSoftFadeForTest(5.0 + range, 5.0, range), 1e-9);
        assertEquals(1.0, SoftVolumePipeline.computeSoftFadeForTest(50.0, 5.0, range), 1e-9);

        double quarter = SoftVolumePipeline.computeSoftFadeForTest(5.0 + range * 0.25, 5.0, range);
        double threeQuarter = SoftVolumePipeline.computeSoftFadeForTest(5.0 + range * 0.75, 5.0, range);
        assertTrue(quarter > 0.0 && quarter < 0.5);
        assertTrue(threeQuarter > 0.5 && threeQuarter < 1.0);
        assertEquals(1.0, quarter + threeQuarter, 1e-9);
    }

    @Test
    void vfxGeometryQueuesAndResetsSoftVolumeQuadsCameraRelative() {
        VfxGeometry geom = new VfxGeometry(77L);
        var cam = new net.minecraft.client.renderer.state.level.CameraRenderState();
        cam.pos = new net.minecraft.world.phys.Vec3(10.0, 20.0, 30.0);
        geom.begin(cam);

        assertFalse(geom.hasGeometry());
        assertEquals(0, geom.softVolumeQuadCount());

        geom.softVolumeQuadRelative(
                1f, 1f, 1f, 0x80AABBCC,
                2f, 1f, 1f, 0x80AABBCC,
                2f, 2f, 1f, 0x80AABBCC,
                1f, 2f, 1f, 0x80AABBCC);
        assertTrue(geom.hasGeometry());
        assertEquals(1, geom.softVolumeQuadCount());
        assertEquals(1, geom.volumeQuads);
        assertEquals(1.0f, geom.softVolumePositions()[0], 1e-5f);
        assertEquals(1.0f, geom.softVolumePositions()[1], 1e-5f);
        assertEquals(1.0f, geom.softVolumePositions()[2], 1e-5f);
        assertEquals(0x80AABBCC, geom.softVolumeColors()[0]);

        geom.begin(cam);
        assertEquals(0, geom.softVolumeQuadCount());
        assertEquals(0, geom.volumeQuads);
        assertFalse(geom.hasGeometry());
    }

    @Test
    void terrainImpactWeaponTrailAndDynamicTetherPayloadsRoundTrip() {
        var impact = new dev.runrender.runtime.network.EnginePayloads.TerrainImpact(
                12.5, 64.0, -8.25, 3.2f, 16,
                dev.runrender.runtime.network.EnginePayloads.DECAL_ARCANE_RUNE,
                0xFF5EE8DF, 4.5f, 0.0f, 1.0f, 0.0f);
        var trail = new dev.runrender.runtime.network.EnginePayloads.WeaponTrailCue(
                7, false, 0xFF8CD6FF, 0xFFF2FBFF, 1.75f, 0.42f,
                dev.runrender.runtime.network.EnginePayloads.TRAIL_SLASH_ARC);
        var tether = new dev.runrender.runtime.network.EnginePayloads.DynamicTetherCue(
                99L, 7, 14, 1.0, 2.0, 3.0, 8.0, 2.5, -2.0,
                0xFF64E8FF, 0xFFF2FDFF, 0.08f, 0.55f, 3.0f,
                dev.runrender.runtime.network.EnginePayloads.TETHER_ARCANE_BIND);

        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(),
                net.minecraft.core.RegistryAccess.EMPTY,
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        try {
            dev.runrender.runtime.network.EnginePayloads.TerrainImpact.STREAM_CODEC.encode(buf, impact);
            assertEquals(impact, dev.runrender.runtime.network.EnginePayloads.TerrainImpact.STREAM_CODEC.decode(buf));

            dev.runrender.runtime.network.EnginePayloads.WeaponTrailCue.STREAM_CODEC.encode(buf, trail);
            assertEquals(trail, dev.runrender.runtime.network.EnginePayloads.WeaponTrailCue.STREAM_CODEC.decode(buf));

            dev.runrender.runtime.network.EnginePayloads.DynamicTetherCue.STREAM_CODEC.encode(buf, tether);
            assertEquals(tether, dev.runrender.runtime.network.EnginePayloads.DynamicTetherCue.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void terrainDecalMathAndTexturedBox3DEmitSixFaces() {
        assertEquals(0.5, ClientTerrainEffects.computeDecalUv(10.0, 10.0, 4.0), 1e-9);
        assertEquals(0.0, ClientTerrainEffects.computeDecalUv(6.0, 10.0, 4.0), 1e-9);
        assertEquals(1.0, ClientTerrainEffects.computeDecalUv(14.0, 10.0, 4.0), 1e-9);

        assertEquals(0.0, ClientTerrainEffects.computeDecalAlpha(0.0, 2.0), 1e-9);
        assertEquals(1.0, ClientTerrainEffects.computeDecalAlpha(0.5, 2.0), 1e-9);
        assertEquals(0.0, ClientTerrainEffects.computeDecalAlpha(2.0, 2.0), 1e-9);

        assertEquals(1.0, ClientTerrainEffects.computeDebrisScale(0.2, 1.0), 1e-9);
        assertTrue(ClientTerrainEffects.computeDebrisScale(0.86, 1.0) > 0.0
                && ClientTerrainEffects.computeDebrisScale(0.86, 1.0) < 1.0);
        assertEquals(0.0, ClientTerrainEffects.computeDebrisScale(1.0, 1.0), 1e-9);

        VfxGeometry geom = new VfxGeometry(88L);
        var cam = new net.minecraft.client.renderer.state.level.CameraRenderState();
        cam.pos = net.minecraft.world.phys.Vec3.ZERO;
        geom.begin(cam);
        var batch = geom.meshBatch(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS, false);
        geom.texturedBox3D(batch, 0, 1, 2, 0.2, 0.2, 0.2,
                1, 0, 0, 0, 1, 0, 0, 0, 1, 0f, 0f, 1f, 1f, 0xFF88CC66);
        assertEquals(6, geom.meshQuads);
        assertEquals(24, geom.batchVertexCount());

        // Compound stair VoxelShape must resolve exact 0.5 lower tread & 1.0 upper tread per quadrant
        var stairShape = net.minecraft.world.phys.shapes.Shapes.or(
                net.minecraft.world.phys.shapes.Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0),
                net.minecraft.world.phys.shapes.Shapes.box(0.0, 0.5, 0.5, 1.0, 1.0, 1.0));
        assertEquals(0.5, ClientTerrainEffects.sampleSubCellMaxY(stairShape, 0.25, 0.25), 1e-6);
        assertEquals(0.5, ClientTerrainEffects.sampleSubCellMaxY(stairShape, 0.75, 0.25), 1e-6);
        assertEquals(1.0, ClientTerrainEffects.sampleSubCellMaxY(stairShape, 0.25, 0.75), 1e-6);
        assertEquals(1.0, ClientTerrainEffects.sampleSubCellMaxY(stairShape, 0.75, 0.75), 1e-6);

        var outerCornerStair = net.minecraft.world.phys.shapes.Shapes.or(
                net.minecraft.world.phys.shapes.Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0),
                net.minecraft.world.phys.shapes.Shapes.box(0.5, 0.5, 0.5, 1.0, 1.0, 1.0));
        assertEquals(0.5, ClientTerrainEffects.sampleSubCellMaxY(outerCornerStair, 0.25, 0.75), 1e-6);
        assertEquals(1.0, ClientTerrainEffects.sampleSubCellMaxY(outerCornerStair, 0.75, 0.75), 1e-6);
    }

    @Test
    void weaponPoseSweepsBladeAndDynamicTetherLocksEndpointsWithSag() {
        double[] poseStart = new double[6];
        double[] poseEnd = new double[6];
        double bladeLen = 1.6;
        ClientEntityAttachedVfx.computeWeaponPose(0, 0, 0, 1.8, 0, 0, 0, 1.0, 0.0, bladeLen,
                dev.runrender.runtime.network.EnginePayloads.TRAIL_SLASH_ARC, poseStart);
        ClientEntityAttachedVfx.computeWeaponPose(0, 0, 0, 1.8, 0, 0, 0, 1.0, 1.0, bladeLen,
                dev.runrender.runtime.network.EnginePayloads.TRAIL_SLASH_ARC, poseEnd);

        double startBladeLen = Math.hypot(Math.hypot(poseStart[3] - poseStart[0], poseStart[4] - poseStart[1]),
                poseStart[5] - poseStart[2]);
        double endBladeLen = Math.hypot(Math.hypot(poseEnd[3] - poseEnd[0], poseEnd[4] - poseEnd[1]),
                poseEnd[5] - poseEnd[2]);
        assertEquals(bladeLen, startBladeLen, 1e-6);
        assertEquals(bladeLen, endBladeLen, 1e-6);
        // Slash sweeps across X from negative-right side to positive-left side when facing +Z
        assertTrue(poseEnd[3] > poseStart[3] + 1.0, "Weapon tip should sweep broadly across front arc");

        // Dynamic tether endpoints & catenary sag
        double[] p0 = new double[3];
        double[] pMid = new double[3];
        double[] p1 = new double[3];
        ClientEntityAttachedVfx.evaluateTetherPoint(0, 5, 0, 10, 5, 0, 0.0, 0.6, 1.0,
                dev.runrender.runtime.network.EnginePayloads.TETHER_CHAIN_ENERGY, 0, p0);
        ClientEntityAttachedVfx.evaluateTetherPoint(0, 5, 0, 10, 5, 0, 0.5, 0.6, 1.0,
                dev.runrender.runtime.network.EnginePayloads.TETHER_CHAIN_ENERGY, 0, pMid);
        ClientEntityAttachedVfx.evaluateTetherPoint(0, 5, 0, 10, 5, 0, 1.0, 0.6, 1.0,
                dev.runrender.runtime.network.EnginePayloads.TETHER_CHAIN_ENERGY, 0, p1);
        assertEquals(0.0, p0[0], 1e-9);
        assertEquals(5.0, p0[1], 1e-9);
        assertEquals(10.0, p1[0], 1e-9);
        assertEquals(5.0, p1[1], 1e-9);
        assertTrue(pMid[1] < 5.0 - 0.1, "Catenary tether midpoint must sag downward");

        // Twin helix strands are opposite at midpoint
        double[] h0 = new double[3];
        double[] h1 = new double[3];
        ClientEntityAttachedVfx.evaluateTetherPoint(0, 5, 0, 10, 5, 0, 0.5, 0.0, 0.4,
                dev.runrender.runtime.network.EnginePayloads.TETHER_ARCANE_BIND, 0, h0);
        ClientEntityAttachedVfx.evaluateTetherPoint(0, 5, 0, 10, 5, 0, 0.5, 0.0, 0.4,
                dev.runrender.runtime.network.EnginePayloads.TETHER_ARCANE_BIND, 1, h1);
        assertEquals(5.0, (h0[1] + h1[1]) * 0.5, 1e-6);
        assertEquals(0.0, (h0[2] + h1[2]) * 0.5, 1e-6);
        assertTrue(Math.hypot(h0[1] - h1[1], h0[2] - h1[2]) > 0.35);
    }

    @Test
    void translucentSortKeysOrderOpaqueBeforeFarToNearTranslucentBeforeAdditive() {
        long solidKey = GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(false, false, true), 1, 10, 20);
        long farTransKey = GpuMeshCache.buildTranslucentSortKey(new Matrix4f().translation(0, 0, -12), true, 1);
        long nearTransKey = GpuMeshCache.buildTranslucentSortKey(new Matrix4f().translation(0, 0, -4), true, 1);
        long addKey = GpuMeshCache.buildSortKey(GpuMeshCache.pipelineRank(true, false, false), 1, 10, 20);

        assertTrue(solidKey < farTransKey, "Opaque must draw before translucent");
        assertTrue(farTransKey < nearTransKey, "Farther translucent mesh must draw before nearer translucent mesh");
        assertTrue(nearTransKey < addKey, "Translucent must draw before additive");

        VfxGeometry gNear = new VfxGeometry(1L);
        VfxGeometry gFar = new VfxGeometry(2L);
        VfxGeometry gMid = new VfxGeometry(3L);
        gNear.setCameraSortDistanceSq(4.0);
        gFar.setCameraSortDistanceSq(100.0);
        gMid.setCameraSortDistanceSq(25.0);
        var list = new java.util.ArrayList<>(List.of(gNear, gFar, gMid));
        ClientVfxManager.sortBackToFront(list);
        assertSame(gFar, list.get(0));
        assertSame(gMid, list.get(1));
        assertSame(gNear, list.get(2));
    }

    @Test
    void screenJuiceCurvesAndDynamicLightFalloffBehaveSmoothly() {
        assertEquals(0.0, ClientScreenJuice.computeLowHpVignette(10.0, 20.0, 0.0), 1e-9);
        assertTrue(ClientScreenJuice.computeLowHpVignette(3.0, 20.0, 0.2) > 0.1);

        assertEquals(0.30, ClientScreenJuice.computeFlashAlpha(0.0, 0.12, 0.30), 1e-9);
        assertEquals(0.075, ClientScreenJuice.computeFlashAlpha(0.06, 0.12, 0.30), 1e-9);
        assertEquals(0.0, ClientScreenJuice.computeFlashAlpha(0.12, 0.12, 0.30), 1e-9);

        assertEquals(1.0, ClientTerrainEffects.computeLightHeightAttenuation(0.0, 5.5), 1e-9);
        assertTrue(ClientTerrainEffects.computeLightHeightAttenuation(1.5, 5.5) > 0.2);
        assertEquals(0.0, ClientTerrainEffects.computeLightHeightAttenuation(5.5, 5.5), 1e-9);
    }

    @Test
    void inlinePureVolumeShapesSliceCleanlyAndBundledDemoResourcesAreAbsent() {
        String[] shapes = { "GALAXY", "TORUS", "SHOCK_SHELL" };
        var slicer = new dev.runrender.presentation.VolumeSlicer();
        var quadOut = new dev.runrender.presentation.VolumeSlicer.QuadOutput(2048);

        for (String shape : shapes) {
            String json = """
                    {
                      "vdf_version": 2,
                      "id": "test:volume_%s",
                      "phases": {
                        "main": {
                          "duration": 2.0,
                          "elements": [{
                            "id": "vol",
                            "duration": 2.0,
                            "volume": {
                              "shape": "%s",
                              "radius": 2.5,
                              "height": 2.0,
                              "density": 1.2,
                              "slices": 24
                            }
                          }]
                        }
                      }
                    }
                    """.formatted(shape.toLowerCase(java.util.Locale.ROOT), shape);
            var def = dev.runrender.definition.VdfJsonReader.load(json);
            var session = dev.runrender.playback.SkillSession.create(def);
            session.start();
            session.tick(0.8);
            assertEquals(1, session.currentSnapshot().volumes().count());
            assertEquals(0, session.currentSnapshot().ribbons().stripCount());
            assertEquals(0, session.currentSnapshot().arcs().stripCount());
            slicer.sliceInto(session.currentSnapshot().volumes(), 0.0, 3.0, -10.5, quadOut);
            assertTrue(quadOut.quadCount() > 50 && quadOut.quadCount() <= 2048,
                    "Expected volume quads for " + shape + ", got " + quadOut.quadCount());
        }

        // Verify no bundled demo VDFs, models, animations, or built-in skills ship in the mod jar
        assertNull(Batch3RuntimeTest.class.getResource("/assets/runrender/vdf/nebula_vortex/galaxy.vdf.json"));
        assertNull(Batch3RuntimeTest.class.getResource("/assets/runrender/vdf/arc_test/sky_strike.vdf.json"));
        assertNull(Batch3RuntimeTest.class.getResource("/assets/runrender/player_animations/ground_slam.json"));
        assertNull(Batch3RuntimeTest.class.getResource("/data/runrender/skills/prism_javelin.json"));
    }

    @Test
    void volumeRaymarchUnitBoxIntersectionWorksOutsideInsideAndOnMiss() {
        // Ray from outside (z=-5) along +Z hits [-1, +1]^3 at t=[4, 6]
        double[] hitOut = VolumeRaymarchPipeline.intersectUnitBoxForTest(0.0, 0.0, -5.0, 0.0, 0.0, 1.0);
        assertNotNull(hitOut);
        assertEquals(4.0, hitOut[0], 1e-6);
        assertEquals(6.0, hitOut[1], 1e-6);

        // Ray originating INSIDE the volume clamps tEntry to 0.0 and exits at +1.0
        double[] hitIn = VolumeRaymarchPipeline.intersectUnitBoxForTest(0.0, 0.0, 0.25, 0.0, 0.0, 1.0);
        assertNotNull(hitIn);
        assertEquals(0.0, hitIn[0], 1e-6);
        assertEquals(0.75, hitIn[1], 1e-6);

        // Ray missing the box returns null
        assertNull(VolumeRaymarchPipeline.intersectUnitBoxForTest(3.0, 0.0, -5.0, 0.0, 0.0, 1.0));

        // All 9 volume shapes map to distinct shader IDs 0..8
        var seen = new java.util.HashSet<Integer>();
        for (var shape : dev.runrender.model.VisualSpec.VolumeSmoke.Shape.values()) {
            assertTrue(seen.add(VolumeRaymarchPipeline.shapeId(shape)));
        }
        assertEquals(9, seen.size());

        // Adaptive close-up ray-march steps (Half-Res vs Full-Res)
        int insideSteps = VolumeRaymarchPipeline.computeAdaptiveSteps(0.5, 4.8, 15, true);
        int midSteps = VolumeRaymarchPipeline.computeAdaptiveSteps(10.0, 4.8, 15, true);
        int farHalfSteps = VolumeRaymarchPipeline.computeAdaptiveSteps(20.0, 4.8, 15, true);
        int farFullSteps = VolumeRaymarchPipeline.computeAdaptiveSteps(20.0, 4.8, 15, false);
        assertTrue(insideSteps >= 10 && insideSteps <= 11, "Expected 10..11 steps inside volume, got " + insideSteps);
        assertTrue(farHalfSteps >= 12 && farHalfSteps <= 14, "Expected 12..14 half-res steps far, got " + farHalfSteps);
        assertTrue(farFullSteps >= 14 && farFullSteps <= 18, "Expected 14..18 full-res steps far, got " + farFullSteps);
        assertTrue(insideSteps <= midSteps && midSteps <= farHalfSteps && insideSteps < farHalfSteps,
                "Expected adaptive steps to increase monotonically with distance");

        // Hysteresis Full-Res <-> Half-Res deadband (enter > 18%, exit < 12%, no oscillation in 12..18%)
        assertEquals(1.0, VolumeRaymarchPipeline.estimateScreenAreaCoverage(2.0, 4.8), 1e-6);
        assertTrue(VolumeRaymarchPipeline.estimateScreenAreaCoverage(4.0, 1.6) > 0.18,
                "F5 third-person distance around azure_aura must enter Half-Res");
        assertTrue(VolumeRaymarchPipeline.estimateScreenAreaCoverage(35.0, 3.8) < 0.10);
        assertFalse(VolumeRaymarchPipeline.updateHalfResHysteresis(false, 0.15));
        assertTrue(VolumeRaymarchPipeline.updateHalfResHysteresis(false, 0.20));
        assertTrue(VolumeRaymarchPipeline.updateHalfResHysteresis(true, 0.15));
        assertTrue(VolumeRaymarchPipeline.updateHalfResHysteresis(true, 0.12));
        assertFalse(VolumeRaymarchPipeline.updateHalfResHysteresis(true, 0.11));

        // Analytic 2-segment hollow-shell ray skip for SHOCK_SHELL (R_out = 1.02*r, R_in = 0.42*r)
        double[] centerShot = VolumeRaymarchPipeline.intersectHollowShellForTest(0.0, 0.0, -10.0, 0.0, 0.0, 1.0, 4.0);
        assertNotNull(centerShot);
        assertEquals(5.92, centerShot[0], 1e-4); // enters outer sphere at -4.08 => t = 5.92
        assertEquals(2.40, centerShot[1], 1e-4); // front shell thickness (4.08 - 1.68)
        assertEquals(11.68, centerShot[2], 1e-4); // exits inner core at +1.68 => t = 11.68
        assertEquals(2.40, centerShot[3], 1e-4); // back shell thickness

        // Camera inside hollow core: seg0Len = 0, marches ONLY the shell wall ahead
        double[] insideCore = VolumeRaymarchPipeline.intersectHollowShellForTest(0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 4.0);
        assertNotNull(insideCore);
        assertEquals(0.0, insideCore[1], 1e-4);
        assertEquals(1.68, insideCore[2], 1e-4);
        assertEquals(2.40, insideCore[3], 1e-4);

        // Grazing ray outside inner core (x = 2.8 > 1.68): single continuous shell segment
        double[] grazing = VolumeRaymarchPipeline.intersectHollowShellForTest(2.8, 0.0, -10.0, 0.0, 0.0, 1.0, 4.0);
        assertNotNull(grazing);
        assertTrue(grazing[1] > 4.0);
        assertEquals(0.0, grazing[3], 1e-6);

        // VfxGeometry queues & resets raymarch volume draws
        VfxGeometry geom = new VfxGeometry(91L);
        var cam = new net.minecraft.client.renderer.state.level.CameraRenderState();
        cam.pos = new net.minecraft.world.phys.Vec3(1.0, 2.0, 3.0);
        geom.begin(cam);
        double[] id = new double[9];
        dev.runrender.model.Orientation.setIdentity(id, 0);
        var spec = new dev.runrender.model.VisualSpec.VolumeSmoke(
                dev.runrender.model.VisualSpec.VolumeSmoke.Shape.GALAXY, 4.0, 1.6, 1.4, 1.5, 0.9, 1.5,
                12, 9, dev.runrender.model.Vec3.ZERO, 0.8, dev.runrender.model.Curve.ONE, dev.runrender.model.Curve.ONE,
                new dev.runrender.model.Vec3(1, 0.9, 0.7), new dev.runrender.model.Vec3(0.2, 0.3, 0.8), 1.6);
        geom.raymarchVolume(spec, 4.0, 5.0, 6.0, 1.0, 1.0, 1.0, id, 0, 0.4, 1.0);
        assertTrue(geom.hasGeometry());
        assertEquals(1, geom.raymarchVolumeCount());
        assertEquals(3.0f, geom.raymarchVolumeDraw(0).relX, 1e-5f);
        geom.begin(cam);
        assertEquals(0, geom.raymarchVolumeCount());
    }
}
