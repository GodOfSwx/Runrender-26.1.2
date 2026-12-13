package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class PlaybackAllocationTest {
    private final VfxFrameBudget budget = new VfxFrameBudget();
    private final VfxGeometry.FrameList visible = new VfxGeometry.FrameList();
    private final Map<Long, VfxPlayback> synced = new LinkedHashMap<>();
    private final Map<Integer, VfxPlayback> local = new LinkedHashMap<>();

    @Test
    void uniformPassUsesOneNodeAndMixedMaterialsRetainOrder() {
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var sink = new VertexCounter();
        var order = new java.util.ArrayList<RenderType>();
        var collector = new SubmitNodeStorage() {
            @Override public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
                order.add(type);
                renderer.render(pose.last(), sink);
            }
        };
        var event = new SubmitCustomGeometryEvent(null, collector, new PoseStack(), List.of());
        for (int i = 0; i < 64; i++) {
            var g = new VfxGeometry(i);
            g.begin(camera, budget);
            g.billboard(g.batch(null), 0, 0, 64 - i, 1, 1, 0, -1);
            visible.add(g);
        }
        visible.submit(event);
        assertEquals(1, order.size());
        assertEquals(256, sink.vertices);
        assertEquals(4 * 64 * 65 / 2, sink.positionSum);
        var first = visible.getFirst();
        first.billboard(first.batch(null, true), 0, 0, 1, 1, 1, 0, -1);
        order.clear();
        sink.vertices = 0;
        visible.submit(event);
        assertEquals(65, order.size());
        assertNotSame(order.get(0), order.get(1));
        assertSame(order.get(0), order.get(2));
        assertEquals(260, sink.vertices);
        visible.clear();
        visible.submit(event);
        assertEquals(65, order.size());
    }

    @Test
    void irisUsesEntityLayoutEvenWhenSubmissionAndDrawingStraddleAShaderToggle() {
        var camera = new CameraRenderState();
        var geometry = new VfxGeometry(1);
        geometry.begin(camera);
        var texture = Identifier.parse("runrender:textures/vfx/tiles_2x2.png");
        var batches = List.of(geometry.batch(null), geometry.batch(null, true), geometry.meshBatch(null, false),
                geometry.meshBatch(texture, true), geometry.meshBatch(texture, false), geometry.capsuleBatch(true));
        for (var batch : batches) geometry.billboard(batch, 0, 0, 5, 1, 1, 0, -1);
        visible.add(geometry);
        var sink = new VertexCounter();
        var draws = new java.util.ArrayList<net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer>();
        var collector = new SubmitNodeStorage() {
            @Override public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
                assertSame(net.minecraft.client.renderer.RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE, type.pipeline());
                draws.add(renderer);
            }
        };
        var pose = new PoseStack();
        try {
            ShaderPackCompat.setTestDetectorOverride(() -> true);
            visible.submit(new SubmitCustomGeometryEvent(null, collector, pose, List.of()));
        } finally {
            ShaderPackCompat.resetForTest();
        }
        assertEquals(batches.size(), draws.size());
        for (var draw : draws) draw.render(pose.last(), sink);
        assertEquals(4 * batches.size(), sink.vertices);
        assertEquals(sink.vertices, sink.uvs);
        assertEquals(sink.vertices, sink.normals);
    }

    @Test
    void playbackAndSubmittedGeometryAllocateZeroBytesAfterWarmup() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:allocation","phases":{"orbit":{"duration":600,"elements":[
                  {"id":"face","duration":600,"path":{"kind":"HELIX","axis":"Y","turns":100,
                   "startRadius":1,"endRadius":1,"height":0},"plane":{"width":1,"height":1}},
                  {"id":"textured","duration":600,"material":{"texture":"runrender:textures/vfx/tiles_2x2.png"},
                   "plane":{"width":1,"height":1}}]}}}
                """);
        var playback = new VfxPlayback(1, Identifier.parse(definition.id()), definition, null, false, -1,
                false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        var camera = new CameraRenderState();
        synced.put(1L, playback);
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var sink = new VertexCounter();
        // Run the submitted renderer with a reusable backend to isolate RunRender's Java allocations.
        var collector = new SubmitNodeStorage() {
            @Override public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
                renderer.render(pose.last(), sink);
            }
        };
        var event = new SubmitCustomGeometryEvent(null, collector, new PoseStack(), List.of());
        for (int i = 0; i < 2500; i++) drawTick(playback, camera, event);
        sink.vertices = 0;
        long before = meter.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 200; i++) drawTick(playback, camera, event);
        long bytes = meter.getCurrentThreadAllocatedBytes() - before;
        assertEquals(200 * VfxPlayback.SUBSTEPS_PER_TICK * 8, sink.vertices);
        assertTrue(Double.isFinite(sink.positionSum));
        assertEquals(0, bytes, "Java bytes allocated by playback, extraction, submission and vertex rendering");
    }

    private void drawTick(VfxPlayback playback, CameraRenderState camera, SubmitCustomGeometryEvent event) {
        playback.tick(null);
        for (int i = 0; i < VfxPlayback.SUBSTEPS_PER_TICK; i++) {
            float fraction = (i + 0.5f) / VfxPlayback.SUBSTEPS_PER_TICK;
            budget.reset();
            visible.clear();
            ClientVfxManager.extractPlaybacks(synced, local, camera, fraction, visible, budget);
            visible.submit(event);
        }
    }

    private static final class VertexCounter implements VertexConsumer {
        int vertices, uvs, normals;
        double positionSum;
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            vertices++;
            positionSum += x + y + z;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setColor(int color) { return this; }
        @Override public VertexConsumer setUv(float u, float v) { uvs++; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { normals++; return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
