package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.CoordSpace;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.runtime.network.VfxPayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SyncedVfxPlaybackTest {
    private static <T> T wire(StreamCodec<RegistryFriendlyByteBuf, T> codec, T message) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            codec.encode(buf, message);
            var decoded = codec.decode(buf);
            assertEquals(0, buf.readableBytes());
            return decoded;
        } finally {
            buf.release();
        }
    }

    private static void assertWorldMarker(VfxPlayback effect, float fraction, double x, double z) {
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var bounds = vertexBounds(effect.extract(camera, fraction, false).batch(null, false));
        assertEquals(x, bounds.avgX(), 1e-5);
        assertEquals(z, bounds.avgZ(), 1e-5);
    }

    @Test
    void entityToWorldRedirectOwnsTheExactHandoffFrameForLiveAndLateTrackers() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","phases":{"flight":{"duration":2,"elements":[{
                  "id":"marker","duration":2,"path":{"kind":"POINT","space":"LOCAL","offset":[0,0,2]},
                  "plane":{"width":1,"height":1}}]}}}
                """);
        var target = new Vec3(4, 2, 7);
        var move = VfxPayloads.Control.worldPosition(1, 102, target);
        var turn = new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 102, "", 0,
                target, new Vec3(1, 0, 0));
        var live = beam(def);
        var start = wire(VfxPayloads.Start.STREAM_CODEC, beamStart(100, null));
        live.syncAnchor(null, start.forwardOffset());
        live.beginSynced(start, 101);
        // StageInteractionRunner freezes the tracked entity at a world point before redirecting.
        live.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, move));
        live.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, turn));
        live.advanceSynced(102);
        assertWorldMarker(live, 0, 0, 4);

        // The tracker snapshot carries the latest position separately from the replayable turn.
        var joined = wire(VfxPayloads.Start.STREAM_CODEC, new VfxPayloads.Start(1, start.asset(), "", false,
                100, 340, VfxPayloads.ANCHOR_WORLD, -1, target.x, target.y, target.z, 0, 0,
                Map.of(), List.of(turn), start.forwardOffset(), false, move));
        var late = new VfxPlayback(1, joined.asset(), def, null, false, -1, false, target,
                VfxPlayback.Placement.horizontal(0), joined.params());
        late.syncAnchor(null, joined.forwardOffset());
        late.beginSynced(joined, 102);
        for (var effect : List.of(live, late)) {
            assertEquals(target, effect.worldAnchorPosition());
            assertEquals(0.1, effect.effectTime(), 1e-9);
            assertWorldMarker(effect, 1, 6, 7);
            effect.advanceSynced(103);
            assertWorldMarker(effect, 0, 6, 7);
            assertWorldMarker(effect, 1, 6, 7);
        }
    }

    private static final Vec3 TURN = new Vec3(4, 2, 7);
    private static final Vec3 EAST = new Vec3(1, 0, 0);

    private static VfxPlayback redirected(boolean late) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","initial_phase":"flight","phases":{
                  "flight":{"duration":3,"elements":[{"id":"marker","duration":3,
                    "path":{"kind":"POINT","space":"LOCAL","offset":[0,0,2]},
                    "plane":{"width":1,"height":1}}],
                    "transitions":[{"on":"SIGNAL","signal":"land","to":"fixed"}]},
                  "fixed":{"duration":2,"elements":[{"id":"end","duration":2,
                    "path":{"kind":"POINT","space":"LOCAL","offset":[0,0,2]},
                    "plane":{"width":1,"height":1}}]}}}
                """);
        var turn = new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 102, "", 0, TURN, EAST);
        var latest = VfxPayloads.Control.worldPosition(1, 104, new Vec3(10, 5, 9));
        // A late Start retains the original entity offsets, latest position and historical turn.
        var start = wire(VfxPayloads.Start.STREAM_CODEC, new VfxPayloads.Start(1, Identifier.parse(def.id()),
                "", false, 100, 340, late ? VfxPayloads.ANCHOR_WORLD : VfxPayloads.ANCHOR_ENTITY_EYES,
                late ? -1 : 12, late ? TURN.x : 0, late ? TURN.y : 0, late ? TURN.z : 0, 0, 0, Map.of(),
                late ? List.of(turn) : List.of(), 2, false, late ? latest : null, 0.5, 1));
        var pb = new VfxPlayback(1, start.asset(), def, null, false, start.anchorEntityId(), !late,
                new Vec3(start.x(), start.y(), start.z()), VfxPlayback.Placement.horizontal(0), start.params());
        pb.syncAnchor(null, start.rightOffset(), start.upOffset(), start.forwardOffset());
        pb.beginSynced(start, late ? 104 : 101);
        if (!late) {
            pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, VfxPayloads.Control.worldPosition(1, 102, TURN)));
            pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, turn));
            pb.advanceSynced(102);
            assertWorldMarker(pb, 1, 6, 7);
            pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC,
                    VfxPayloads.Control.worldPosition(1, 103, new Vec3(6, 3, 8))));
            pb.advanceSynced(103);
            assertWorldMarker(pb, 0, 6, 7);
            assertWorldMarker(pb, 0.5f, 7, 7.5);
            assertWorldMarker(pb, 1, 8, 8);
            pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, latest));
            pb.advanceSynced(104);
            assertWorldMarker(pb, 0.5f, 10, 8.5);
        }
        assertEquals(latest.targetPoint(), pb.worldAnchorPosition());
        assertWorldMarker(pb, 1, 12, 9);
        return pb;
    }

    @Test
    void entityRedirectFollowsAbsoluteWorldPositionsUntilAFixedSignal() {
        var live = redirected(false);
        var late = redirected(true);
        for (var pb : List.of(live, late)) {
            pb.syncEntityPose(new Vec3(90, 88, 80), 180, 30);
            pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 103, Vec3.ZERO));
            pb.advanceSynced(105);
            assertWorldMarker(pb, 1, 12, 9);
            var next = VfxPayloads.Control.worldPosition(1, 105, new Vec3(12, 7, 10));
            pb.acceptSyncedInput(next);
            pb.advanceSynced(105);
            assertWorldMarker(pb, 0.5f, 14, 10);
            pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC,
                    VfxPayloads.Control.signal(1, 106, "land", new Vec3(16, 3, 2), new Vec3(0, 0, -1))));
            pb.advanceSynced(106);
            pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 107, new Vec3(30, 2, 2)));
            pb.advanceSynced(107);
            assertEquals("fixed", pb.currentPhase());
            assertWorldMarker(pb, 1, 16, 0);
        }
    }

    @Test
    void previouslyStaticWorldTurnMovesSmoothlyAndAnUnpairedRedirectRemainsAnalytic() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","phases":{"flight":{"duration":2,"elements":[{
                  "id":"marker","duration":2,"path":{"kind":"POINT","space":"LOCAL","offset":[0,0,2]},
                  "plane":{"width":1,"height":1}}]}}}
                """);
        for (boolean paired : List.of(false, true)) {
            var pb = playback(def);
            pb.beginSynced(start(List.of()), 100);
            if (paired) pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 102, TURN));
            pb.acceptSyncedInput(new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 102, "", 0, TURN, EAST));
            pb.advanceSynced(102);
            pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 103, new Vec3(8, 2, 9)));
            pb.advanceSynced(103);
            assertWorldMarker(pb, 0, 6, 7);
            assertWorldMarker(pb, 0.5f, paired ? 8 : 6, paired ? 8 : 7);
            assertWorldMarker(pb, 1, paired ? 10 : 6, paired ? 9 : 7);
        }
    }

    @Test
    void lateTrackerRestoresLatestWorldPositionAfterReplayingTheTurn() {
        var pb = redirected(true);
        pb.acceptSyncedInput(VfxPayloads.Control.signal(1, 101, "ignored", Vec3.ZERO));
        pb.advanceSynced(104);
        assertEquals(new Vec3(10, 5, 9), pb.worldAnchorPosition());
        assertWorldMarker(pb, 1, 12, 9);
    }

    @Test
    void aLateRicochetReplaysTheReflectedPathWithoutRestartingTheFlight() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","phases":{"flight":{"duration":1,"elements":[{
                 "id":"body","duration":1,"path":{"kind":"LINEAR","space":"LOCAL","from":[0,0,0],"to":[0,0,4]},
                 "plane":{"width":1,"height":1}}]}}}
                """);
        var bounce = new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 102, "", 0.5,
                new Vec3(0, 0, 1), new Vec3(0, 0, -1));
        var live = playback(def);
        live.beginSynced(start(List.of()), 100);
        live.advanceSynced(104);
        live.acceptSyncedInput(bounce);
        live.advanceSynced(104);
        var late = playback(def);
        late.beginSynced(start(List.of(bounce)), 104);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (var effect : List.of(live, late)) {
            assertEquals(0.2, effect.effectTime(), 1e-8);
            // 0.5 blocks to the wall, then 0.3 blocks back along -Z.
            assertEquals(0.2, vertexBounds(effect.extract(camera, 1).batch(null, false)).avgZ(), 1e-5);
        }
    }

    @Test
    void movingWorldAnchorInterpolatesBetweenServerPositionsAndStartsAtTheLatestOnJoin() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:moving","phases":{"move":{"duration":4,"elements":[
                   {"id":"body","duration":4,"plane":{"width":2,"height":2}}
                ]}}}
                """);
        Vec3 start = new Vec3(1, 10, 3), end = new Vec3(2, 6, 5);
        var zero = VfxPayloads.Control.worldPosition(1, 100, start);
        var move = VfxPayloads.Control.worldPosition(1, 102, end);
        var live = playback(def);
        live.beginSynced(movingStart(zero), 100);
        live.advanceSynced(101);
        live.acceptSyncedInput(move);
        live.advanceSynced(102);

        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        assertEquals(9.0, vertexBounds(live.extract(camera, 0.5F).batch(null, false)).maxY(), 1e-6);
        assertEquals(end, live.worldAnchorPosition());

        var late = playback(def);
        late.beginSynced(movingStart(move), 103);
        late.acceptSyncedInput(zero);
        late.advanceSynced(104);
        assertEquals(end, late.worldAnchorPosition());
    }

    private static VfxPayloads.Start movingStart(VfxPayloads.Control state) {
        return new VfxPayloads.Start(1, Identifier.parse("test:moving"), "", false, 100, 180,
                VfxPayloads.ANCHOR_WORLD, -1, 1, 10, 3, 0, 0, Map.of(), List.of(), 0, false, state);
    }

    @Test
    void sameClockWorldCorrectionRefreshesTheFrameAndTheNextInterpolationBaseline() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:moving","phases":{"move":{"duration":4,"elements":[
                  {"id":"body","duration":4,"plane":{"width":1,"height":1}},
                  {"id":"dust","duration":4,"material":{"texture":"test:dust.png","blend":"ALPHA"},
                   "emit":{"burst":2,"particle":{"capacity":8,"lifetime":1,"space":"WORLD"}}}
                ]}}}
                """);
        var start = VfxPayloads.Control.worldPosition(1, 100, new Vec3(1, 10, 3));
        var move = VfxPayloads.Control.worldPosition(1, 101, new Vec3(2, 11, 5));
        var fix = VfxPayloads.Control.worldPosition(1, 101, new Vec3(6, 12, 7));
        var next = VfxPayloads.Control.worldPosition(1, 102, new Vec3(8, 14, 13));
        var live = playback(def);
        live.beginSynced(wire(VfxPayloads.Start.STREAM_CODEC, movingStart(start)), 100);
        live.acceptSyncedInput(move);
        live.advanceSynced(101);
        assertWorldMarker(live, 0.5F, 1.5, 4);
        int steps = live.sessionTickCount();
        live.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, fix));
        live.acceptSyncedInput(start); // stale, even before the pending fix is applied
        live.advanceSynced(101);
        assertEquals(steps, live.sessionTickCount());
        assertEquals(0.05, live.effectTime(), 1e-9);
        assertEquals(fix.targetPoint(), live.worldAnchorPosition());

        var late = playback(def);
        late.beginSynced(wire(VfxPayloads.Start.STREAM_CODEC, movingStart(fix)), 101);
        for (float fraction : new float[]{0, 0.5F, 1}) {
            assertWorldMarker(live, fraction, 6, 7);
            assertWorldMarker(late, fraction, 6, 7);
        }
        assertEquals(2, live.geometry().particles);
        var dust = vertexBounds(live.geometry().batch(Identifier.parse("test:dust.png"), false));
        assertEquals(1, dust.avgX(), 1e-5);
        assertEquals(3, dust.avgZ(), 1e-5);

        live.acceptSyncedInput(next);
        live.advanceSynced(101);
        assertWorldMarker(live, 1, 6, 7);
        live.advanceSynced(102);
        assertWorldMarker(live, 0, 6, 7);
        assertWorldMarker(live, 0.5F, 7, 10);
        assertWorldMarker(live, 1, 8, 13);
        live.acceptSyncedInput(next);
        live.advanceSynced(102);
        assertWorldMarker(live, 0.5F, 7, 10); // duplicate must not flatten an interpolated frame
    }

    @Test
    void worldCorrectionDoesNotFlattenAlreadyDrainingWorldParticles() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:moving","phases":{"move":{"duration":0.05,"elements":[
                  {"id":"dust","duration":0.05,"material":{"texture":"test:dust.png","blend":"ALPHA"},
                   "emit":{"burst":1,"motion":{"vel":[4,0,0]},"particle":{"lifetime":1,"space":"WORLD"}}}
                ]}}}
                """);
        var pb = playback(def);
        pb.beginSynced(movingStart(VfxPayloads.Control.worldPosition(1, 100, new Vec3(1, 10, 3))), 102);
        pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 102, new Vec3(8, 14, 13)));
        pb.advanceSynced(102);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (float fraction : new float[]{0, 0.5F, 1}) {
            var geometry = pb.extract(camera, fraction, false);
            var dust = vertexBounds(geometry.batch(Identifier.parse("test:dust.png"), false));
            assertEquals(1.2 + 0.2 * fraction, dust.avgX(), 1e-5);
        }
    }

    @Test
    void sameClockWorldMoveCannotResampleAFixedSignalHandoff() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:moving","initial_phase":"move","phases":{
                  "move":{"duration":1,"elements":[{"id":"body","plane":{"width":1,"height":1}}],
                    "transitions":[{"on":"SIGNAL","signal":"land","to":"fixed"}]},
                  "fixed":{"duration":1,"elements":[{"id":"marker","duration":1,
                    "path":{"kind":"LINEAR","space":"LOCAL","from":[0,0,0],"to":[0,0,4]},
                    "plane":{"width":1,"height":1}}]}
                }}
                """);
        var pb = playback(def);
        pb.beginSynced(movingStart(VfxPayloads.Control.worldPosition(1, 100, new Vec3(1, 10, 3))), 100);
        var target = new Vec3(4, 2, 7);
        pb.acceptSyncedInput(VfxPayloads.Control.signal(1, 101, "land", target, new Vec3(1, 0, 0)));
        pb.advanceSynced(102);
        assertWorldMarker(pb, 0.5F, 4.1, 7);
        pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 102, new Vec3(8, 14, 13)));
        pb.advanceSynced(102);
        assertEquals(target, pb.worldAnchorPosition());
        assertWorldMarker(pb, 0, 4, 7);
        assertWorldMarker(pb, 0.5F, 4.1, 7);
        assertWorldMarker(pb, 1, 4.2, 7);
    }

    @Test
    void liveAndLateBeamUseTheSameMuzzleAndLengthParameter() {
        var def = beamDefinition();
        var muzzle = new Vec3(3, 5, 7);
        var aim = new Vec3(1, 0, 0);
        var pose = VfxPayloads.Control.anchorPose(1, 102, muzzle, aim, "rayLength", 8);
        var live = beam(def);
        live.beginSynced(start(List.of()), 100);
        live.acceptSyncedInput(pose);
        live.advanceSynced(102);
        live.acceptSyncedInput(VfxPayloads.Control.anchorPose(1, 101, Vec3.ZERO, aim, "rayLength", 1));
        live.advanceSynced(103);

        var late = beam(def);
        late.beginSynced(new VfxPayloads.Start(1, Identifier.parse("test:sync"), "", false, 100, 340,
                VfxPayloads.ANCHOR_ENTITY_EYES, 12, 0, 0, 0, 0, 0, Map.of(), List.of(), 2, false, pose), 103);
        assertEquals(muzzle, live.worldAnchorPosition());
        assertEquals(muzzle, late.worldAnchorPosition());
        assertEquals(8, live.paramValue("rayLength"));
        assertEquals(8, late.paramValue("rayLength"));

        live.acceptSyncedInput(VfxPayloads.Control.anchorPose(1, 104, muzzle, aim, "rayLength", 0));
        live.advanceSynced(104);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        assertEquals(0, live.extract(camera, 1).count());
    }

    @Test
    void beamAppliesPoseOnTheCurrentTickThenResumesEyeFollowingWithTheAuthoredOffset() {
        var def = beamDefinition();
        var live = beam(def);
        live.syncAnchor(null, 2);
        live.beginSynced(beamStart(100, VfxPayloads.Control.setParam(1, 100, "rayLength", 6)), 100);
        live.syncEntityPose(new Vec3(1, 2, 3), 0, 0);
        assertEquals(new Vec3(1, 2, 5), live.worldAnchorPosition());

        live.advanceSynced(102);
        double time = live.effectTime();
        var muzzle = new Vec3(5, 6, 7);
        live.acceptSyncedInput(VfxPayloads.Control.anchorPose(1, 102, muzzle, new Vec3(1, 0, 0), "rayLength", 4));
        assertEquals(time, live.effectTime());
        assertEquals(muzzle, live.worldAnchorPosition());
        assertEquals(4, live.paramValue("rayLength"));
        live.syncEntityPose(Vec3.ZERO, 90, 0);
        assertEquals(muzzle, live.worldAnchorPosition());
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var lockedFrame = live.extract(camera, 0.3F);
        assertEquals(9.0, vertexBounds(lockedFrame.capsuleBatch(true)).maxX(), 1e-5);

        var freeAim = VfxPayloads.Control.setParam(1, 103, "rayLength", 0);
        live.acceptSyncedInput(freeAim);
        live.advanceSynced(103);
        live.syncEntityPose(new Vec3(1, 2, 3), -90, 0);
        assertEquals(3, live.worldAnchorPosition().x, 1e-6);
        assertEquals(3, live.worldAnchorPosition().z, 1e-6);
        assertEquals(0, live.extract(camera, 1).count());

        var late = beam(def);
        late.syncAnchor(null, 2);
        late.beginSynced(beamStart(100, freeAim), 105);
        late.syncEntityPose(new Vec3(1, 2, 3), -90, 0);
        assertEquals(live.worldAnchorPosition(), late.worldAnchorPosition());
        assertEquals(0, late.extract(camera, 1).count());
    }

    private static VfxPayloads.Start beamStart(long startTick, VfxPayloads.Control state) {
        return new VfxPayloads.Start(1, Identifier.parse("test:sync"), "", false, startTick, 340,
                VfxPayloads.ANCHOR_ENTITY_EYES, 12, 0, 0, 0, 0, 0, Map.of(), List.of(), 2, false, state);
    }

    private static SkillDefinition beamDefinition() {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync",
                 "params":{"rayLength":{"default":0,"min":0,"max":20}},
                 "materials":{"glow":{"blend":"ADDITIVE"}},
                 "phases":{"ray":{"duration":5,"elements":[
                   {"id":"ray","duration":5,"material":"glow","scale":[1,{"param":"rayLength"},1],"beam":{"width":0.2,"length":1}}
                 ]}}}
                """);
    }

    private static VfxPlayback beam(SkillDefinition def) {
        return new VfxPlayback(1, Identifier.parse(def.id()), def, null, false, 12, true, Vec3.ZERO,
                VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
    }

    private static SkillDefinition definition() {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","initial_phase":"travel","phases":{
                  "travel":{"duration":0.6,"elements":[{"id":"head","duration":0.6,"billboard":{"width":1,"height":1}}],
                            "transitions":[{"on":"SIGNAL","signal":"hit","to":"impact","anchor":"head"},
                                           {"on":"COMPLETE","to":"miss"}]},
                  "impact":{"duration":1,"elements":[{"id":"flash","duration":1,"billboard":{"width":1,"height":1}}]},
                  "miss":{"duration":0.1,"elements":[{"id":"fade","duration":0.1,"billboard":{"width":1,"height":1}}]}
                }}
                """);
    }

    @Test
    void liveAndLateClientsReplayTheSameTimedHitAfterTheEffectCompleted() {
        var definition = definition();
        var hit = VfxPayloads.Control.signal(1, 105, "hit", new Vec3(8, 9, 10));
        var live = playback(definition);
        live.beginSynced(start(List.of()), 100);
        live.advanceSynced(116);
        assertEquals("miss", live.currentPhase());
        assertFalse(live.isRenderable());
        live.acceptSyncedInput(hit);
        live.advanceSynced(116);

        var late = playback(definition);
        late.beginSynced(start(List.of(hit)), 116);
        assertEquals("impact", live.currentPhase());
        assertEquals("impact", late.currentPhase());
        assertTrue(live.isRenderable());
        assertEquals(0.55, live.phaseTime(), 1e-9);
        assertEquals(live.phaseTime(), late.phaseTime(), 1e-9);
        assertEquals(hit.targetPoint(), live.worldAnchorPosition());
        assertEquals(hit.targetPoint(), late.worldAnchorPosition());
    }

    @Test
    void workbenchOffsetIsAppliedOnceAtAnAuthoredHandoff() {
        var local = playback(definition());
        local.setPositionOffset(1, 2, 3);
        local.tick(null);
        assertTrue(local.signal("hit"));
        assertEquals(new Vec3(-1, 2, 3), local.worldAnchorPosition());

        var facingEast = new VfxPlayback(2, Identifier.parse("test:sync"), definition(), null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(-90, 0), Map.of());
        facingEast.setPositionOffset(1, 2, 3);
        facingEast.tick(null);
        assertEquals(3.0, facingEast.worldAnchorPosition().x, 1e-6);
        assertEquals(2.0, facingEast.worldAnchorPosition().y, 1e-6);
        assertEquals(1.0, facingEast.worldAnchorPosition().z, 1e-6);
    }

    @Test
    void entityHandoffReplaysTheCapturedWorldDirection() {
        var space = new VfxPlayback.DynamicSpace(Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), 42, false);
        var session = SkillSession.create(definition(), space);
        session.start();
        session.scheduleSignal(0.25, new SignalPayload("hit", Map.of(),
                new dev.runrender.model.Vec3(8, 9, 10), new dev.runrender.model.Vec3(1, 0, 0)));
        session.tick(0.35);
        assertArrayEquals(new double[]{1, 0, 0}, forward(space), 1e-9);
        session.seekTo(0.20, VfxPlayback.TICK_SECONDS);
        assertArrayEquals(new double[]{0, 0, 1}, forward(space), 1e-9);
        session.seekTo(0.35, VfxPlayback.TICK_SECONDS);
        assertArrayEquals(new double[]{1, 0, 0}, forward(space), 1e-9);
    }

    @Test
    void startHistoryAcceptsOnlyTimedChangesForTheSameInstance() {
        assertThrows(IllegalArgumentException.class, () -> start(List.of(VfxPayloads.Control.stop(1))));
        assertThrows(IllegalArgumentException.class,
                () -> start(List.of(VfxPayloads.Control.setParam(2, 100, "power", 1))));
    }

    @Test
    void plasmaBeamKeepsLiveLookDirectionAndLocalSparkVelocityAcrossSyncedLengthUpdates() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:skill/plasma_beam",
                  "initial_phase": "beam",
                  "params": {
                    "beamLength": { "default": 24.0, "min": 0.5, "max": 48.0 }
                  },
                  "phases": {
                    "beam": {
                      "duration": 1.20,
                      "elements": [
                        {
                          "id": "outer_halo",
                          "duration": 1.20,
                          "path": { "kind": "POINT", "space": "LOCAL", "offset": [0, -0.16, 0] },
                          "orientationSpace": "LOCAL",
                          "scale": [1.0, { "param": "beamLength" }, 1.0],
                          "material": { "color": [0.46, 0.16, 1.0, 0.62], "blend": "ADDITIVE" },
                          "beam": { "width": 0.62, "length": 1.0 }
                        },
                        {
                          "id": "beam_sparks",
                          "duration": 1.15,
                          "path": { "kind": "POINT", "space": "LOCAL", "offset": [0, -0.16, 0] },
                          "material": { "color": [0.75, 0.92, 1.0, 1.0], "blend": "ADDITIVE" },
                          "emit": {
                            "burst": 6,
                            "rate": 24,
                            "motion": { "shape": "RING", "spread": [0.22, 0.22, 0.10], "vel": [0, 0, 14.0], "velJitter": [0.5, 0.5, 1.0], "drag": 1.2, "seed": 911 },
                            "particle": { "capacity": 32, "lifetime": 0.45, "space": "LOCAL" }
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition beamDef = VdfJsonReader.load(json);

        Vec3 eyeOrigin = new Vec3(10.0, 65.0, 20.0);
        VfxPlayback.Placement initialSouth = VfxPlayback.Placement.fromYawPitch(0.0f, 0.0f);
        var playback = new VfxPlayback(
                1L,
                Identifier.parse("runrender:skill/plasma_beam"),
                beamDef,
                null,
                false,
                42,
                true,
                eyeOrigin,
                initialSouth,
                Map.of("beamLength", 24.0)
        );
        var start = new VfxPayloads.Start(
                1L,
                Identifier.parse("runrender:skill/plasma_beam"),
                "",
                false,
                100L,
                136L,
                VfxPayloads.ANCHOR_ENTITY_EYES,
                42,
                eyeOrigin.x,
                eyeOrigin.y,
                eyeOrigin.z,
                0.0f,
                0.0f,
                Map.of("beamLength", 24.0),
                List.of(),
                0.85,
                false
        );
        playback.syncAnchor(null, 0.85);
        playback.beginSynced(start, 100L);

        // Rotate caster to look East (+X) and Up (+Y) while firing, then receive a late SET_PARAM beamLength update.
        playback.syncEntityPose(eyeOrigin, -90.0f, -25.0f);
        playback.advanceSynced(105L);
        playback.acceptSyncedInput(VfxPayloads.Control.setParam(1L, 105L, "beamLength", 8.5));
        playback.advanceSynced(106L);

        Vec3 turnedLook = VfxPlayback.Placement.fromYawPitch(-90.0f, -25.0f).forward();
        Vec3 expectedAnchor = eyeOrigin.add(turnedLook.scale(0.85));
        Vec3 actualAnchor = playback.worldAnchorPosition();
        assertEquals(expectedAnchor.x, actualAnchor.x, 1e-6);
        assertEquals(expectedAnchor.y, actualAnchor.y, 1e-6);
        assertEquals(expectedAnchor.z, actualAnchor.z, 1e-6);

        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (float fraction : new float[]{0.0F, 0.5F, 1.0F}) {
            VfxGeometry extracted = playback.extract(camera, fraction);
            assertTrue(extracted.beamQuads > 0, "Expected beam capsule geometry");
            Bounds bounds = vertexBounds(extracted.capsuleBatch(true));
            assertTrue(bounds.maxX > eyeOrigin.x + 7.5,
                    "Expected beam to extend East (+X) at fraction=" + fraction + ", maxX=" + bounds.maxX);
            assertTrue(bounds.maxY > eyeOrigin.y + 3.0,
                    "Expected beam to aim Up (+Y) at fraction=" + fraction + ", maxY=" + bounds.maxY);
            assertTrue(Math.abs(bounds.avgZ - eyeOrigin.z) < 0.8,
                    "Beam must not snap back to initial South (+Z) direction, avgZ=" + bounds.avgZ);
        }

        // Verify beam_sparks also travel East/Up along the beam instead of locked world +Z (South).
        var simSpace = new VfxPlayback.DynamicSpace(eyeOrigin, VfxPlayback.Placement.fromYawPitch(-90.0f, -25.0f), 42, true);
        var session = SkillSession.create(beamDef, simSpace);
        session.start();
        for (int t = 0; t < 5; t++) session.tick(VfxPlayback.TICK_SECONDS);
        ParticleBuffer particles = session.currentSnapshot().particles();
        assertTrue(particles.count() > 0, "Expected emitted beam_sparks particles");
        double meanDx = 0.0, meanDy = 0.0, meanDz = 0.0;
        for (int i = 0; i < particles.count(); i++) {
            meanDx += particles.x(i) - eyeOrigin.x;
            meanDy += particles.y(i) - eyeOrigin.y;
            meanDz += particles.z(i) - eyeOrigin.z;
        }
        meanDx /= particles.count();
        meanDy /= particles.count();
        meanDz /= particles.count();
        assertTrue(meanDx > 1.0, "Expected beam sparks to travel East (+X), meanDx=" + meanDx);
        assertTrue(meanDy > 0.35, "Expected beam sparks to travel Up (+Y), meanDy=" + meanDy);
        assertTrue(Math.abs(meanDz) < 0.5, "Expected beam sparks not to drift South (+Z), meanDz=" + meanDz);
    }

    private record Bounds(double maxX, double maxY, double avgX, double avgZ) {}

    private static Bounds vertexBounds(VfxGeometry.QuadBatch batch) {
        double[] stats = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, 0.0, 0.0};
        batch.render(new PoseStack().last(), new VertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) {
                stats[0] = Math.max(stats[0], x);
                stats[1] = Math.max(stats[1], y);
                stats[2] += x;
                stats[3] += z;
                stats[4] += 1.0;
                return this;
            }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setColor(int color) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        assertTrue(stats[4] > 0, "Expected non-empty beam batch vertices");
        return new Bounds(stats[0], stats[1], stats[2] / stats[4], stats[3] / stats[4]);
    }

    private static double[] forward(VfxPlayback.DynamicSpace space) {
        double[] direction = {0, 0, 1};
        space.resolveVector(CoordSpace.LOCAL, direction, 0);
        return direction;
    }

    private static VfxPlayback playback(SkillDefinition definition) {
        return new VfxPlayback(1, Identifier.parse("test:sync"), definition, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
    }

    private static VfxPayloads.Start start(List<VfxPayloads.Control> history) {
        return new VfxPayloads.Start(1, Identifier.parse("test:sync"), "", false, 100, 340,
                VfxPayloads.ANCHOR_WORLD, -1, 0, 0, 0, 0, 0, Map.of(), history);
    }

    @Test
    void subTickEntityPoseCorrectionTracksSmoothCameraTurnBetweenTicks() {
        SkillDefinition beamDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:subtick_follow",
                  "phases": {
                    "beam": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "forward_mesh",
                          "duration": 1.0,
                          "path": { "kind": "POINT", "space": "LOCAL", "offset": [0, 0, 2.0] },
                          "orientationSpace": "LOCAL",
                          "radial": { "diameter": 0.5, "innerDiameter": 0.0, "facing": "ELEMENT" }
                        }
                      ]
                    }
                  }
                }
                """);
        var space = new VfxPlayback.DynamicSpace(Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0.0f, 0.0f), 99, true);
        var session = SkillSession.create(beamDef, space);
        session.start();
        space.shiftTickAnchor();
        session.tick(VfxPlayback.TICK_SECONDS);

        var snap = dev.runrender.presentation.RenderSnapshot.createDefault();
        session.sample(0.5, snap);
        assertEquals(2.0, snap.elements().z(0), 1e-6);

        // Simulate smooth mid-tick camera turn (-90 yaw -> +X forward) and entity step (+1 X):
        // element at local [0, 0, 2] must smoothly track to (1 + 2 = 3, 0, 0) and rotate forward to +X.
        space.applyLiveEntityPoseToSnapshot(snap, 0.5, 1.0, 0.0, 0.0, -90.0f, 0.0f);
        assertEquals(3.0, snap.elements().x(0), 1e-6);
        assertEquals(0.0, snap.elements().y(0), 1e-6);
        assertEquals(0.0, snap.elements().z(0), 1e-6);
        assertEquals(1.0, snap.elements().basisAt(0, 6), 1e-6);
        assertEquals(0.0, snap.elements().basisAt(0, 8), 1e-6);
    }

    @Test
    void sixtyFpsSubtickKeyframesTrackCurvedMotionWithout20HzChordJitter() {
        assertTrue(VfxPlayback.MIN_VFX_FPS >= 120);
        assertTrue(VfxPlayback.SUBSTEPS_PER_TICK >= 6);

        // Orbit radius = 1.0 at angular speed 20 rad/s (1.0 rad per 20Hz game tick):
        // a pure 20Hz keyframe would cut across the secant chord to radius ~0.878 at midpoint,
        // while 120Hz sub-tick keyframes evaluate directly at 1/6-tick (1/120s) slices and interpolate smoothly up to display FPS.
        SkillDefinition orbitDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:orbit_60fps",
                  "phases": {
                    "spin": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "orb",
                        "duration": 1.0,
                        "path": {
                          "kind": "HELIX",
                          "space": "LOCAL",
                          "center": [0.0, 0.0, 0.0],
                          "axis": "Y",
                          "startRadius": 1.0,
                          "endRadius": 1.0,
                          "height": 0.0,
                          "turns": 3.183098861837907
                        },
                        "plane": { "width": 0.4, "height": 0.4 }
                      }]
                    }
                  }
                }
                """);
        var playback = new VfxPlayback(4L, Identifier.parse("test:orbit_60fps"), orbitDef,
                null, false, -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(playback.tick(null));

        var cam = new CameraRenderState();
        cam.pos = new Vec3(0.0, 3.0, 0.0);
        cam.orientation = new Quaternionf();

        VfxGeometry f1 = playback.extract(cam, 1.0F / 3.0F);
        Bounds b1 = vertexBounds(f1.batch(null, false));
        double r1 = Math.hypot(b1.avgX, b1.avgZ);
        assertTrue(f1.planeQuads > 0);
        assertEquals(Math.cos(1.0 / 3.0), b1.avgX, 1e-4);
        assertEquals(Math.sin(1.0 / 3.0), b1.avgZ, 1e-4);
        assertTrue(r1 > 0.999, "Expected 60Hz orbital keyframe on unit circle at fraction=1/3, radius=" + r1);

        VfxGeometry f2 = playback.extract(cam, 2.0F / 3.0F);
        Bounds b2 = vertexBounds(f2.batch(null, false));
        double r2 = Math.hypot(b2.avgX, b2.avgZ);
        assertEquals(Math.cos(2.0 / 3.0), b2.avgX, 1e-4);
        assertEquals(Math.sin(2.0 / 3.0), b2.avgZ, 1e-4);
        assertTrue(r2 > 0.999, "Expected 120Hz orbital keyframe on unit circle at fraction=2/3, radius=" + r2);

        // High-FPS interpolation (e.g. 1200 FPS = 60 render frames per tick, 10 steps per 120Hz substep) stays smooth and tight to the circle.
        double prevAngle = 0.0;
        for (int frame = 1; frame <= 5; frame++) {
            VfxGeometry highFps = playback.extract(cam, frame / 60.0F);
            Bounds bh = vertexBounds(highFps.batch(null, false));
            double angle = Math.atan2(bh.avgZ, bh.avgX);
            assertTrue(angle > prevAngle, "Expected monotonic high-FPS angular interpolation at frame=" + frame);
            assertTrue(Math.hypot(bh.avgX, bh.avgZ) > 0.996,
                    "Expected minimal chord sag inside 120Hz substep at frame=" + frame);
            prevAngle = angle;
        }
    }

    @Test
    void advanceSyncedCapsLargeTickGapsAndMatchesContinuousStepping() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","phases":{"flight":{"duration":2.0,"elements":[{
                 "id":"body","duration":2.0,"path":{"kind":"LINEAR","space":"LOCAL","from":[0,0,0],"to":[0,0,4]},
                 "plane":{"width":1,"height":1}}]}}}
                """);
        var stepped = playback(def);
        var jumped = playback(def);
        stepped.beginSynced(start(List.of()), 100);
        jumped.beginSynced(start(List.of()), 100);

        for (long t = 101; t <= 120; t++) {
            stepped.advanceSynced(t);
        }
        // A one-second gap still converges in a single bounded call.
        jumped.advanceSynced(120);

        var cam = new CameraRenderState();
        cam.pos = Vec3.ZERO;
        cam.orientation = new Quaternionf();
        assertEquals(stepped.effectTime(), jumped.effectTime(), 1e-8);
        assertEquals(
                vertexBounds(stepped.extract(cam, 0.0F).batch(null, false)).avgZ(),
                vertexBounds(jumped.extract(cam, 0.0F).batch(null, false)).avgZ(),
                1e-6);
    }

    private static SkillDefinition longFlight() {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","params":{"power":{"default":1,"min":0,"max":8}},
                 "phases":{"flight":{"duration":20,"elements":[{"id":"body","duration":20,
                 "path":{"kind":"LINEAR","space":"LOCAL","from":[0,0,0],"to":[0,0,40]},
                 "scale":[{"param":"power"},1,1],"plane":{"width":1,"height":1}}]}}}
                """);
    }

    @Test
    void futureStartWaitsForItsTickAndRefreshesTheInitialAnchor() {
        var live = beam(longFlight());
        live.beginSynced(beamStart(100, null), 97);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (long now = 97; now < 100; now++) {
            live.advanceSynced(now);
            assertEquals(0, live.extract(camera, .75F).count());
            assertFalse(live.isRenderable());
            assertEquals(0, live.effectTime());
        }
        live.syncEntityPose(new Vec3(0, 0, 7), 0, 0);
        live.advanceSynced(100);
        assertTrue(live.isRenderable());
        assertEquals(0, live.effectTime());
        for (float fraction : new float[]{0, .5F, 1}) {
            assertEquals(7, vertexBounds(live.extract(camera, fraction).batch(null, false)).avgZ(), 1e-6);
        }
        live.advanceSynced(101);
        assertEquals(.05, live.effectTime(), 1e-8);
    }

    @Test
    void startCueIsOneShotAcrossFutureStartsReplaysAndReplacementSnapshots() {
        ClientCameraShake.reset();
        try {
            var initial = burstPlayback(97, null);
            initial.playStartCueIfDue(97, Vec3.ZERO);
            assertEquals(0, ClientCameraShake.trauma());
            var active = burstPlayback(99, initial);
            initial.stop();
            active.syncEntityPose(new Vec3(80, 0, 0), 0, 0);
            active.advanceSynced(100);
            active.playStartCueIfDue(100, Vec3.ZERO);
            // The source is the original packet position, half the shake range away.
            assertEquals(.55F / 4, ClientCameraShake.trauma(), 1e-6);
            active.acceptSyncedInput(VfxPayloads.Control.setParam(1, 100, "power", 3));
            active.advanceSynced(101);
            active.playStartCueIfDue(101, Vec3.ZERO);
            var replacement = burstPlayback(102, active);
            replacement.playStartCueIfDue(102, Vec3.ZERO);
            assertEquals(.55F / 4, ClientCameraShake.trauma(), 1e-6);
        } finally {
            ClientCameraShake.reset();
        }
    }

    @Test
    void startCueHonorsGracePeriodAndDropsCancelledOrMissedCues() {
        ClientCameraShake.reset();
        try {
            var stopped = burstPlayback(99, null);
            stopped.stop();
            stopped.playStartCueIfDue(100, Vec3.ZERO);
            var absent = burstPlayback(100, null);
            absent.playStartCueIfDue(100, null);
            absent.playStartCueIfDue(101, Vec3.ZERO);
            var stale = burstPlayback(99, null);
            stale.advanceSynced(105);
            stale.playStartCueIfDue(105, Vec3.ZERO);
            stale.playStartCueIfDue(104, Vec3.ZERO);
            assertEquals(0, ClientCameraShake.trauma());
            var late = burstPlayback(104, null);
            late.playStartCueIfDue(104, Vec3.ZERO);
            assertEquals(.55F / 4, ClientCameraShake.trauma(), 1e-6);
        } finally {
            ClientCameraShake.reset();
        }
    }

    private static VfxPlayback burstPlayback(long now, VfxPlayback previous) {
        var asset = Identifier.parse("test:burst");
        var pb = new VfxPlayback(1, asset, longFlight(), null, false, 12, true, new Vec3(14, 0, 0),
                VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        pb.beginSynced(new VfxPayloads.Start(1, asset, "", false, 100, 340,
                VfxPayloads.ANCHOR_ENTITY_EYES, 12, 14, 0, 0, 0, 0, Map.of(), List.of()), now, previous);
        return pb;
    }

    @Test
    void ignoredParameterDoesNotRestartAnOldSyncedEffect() {
        var live = playback(longFlight());
        live.beginSynced(start(List.of()), 100);
        for (long t = 101; t <= 300; t++) live.advanceSynced(t);
        int before = live.sessionTickCount();
        live.acceptSyncedInput(VfxPayloads.Control.setParam(1, 299, "diameter", 4));
        live.acceptSyncedInput(VfxPayloads.Control.setParam(1, 300, "radius", 2));
        live.advanceSynced(301);
        assertEquals(10.05, live.effectTime(), 1e-8);
        assertEquals(VfxPlayback.SUBSTEPS_PER_TICK, live.sessionTickCount() - before);
        assertTrue(live.isRenderable());
        assertEquals(1, live.paramValue("power"));
    }

    @Test
    void longReplayYieldsWithoutShowingStaleFramesAndKeepsControlsInOrder() {
        var def = longFlight();
        var past = VfxPayloads.Control.setParam(1, 112, "power", 2.0);
        var future = VfxPayloads.Control.setParam(1, 152, "power", 4.0);
        var reference = playback(def);
        reference.beginSynced(start(List.of(past, future)), 100);
        var late = playback(def);
        late.beginSynced(start(List.of()), 300);
        assertEquals(20 * VfxPlayback.SUBSTEPS_PER_TICK, late.sessionTickCount());
        assertEquals(1.0, late.effectTime(), 1e-8);
        assertFalse(late.isRenderable());
        late.advanceSynced(300); // Start packet and tick in the same frame.
        assertEquals(1.0, late.effectTime(), 1e-8);
        late.advanceSynced(301);
        assertEquals(2.0, late.effectTime(), 1e-8);

        // A control inside the reconstructed prefix requires a rewind, but one ahead of
        // the cursor only needs scheduling. Neither may force a full 10s seek in one update.
        late.acceptSyncedInput(past);
        late.advanceSynced(302);
        assertEquals(1.0, late.effectTime(), 1e-8);
        assertEquals(2.0, late.paramValue("power"));
        late.acceptSyncedInput(future);
        for (long t = 303; t <= 312; t++) {
            int before = late.sessionTickCount();
            late.advanceSynced(t);
            assertTrue(late.sessionTickCount() - before <= 20 * VfxPlayback.SUBSTEPS_PER_TICK);
            assertEquals(t >= 304 ? 4.0 : 2.0, late.paramValue("power"));
            assertEquals(t == 312, late.isRenderable());
        }
        // A further forward gap on an old effect must resume, never start a new replay.
        int before = late.sessionTickCount();
        late.advanceSynced(317);
        assertTrue(late.isRenderable());
        assertEquals(5 * VfxPlayback.SUBSTEPS_PER_TICK, late.sessionTickCount() - before);
        for (long t = 101; t <= 317; t++) reference.advanceSynced(t);
        assertEquals(reference.effectTime(), late.effectTime(), 1e-8);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (float fraction : new float[]{0.0F, 0.5F, 1.0F}) {
            var expected = vertexBounds(reference.extract(camera, fraction).batch(null, false));
            var actual = vertexBounds(late.extract(camera, fraction).batch(null, false));
            assertEquals(expected.avgZ(), actual.avgZ(), 1e-6);
            assertEquals(expected.maxX(), actual.maxX(), 1e-6);
        }
    }

    @Test
    void heldFinalPoseCanStillSkipAnIdleInterval() {
        var def = definition();
        var hold = new VfxPlayback(1, Identifier.parse(def.id()), def, "travel", false,
                -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        hold.beginSynced(new VfxPayloads.Start(1, Identifier.parse(def.id()), "travel", false,
                100, 340, VfxPayloads.ANCHOR_WORLD, -1, 0, 0, 0, 0, 0, Map.of(), List.of(), 0, true), 300);
        assertTrue(hold.isRenderable());
        assertEquals(0.6, hold.phaseTime(), 1e-8);
        assertEquals(10.0, hold.effectTime(), 1e-8);
        assertTrue(hold.sessionTickCount() <= 20 * VfxPlayback.SUBSTEPS_PER_TICK);
    }

    @Test
    void timedMotionChangesUseStageClockForLiveDelayedAndLatePlaybacks() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","initial_phase":"idle",
                 "params":{"radius":{"default":1,"min":0,"max":8}},
                 "phases":{
                   "idle":{"duration":2,"elements":[{"id":"base","duration":2,"plane":{"width":1,"height":1}}],
                     "transitions":[{"on":"SIGNAL","signal":"go","to":"spin"}]},
                   "spin":{"duration":3,"elements":[{"id":"marker","duration":3,"plane":{"width":1,"height":1}}]}
                }}
                """);
        var center = new Vec3(5, 64, 2);
        var orbit = new VfxPayloads.OrbitMotion(3, 3, 360, 0, 1, 2);
        var param = VfxPayloads.Control.setParam(1, 105, "radius", 3);
        var signal = VfxPayloads.Control.signal(1, 105, "go", new Vec3(5, 65, 5), new Vec3(-1, 0, 0));
        var spin = VfxPayloads.Control.motion(1, 105, center, null, new VfxPayloads.Motion(105, -1, orbit));
        var inputs = List.of(param, signal, spin);
        // A fresh sibling starts at stage time zero with an untargeted signal, not another MOTION.
        var siblingStart = new VfxPayloads.Start(1, Identifier.parse(def.id()), "", false, 105, 180,
                VfxPayloads.ANCHOR_WORLD, -1, 5, 64, 2, 0, 0, Map.of("radius", 3.0),
                List.of(VfxPayloads.Control.signal(1, 105, "go", null)), 0, false, null, 0, 0, orbit);
        var sibling = playback(def);
        sibling.configureOrbit(orbit, center);
        sibling.beginSynced(wire(VfxPayloads.Start.STREAM_CODEC, siblingStart), 110);
        assertEquals("spin", sibling.currentPhase());
        assertWorldMarker(sibling, 1, 2, 2);
        for (boolean moving : new boolean[]{false, true}) {
            var pose = moving ? VfxPayloads.Control.worldPosition(1, 100, new Vec3(1, 10, 3)) : null;
            var live = playback(def);
            var delayed = playback(def);
            var late = playback(def);
            live.beginSynced(moving ? movingStart(pose) : start(List.of()), 104);
            delayed.beginSynced(moving ? movingStart(pose) : start(List.of()), 108);
            for (var input : inputs) {
                live.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, input));
                delayed.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, input));
            }
            live.advanceSynced(105);
            assertEquals("spin", live.currentPhase());
            assertEquals(0.25, live.effectTime(), 1e-9);
            assertWorldMarker(live, 1, 5, 5);
            live.acceptSyncedInput(VfxPayloads.Control.worldPosition(1, 104, new Vec3(100, 10, 100)));
            var start = new VfxPayloads.Start(1, Identifier.parse(def.id()), "", false, 100, 180,
                    VfxPayloads.ANCHOR_WORLD, -1, 0, 0, 0, 0, 0, Map.of(), inputs, 0, false, pose);
            late.beginSynced(wire(VfxPayloads.Start.STREAM_CODEC, start), 110);
            for (var pb : List.of(live, delayed, late)) {
                pb.advanceSynced(110);
                assertEquals("spin", pb.currentPhase());
                assertEquals(3, pb.paramValue("radius"));
                assertEquals(0.25, pb.phaseTime(), 1e-9);
                assertEquals(65, pb.worldAnchorPosition().y, 1e-9);
                assertWorldMarker(pb, 1, 2, 2);
                pb.advanceSynced(115);
                assertWorldMarker(pb, 1, 5, -1);
                pb.seekTo(0);
                assertEquals("idle", pb.currentPhase());
                assertEquals(moving ? pose.targetPoint() : Vec3.ZERO, pb.worldAnchorPosition());
                pb.seekTo(0.5);
                assertWorldMarker(pb, 1, 2, 2);
            }
        }
    }

    @Test
    void sameClockMotionDoesNotHideLongLivedEffectsOrRestartTheirParticles() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:sync","params":{"radius":{"default":1,"min":0,"max":8}},
                 "phases":{"live":{"duration":20,"elements":[
                  {"id":"marker","duration":20,"plane":{"width":1,"height":1}},
                  {"id":"dust","duration":20,"material":{"texture":"test:dust.png","blend":"ALPHA"},
                   "emit":{"burst":2,"particle":{"capacity":8,"lifetime":10,"space":"WORLD"}}}
                 ]}}}
                """);
        var pb = playback(def);
        pb.beginSynced(new VfxPayloads.Start(1, Identifier.parse(def.id()), "", false, 100, 600,
                VfxPayloads.ANCHOR_WORLD, -1, 0, 0, 0, 0, 0, Map.of(), List.of()), 100);
        for (int i = 101; i <= 180; i++) pb.advanceSynced(i);
        int before = pb.sessionTickCount();
        var orbit = new VfxPayloads.OrbitMotion(3, 3, 360, 0, 0, 12);
        var spin = VfxPayloads.Control.motion(1, 180, new Vec3(5, 64, 2), null, new VfxPayloads.Motion(180, 42, orbit));
        pb.acceptSyncedInput(VfxPayloads.Control.setParam(1, 180, "radius", 3));
        pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, spin));
        pb.advanceSynced(180);
        assertTrue(pb.isRenderable());
        assertTrue(pb.isEntityAnchored());
        assertEquals(before + 1, pb.sessionTickCount());
        assertEquals(3, pb.paramValue("radius"));
        assertEquals(4, pb.effectTime(), 1e-9);
        assertWorldMarker(pb, 1, 5, 5);
        assertEquals(2, pb.geometry().particles);
        var dust = vertexBounds(pb.geometry().batch(Identifier.parse("test:dust.png"), false));
        assertEquals(0, dust.avgX(), 1e-5);
        assertEquals(0, dust.avgZ(), 1e-5);

        // Anchor loss changes the center but must not restart the orbit.
        pb.acceptSyncedInput(VfxPayloads.Control.motion(1, 185, new Vec3(12, 70, 4), null,
                new VfxPayloads.Motion(180, -1, orbit)));
        pb.advanceSynced(185);
        assertFalse(pb.isEntityAnchored());
        assertWorldMarker(pb, 1, 9, 4);
        for (int i = 186; i <= 420; i++) pb.advanceSynced(i);
        var stationary = VfxPayloads.Control.motion(1, 420, new Vec3(7, 69, -2), new Vec3(1, 0, 0),
                new VfxPayloads.Motion(420, -1, null));
        pb.acceptSyncedInput(wire(VfxPayloads.Control.STREAM_CODEC, stationary));
        pb.advanceSynced(420);
        assertTrue(pb.isRenderable());
        assertEquals(16, pb.effectTime(), 1e-8);
        pb.advanceSynced(425);
        assertWorldMarker(pb, 0.5f, 7, -2);
        assertEquals(stationary.targetPoint(), pb.worldAnchorPosition());
    }

    @Test
    void motionPayloadRejectsBrokenClocksAndInvalidAnchorData() {
        var orbit = new VfxPayloads.OrbitMotion(2, 2, 90, 0, 0, 4);
        assertThrows(IllegalArgumentException.class, () -> new VfxPayloads.OrbitMotion(2, 2, Double.NaN, 0, 0, 4));
        assertThrows(IllegalArgumentException.class, () -> new VfxPayloads.Motion(102, 42, null));
        assertThrows(IllegalArgumentException.class, () -> VfxPayloads.Control.motion(1, 102, Vec3.ZERO,
                null, new VfxPayloads.Motion(103, 42, orbit)));
        assertThrows(IllegalArgumentException.class, () -> VfxPayloads.Control.motion(1, 102, Vec3.ZERO,
                Vec3.ZERO, new VfxPayloads.Motion(102, -1, null)));
        assertThrows(IllegalArgumentException.class, () -> start(List.of(VfxPayloads.Control.motion(1, 102,
                Vec3.ZERO, null, new VfxPayloads.Motion(99, -1, orbit)))));
    }

    private static VfxPlayback orbitWithHandoff(List<VfxPayloads.Control> history, long now) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:orbit_handoff","initial_phase":"spin","phases":{
                  "spin":{"duration":2,"elements":[{"id":"orb","duration":2,"plane":{"width":1,"height":1}}],
                    "transitions":[{"on":"SIGNAL","signal":"land","to":"fixed"}]},
                  "fixed":{"duration":2,"elements":[{"id":"marker","duration":2,
                    "path":{"kind":"POINT","space":"LOCAL","offset":[0,0,2]},
                    "plane":{"width":1,"height":1}}]}
                }}
                """);
        var center = new Vec3(10, 64, 10);
        var orbit = new VfxPayloads.OrbitMotion(2, 2, 360, 0, 1.5, 2);
        var start = new VfxPayloads.Start(1, Identifier.parse(def.id()), "", false, 100, 180,
                VfxPayloads.ANCHOR_WORLD, -1, center.x, center.y, center.z, 0, 0,
                Map.of(), history, 0, false, null, 0, 0, orbit);
        var pb = new VfxPlayback(1, start.asset(), def, null, false, -1, false, center,
                VfxPlayback.Placement.horizontal(0), start.params());
        pb.configureOrbit(orbit, center);
        pb.syncAnchor(null, 0);
        pb.beginSynced(start, now);
        return pb;
    }

    private static void assertFixedPose(VfxPlayback pb, VfxPayloads.Control pose) {
        assertEquals("fixed", pb.currentPhase());
        assertEquals(pose.targetPoint(), pb.worldAnchorPosition());
        // Extract a marker two blocks ahead to check the handed-off direction, not just the origin.
        var expected = pose.targetPoint().add(pose.worldForward().scale(2));
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        for (float fraction : new float[]{0, 1 / 6F, 0.5F, 1}) {
            var bounds = vertexBounds(pb.extract(camera, fraction, false).batch(null, false));
            assertEquals(expected.x, bounds.avgX(), 1e-5);
            assertEquals(expected.z, bounds.avgZ(), 1e-5);
        }
    }

    @Test
    void orbitStopsDrivingThePoseWhenASignalMovesToAFixedStage() {
        var pb = orbitWithHandoff(List.of(), 104);
        // At a quarter turn the server hands off the current point and tangent to the new stage.
        var land = VfxPayloads.Control.signal(1, 105, "land", new Vec3(8, 65.5, 10), new Vec3(0, 0, -1));
        pb.acceptSyncedInput(land);
        pb.advanceSynced(105);
        assertEquals(land.targetPoint(), pb.worldAnchorPosition());
        pb.advanceSynced(106);
        assertFixedPose(pb, land);
        assertEquals(0.05, pb.phaseTime(), 1e-9);
    }

    @Test
    void recordedOrbitHandoffSurvivesRewindAndCanBeRedirectedAgain() {
        var land = VfxPayloads.Control.signal(1, 105, "land", new Vec3(8, 65.5, 10), new Vec3(0, 0, -1));
        var late = orbitWithHandoff(List.of(land), 108);
        assertFixedPose(late, land);
        late.seekTo(0);
        assertEquals("spin", late.currentPhase());
        assertEquals(new Vec3(10, 65.5, 12), late.worldAnchorPosition());
        late.seekTo(0.4);
        assertFixedPose(late, land);

        var redirect = new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 106, "", 0.5,
                new Vec3(7, 65.5, 9), new Vec3(1, 0, 0));
        late.acceptSyncedInput(redirect);
        late.advanceSynced(108);
        assertFixedPose(late, redirect);
        assertEquals(0.15, late.phaseTime(), 1e-9);
    }

    @Test
    void orbitAnchoredPlaybackInterpolatesAroundCenterWithoutTickPackets() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:orbit_sync","phases":{"spin":{"duration":2.0,"elements":[{
                 "id":"orb","duration":2.0,"path":{"kind":"POINT","space":"LOCAL","at":[0,0,0]},
                 "plane":{"width":0.5,"height":0.5}}]}}}
                """);
        var orbitConfig = new VfxPayloads.OrbitMotion(2.0, 2.0, 360.0, 0.0, 1.5, 2.0);
        var orbitStart = new VfxPayloads.Start(
                77L, Identifier.parse("test:orbit_sync"), "", false,
                100L, 140L, VfxPayloads.ANCHOR_WORLD, -1,
                10.0, 64.0, 10.0, 0.0F, 0.0F,
                Map.of(), List.of(), 0.0, false, null, 0.0, 0.0, orbitConfig);
        var pb = playback(def);
        pb.configureOrbit(orbitConfig, new Vec3(10.0, 64.0, 10.0));
        pb.beginSynced(orbitStart, 100L);

        var cam = new CameraRenderState();
        cam.pos = Vec3.ZERO;
        cam.orientation = new Quaternionf();

        // Advance 5 ticks = 0.25s = 90 deg at 360 deg/s -> from +Z (+2) to -X (-2) around (10, 64, 10)
        for (long t = 101; t <= 105; t++) {
            pb.advanceSynced(t);
        }
        Bounds bQuarter = vertexBounds(pb.extract(cam, 1.0F).batch(null, false));
        assertEquals(8.0, bQuarter.avgX(), 0.05);
        assertTrue(bQuarter.maxY() >= 65.5 && bQuarter.maxY() <= 65.8, "Expected y near 65.5, maxY=" + bQuarter.maxY());
        assertEquals(10.0, bQuarter.avgZ(), 0.05);

        // Freeze anchor at new center (20, 70, 20) simulating HOLD_LAST_POSITION on anchor loss
        pb.acceptSyncedInput(VfxPayloads.Control.worldPosition(77L, 105L, new Vec3(20.0, 70.0, 20.0)));
        for (long t = 106; t <= 110; t++) {
            pb.advanceSynced(t);
        }
        // After 0.50s (180 deg) from (20, 70, 20), position is at -Z: (20, 71.5, 18)
        Bounds bHalf = vertexBounds(pb.extract(cam, 1.0F).batch(null, false));
        assertEquals(20.0, bHalf.avgX(), 0.05);
        assertTrue(bHalf.maxY() >= 71.5 && bHalf.maxY() <= 71.8, "Expected y near 71.5, maxY=" + bHalf.maxY());
        assertEquals(18.0, bHalf.avgZ(), 0.05);
    }
}
