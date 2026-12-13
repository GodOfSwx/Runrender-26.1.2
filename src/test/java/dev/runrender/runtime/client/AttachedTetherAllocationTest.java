package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.sun.management.ThreadMXBean;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class AttachedTetherAllocationTest {
    // Only ID lookup is needed by the real extractor. No renderer, connection or world tick.
    private static final class Scene extends ClientLevel {
        Entity source, target;
        private Scene() { super(null, null, null, null, 0, 0, null, false, 0, 0); }
        @Override public Entity getEntity(int id) { return id == 1 ? source : id == 2 ? target : null; }
    }

    private final VfxFrameBudget budget = new VfxFrameBudget();
    private final CameraRenderState camera = new CameraRenderState();
    private Scene scene;

    @BeforeEach
    void setup() throws Exception {
        scene = UnsafeAllocator.INSTANCE.newInstance(Scene.class);
        camera.pos = new Vec3(29_000_000.125, 66, -29_000_006.25);
        camera.orientation = new Quaternionf();
        scene.source = new ArmorStand(EntityType.ARMOR_STAND, null);
        scene.target = new ArmorStand(EntityType.ARMOR_STAND, null);
        scene.source.setPos(29_000_001.25, 65.125, -29_000_002.375);
        scene.source.xo = 29_000_000; scene.source.yo = 65; scene.source.zo = -29_000_001;
        scene.target.setPos(29_000_004.5, 66.75, -29_000_000.25);
        scene.target.xo = 29_000_003; scene.target.yo = 65; scene.target.zo = -28_999_998;
    }

    @AfterEach
    void reset() { ClientEntityAttachedVfx.clear(); }

    private void seed(byte style, int a, int b, Vec3 start, Vec3 end) {
        ClientEntityAttachedVfx.clear();
        ClientEntityAttachedVfx.tick(scene);
        ClientEntityAttachedVfx.onDynamicTether(new EnginePayloads.DynamicTetherCue(
                1, a, b, start.x, start.y, start.z, end.x, end.y, end.z, 0xEE123456, 0xFFCCCC22, .1f, .3f, 2, style));
        ClientEntityAttachedVfx.tick(scene);
        ClientEntityAttachedVfx.tick(scene);
    }

    private VfxGeometry frame(float fraction) {
        budget.reset();
        return ClientEntityAttachedVfx.extract(scene, camera, fraction, budget);
    }

    @Test
    void lostEndpointsRetainVanillaInterpolatedPositionsAcrossStyles() {
        Entity a = scene.source, b = scene.target;
        for (byte style : new byte[]{EnginePayloads.TETHER_CHAIN_ENERGY, EnginePayloads.TETHER_LIGHTNING,
                EnginePayloads.TETHER_ARCANE_BIND}) {
            for (float f : new float[]{0, 1f / 3, .875f, 1}) {
                seed(style, 1, 2, Vec3.ZERO, Vec3.ZERO);
                frame(f); // Both live samples must update the world-space fallbacks.
                scene.source = scene.target = null;
                var actual = vertices(frame(f));
                scene.source = a;
                scene.target = b;
                seed(style, -1, -1, a.getPosition(f).add(0, a.getBbHeight() * .62, 0),
                        b.getPosition(f).add(0, b.getBbHeight() * .52, 0));
                assertEquals(vertices(frame(f)), actual);
            }
        }
    }

    @Test
    void movingChainAndCollarExtractWithoutAllocatingAfterWarmup() {
        var meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(meter != null && meter.isThreadAllocatedMemorySupported());
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        seed(EnginePayloads.TETHER_CHAIN_ENERGY, 1, 2, Vec3.ZERO, Vec3.ZERO);
        int expected = frame(.5f).batchVertexCount();
        assertEquals(1048, expected); // 18 spans × (6 + 5) sides plus a 64-quad collar
        for (int i = 0; i < 4096; i++) frame((i & 15) / 16f);
        // One quiet window distinguishes persistent per-frame allocations from one-off JVM initialization.
        long best = Long.MAX_VALUE;
        for (int trial = 0; trial < 3; trial++) {
            int vertices = 0;
            long before = meter.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 256; i++) vertices += frame((i & 15) / 16f).batchVertexCount();
            best = Math.min(best, meter.getCurrentThreadAllocatedBytes() - before);
            assertEquals(256 * expected, vertices);
        }
        assertEquals(0, best, "Steady-state Java bytes for 256 attached chain extractions");
    }

    private record Point(float x, float y, float z, int color) {}

    private static List<Point> vertices(VfxGeometry geometry) {
        var points = new ArrayList<Point>();
        var sink = new VertexConsumer() {
            float x, y, z;
            @Override public VertexConsumer addVertex(float x, float y, float z) {
                this.x = x; this.y = y; this.z = z;
                return this;
            }
            @Override public VertexConsumer setColor(int color) { points.add(new Point(x, y, z, color)); return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { throw new AssertionError(); }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        };
        var pose = new PoseStack().last();
        geometry.batch(null, false).render(pose, sink);
        geometry.batch(null, true).render(pose, sink);
        assertFalse(points.isEmpty());
        return points;
    }
}
