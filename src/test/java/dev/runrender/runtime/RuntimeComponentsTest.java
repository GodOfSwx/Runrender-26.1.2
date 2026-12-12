package dev.runrender.runtime;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.RunRenderEngine;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.runtime.client.VfxPlayback;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.network.VfxPayloads;
import dev.runrender.runtime.server.SkillCatalog;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class RuntimeComponentsTest {
    @Test
    void engineStartsCleanWithoutBuiltInSamplesAndValidatesInlineSkillVdfPair() throws IOException {
        var cfg = SkillJsonReader.parseEngineConfig(readResource("/data/runrender/skill_engine.json"));
        assertEquals("", cfg.defaultSkill());
        assertTrue(SkillCatalog.all().isEmpty());
        assertTrue(SkillCatalog.orderedIds().isEmpty());

        var spec = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:sample_beam",
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 24.0 },
                    "detector": { "shape": "RAY_CAPSULE" },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 24, "interval_ticks": 4 },
                    "effects": { "length_param": "beamLength" }
                  },
                  "vfx": { "asset": "test:skill/beam", "charge_param": "beamLength", "min_param_scale": 1.0, "max_param_scale": 24.0 }
                }
                """);
        var vdf = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:skill/beam",
                  "params": { "beamLength": { "default": 24.0, "min": 0.5, "max": 48.0 } },
                  "phases": {
                    "beam": {
                      "duration": 1.2,
                      "elements": [{ "id": "core", "duration": 1.2, "scale": [1, { "param": "beamLength" }, 1], "beam": { "width": 0.3, "length": 1.0 } }]
                    }
                  }
                }
                """);
        assertEquals(spec.vfx().asset(), vdf.id());
        assertTrue(vdf.params().containsKey(spec.vfx().chargeParam()));
    }

    private static String readResource(String path) throws IOException {
        try (var stream = RuntimeComponentsTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void placementProducesOrthonormalRightUpForwardBasis() {
        VfxPlayback.Placement p = VfxPlayback.Placement.fromYawPitch(90.0f, 0.0f);
        assertEquals(1.0, p.forward().length(), 1e-6);
        assertEquals(1.0, p.right().length(), 1e-6);
        assertEquals(1.0, p.up().length(), 1e-6);
        assertEquals(0.0, p.forward().dot(p.right()), 1e-6);
        assertEquals(0.0, p.forward().dot(p.up()), 1e-6);

        VfxPlayback.Placement zeroSafe = VfxPlayback.Placement.facing(Vec3.ZERO);
        assertEquals(1.0, zeroSafe.forward().length(), 1e-6);
    }

    @Test
    void modIdMatchesCleanRunrenderNamespace() {
        assertEquals("runrender", RunRenderMod.ID);
    }

    @Test
    void threeSourceLayersAreAvailableInRuntimeClasspath() {
        assertEquals("engine", RunRenderEngine.LAYER);
        assertEquals("SkillSession", SkillSession.class.getSimpleName());
        assertEquals("runrender", RunRenderMod.ID);
    }

    @Test
    void vfxPayloadsRoundTripCleanlyOverRegistryFriendlyByteBuf() {
        var signal = VfxPayloads.Control.signal(42L, 1205L, "release", new Vec3(8, 9, 10), new Vec3(1, 0, 0));
        var startOut = new VfxPayloads.Start(
                42L,
                Identifier.fromNamespaceAndPath("runrender", "demo/arc"),
                "release",
                true,
                1200L,
                1440L,
                VfxPayloads.ANCHOR_ENTITY_EYES,
                99,
                1.5, 64.0, -3.25,
                45.0f, -15.0f,
                Map.of("power", 1.75, "spread", 0.9),
                List.of(VfxPayloads.Control.setParam(42L, 1205L, "power", 2.25), signal),
                0.5,
                false,
                null,
                0.36,
                -0.34
        );
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            VfxPayloads.Start.STREAM_CODEC.encode(buf, startOut);
            VfxPayloads.Start startIn = VfxPayloads.Start.STREAM_CODEC.decode(buf);
            assertEquals(startOut, startIn);
            assertEquals(0, buf.readableBytes());

            VfxPayloads.Control.STREAM_CODEC.encode(buf, signal);
            VfxPayloads.Control ctrlIn = VfxPayloads.Control.STREAM_CODEC.decode(buf);
            assertEquals(signal, ctrlIn);
            assertEquals(0, buf.readableBytes());

            var engineInputOut = new EnginePayloads.SkillInput(
                    "runrender:charged_orb", EnginePayloads.InputAction.PRESS, 77);
            EnginePayloads.SkillInput.STREAM_CODEC.encode(buf, engineInputOut);
            assertEquals(engineInputOut, EnginePayloads.SkillInput.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());

            var hudOut = new EnginePayloads.HudSync(
                    "runrender:charged_orb", "skill.runrender.charged_orb", 18, 30, 14, 6, 30, true, 75.0, 100.0, "", 2, 4);
            EnginePayloads.HudSync.STREAM_CODEC.encode(buf, hudOut);
            assertEquals(hudOut, EnginePayloads.HudSync.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());

            var cycleOut = new EnginePayloads.CycleSkill(1);
            EnginePayloads.CycleSkill.STREAM_CODEC.encode(buf, cycleOut);
            assertEquals(cycleOut, EnginePayloads.CycleSkill.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());

            var selectOut = new EnginePayloads.SelectSkill("runrender:void_orb_drop");
            EnginePayloads.SelectSkill.STREAM_CODEC.encode(buf, selectOut);
            assertEquals(selectOut, EnginePayloads.SelectSkill.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());

            var catalogOut = new EnginePayloads.SkillCatalogSync(List.of(
                    new EnginePayloads.SkillOption("runrender:void_orb_drop", "skill.runrender.void_orb_drop", 25.0, 80, 1),
                    new EnginePayloads.SkillOption("runrender:electric_orb", "skill.runrender.electric_orb", 20.0, 30, 2)));
            EnginePayloads.SkillCatalogSync.STREAM_CODEC.encode(buf, catalogOut);
            assertEquals(catalogOut, EnginePayloads.SkillCatalogSync.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void catalogFlagsRoundTripWithoutChangingTheOptionSize() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            int referenceSize = 0;
            for (int flags = 0; flags < 8; flags++) {
                var option = new EnginePayloads.SkillOption("test:skill", "Skill", 0, 0, 1,
                        (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0);
                var packet = new EnginePayloads.SkillCatalogSync(List.of(option));
                EnginePayloads.SkillCatalogSync.STREAM_CODEC.encode(buf, packet);
                if (flags == 0) referenceSize = buf.readableBytes();
                assertEquals(referenceSize, buf.readableBytes());
                assertEquals(flags, buf.getUnsignedByte(buf.writerIndex() - 1));
                assertEquals(packet, EnginePayloads.SkillCatalogSync.STREAM_CODEC.decode(buf));
                assertEquals(0, buf.readableBytes());
            }
        } finally {
            buf.release();
        }
    }

    @Test
    void catalogWireCountIsSymmetricAtTheBoundary() {
        var option = new EnginePayloads.SkillOption("test:skill", "Skill", 0, 1, 1);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            for (int n : new int[]{255, 256}) {
                var packet = new EnginePayloads.SkillCatalogSync(java.util.Collections.nCopies(n, option));
                EnginePayloads.SkillCatalogSync.STREAM_CODEC.encode(buf, packet);
                assertEquals(packet, EnginePayloads.SkillCatalogSync.STREAM_CODEC.decode(buf));
                assertEquals(0, buf.readableBytes());
            }
            assertThrows(IllegalArgumentException.class,
                    () -> new EnginePayloads.SkillCatalogSync(java.util.Collections.nCopies(257, option)));
            buf.writeVarInt(257);
            assertThrows(IllegalArgumentException.class, () -> EnginePayloads.SkillCatalogSync.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void targetLockRequestAndAcknowledgementRoundTripForLockAndUnlock() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            for (int id : new int[]{742, -1}) {
                var request = new EnginePayloads.SetLockTarget(id);
                var ack = new EnginePayloads.LockTargetAck(id);
                EnginePayloads.SetLockTarget.STREAM_CODEC.encode(buf, request);
                EnginePayloads.LockTargetAck.STREAM_CODEC.encode(buf, ack);
                assertEquals(request, EnginePayloads.SetLockTarget.STREAM_CODEC.decode(buf));
                assertEquals(ack, EnginePayloads.LockTargetAck.STREAM_CODEC.decode(buf));
                assertEquals(0, buf.readableBytes());
            }
        } finally {
            buf.release();
        }
    }

    @Test
    void previewAndLatestBeamPoseRoundTripWithSkillSpecificParameters() {
        var spec = new AimPreviewSpec(
                "test:ray", AimPreviewSpec.PreviewTrajectory.BEAM_RAY,
                12, 0, 0.3, 0, 1.2, 0, false,
                0, 0, 0, 0, false, 0, 0,
                false, 0, dev.runrender.engine.model.TargetFilter.DEFAULT, 0, 0, null);
        var preview = new EnginePayloads.SkillPreviewSync(spec);
        var piercing = new EnginePayloads.SkillPreviewSync(new AimPreviewSpec(
                "test:piercing", AimPreviewSpec.PreviewTrajectory.STRAIGHT,
                10, 2, 0.25, 0, 1, 0, false,
                0, 0, 0, 0, false, 0, 0,
                true, 0,
                dev.runrender.engine.model.TargetFilter.defaultsFor(
                        dev.runrender.engine.model.TargetFilter.Mode.HOSTILE_ONLY),
                0, 0, null));
        var pose = VfxPayloads.Control.anchorPose(12, 47, new Vec3(1, 2, 3), new Vec3(0, 0, 1), "ray", 4.5);
        var start = new VfxPayloads.Start(12, Identifier.parse("test:ray"), "", false, 40, 90,
                VfxPayloads.ANCHOR_ENTITY_EYES, 2, 1, 2, 3, 0, 0, Map.of(), List.of(), 1.2, false, pose);
        var freeAim = new VfxPayloads.Start(12, Identifier.parse("test:ray"), "", false, 40, 90,
                VfxPayloads.ANCHOR_ENTITY_EYES, 2, 1, 2, 3, 0, 0, Map.of(), List.of(), 1.2, false,
                VfxPayloads.Control.setParam(12, 48, "ray", 0));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            EnginePayloads.SkillPreviewSync.STREAM_CODEC.encode(buf, preview);
            EnginePayloads.SkillPreviewSync.STREAM_CODEC.encode(buf, piercing);
            EnginePayloads.SkillPreviewSync.STREAM_CODEC.encode(buf, new EnginePayloads.SkillPreviewSync(null));
            VfxPayloads.Start.STREAM_CODEC.encode(buf, start);
            VfxPayloads.Start.STREAM_CODEC.encode(buf, freeAim);
            assertEquals(preview, EnginePayloads.SkillPreviewSync.STREAM_CODEC.decode(buf));
            assertEquals(piercing, EnginePayloads.SkillPreviewSync.STREAM_CODEC.decode(buf));
            assertNull(EnginePayloads.SkillPreviewSync.STREAM_CODEC.decode(buf).preview());
            assertEquals(start, VfxPayloads.Start.STREAM_CODEC.decode(buf));
            assertEquals(freeAim, VfxPayloads.Start.STREAM_CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void horizontalPlacementLocksWorldUpAndFlatForwardWhilePitchFollowsAim() {
        VfxPlayback.Placement flat = VfxPlayback.Placement.horizontal(37.5f);
        assertEquals(0.0, flat.forward().y, 1e-6);
        assertEquals(0.0, flat.up().x, 1e-6);
        assertEquals(1.0, flat.up().y, 1e-6);
        assertEquals(0.0, flat.up().z, 1e-6);

        VfxPlayback.Placement pitched = VfxPlayback.Placement.fromYawPitch(37.5f, 30.0f);
        assertTrue(pitched.forward().y < -0.45, "Expected eye-aimed placement to pitch downward");
        assertTrue(pitched.up().y < 0.90, "Expected eye-aimed up vector to tilt with pitch");
    }
}
