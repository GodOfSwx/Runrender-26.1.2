package dev.runrender.runtime.client;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.server.ServerSessionStore;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CameraShakeAndTelegraphTest {
    @Test
    void cameraShakeAttenuatesWithDistanceFreezesOnPauseAndIsZeroAlloc() {
        ClientCameraShake.reset();
        try {
            ClientCameraShake.onVfxCue(
                    Identifier.parse("runrender:explosion_burst"),
                    0.0, 64.0, 0.0,
                    0.0, 64.0, 0.0);
            float near = ClientCameraShake.trauma();
            assertTrue(near > 0.4F);

            ClientCameraShake.reset();
            ClientCameraShake.onVfxCue(
                    Identifier.parse("runrender:explosion_burst"),
                    14.0, 64.0, 0.0,
                    0.0, 64.0, 0.0);
            float halfRange = ClientCameraShake.trauma();
            assertTrue(halfRange > 0.05F && halfRange < near * 0.5F);

            ClientCameraShake.step(0.016F);
            float activeYaw = ClientCameraShake.yawOffset();
            assertNotEquals(0.0F, activeYaw);

            // Pausing freezes trauma decay.
            float frozenBefore = ClientCameraShake.trauma();
            ClientCameraShake.stepFrame(1_000_000L, false);
            ClientCameraShake.stepFrame(500_000_000L, false);
            assertEquals(frozenBefore, ClientCameraShake.trauma(), 1e-6F);

            // Steady-state stepping allocates zero heap bytes after warmup.
            var meter = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
            if (meter != null && meter.isThreadAllocatedMemorySupported()) {
                if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
                ClientCameraShake.add(0.8F);
                for (int i = 0; i < 1000; i++) {
                    ClientCameraShake.step(0.016F);
                    ClientCameraShake.add(0.02F);
                }
                long allocatedBefore = meter.getCurrentThreadAllocatedBytes();
                for (int i = 0; i < 200; i++) {
                    ClientCameraShake.step(0.016F);
                }
                long allocatedDelta = meter.getCurrentThreadAllocatedBytes() - allocatedBefore;
                assertEquals(0L, allocatedDelta, "ClientCameraShake.step must allocate 0 bytes");
            }
        } finally {
            ClientCameraShake.reset();
        }
    }

    @Test
    void extendedHudSyncAndBarrierPreviewRoundTripCleanly() {
        var hud = new EnginePayloads.HudSync(
                "runrender:zone_skill", "Zone", 25, 60, 0, 0, 0, false,
                84.5, 100.0, "", 2, 4, 2, 3, 38);
        var barrierPreview = new EnginePayloads.SkillPreviewSync(new AimPreviewSpec(
                "runrender:barrier_skill", AimPreviewSpec.PreviewTrajectory.WALL,
                4.0, 0.65, 0.0, 0.0, 0.0, 3.5, false,
                0.0, 0.0, 0.0, 0.0, false, 0.0, 0.0,
                false, 0, TargetFilter.DEFAULT, 6.0, 3.2, null));

        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            EnginePayloads.HudSync.STREAM_CODEC.encode(buf, hud);
            EnginePayloads.SkillPreviewSync.STREAM_CODEC.encode(buf, barrierPreview);

            var decodedHud = EnginePayloads.HudSync.STREAM_CODEC.decode(buf);
            var decodedPreview = EnginePayloads.SkillPreviewSync.STREAM_CODEC.decode(buf);
            assertEquals(hud, decodedHud);
            assertEquals(2, decodedHud.chargesAvailable());
            assertEquals(3, decodedHud.maxCharges());
            assertEquals(38, decodedHud.recastRemainingTicks());
            assertEquals(barrierPreview, decodedPreview);
            assertEquals(6.0, decodedPreview.preview().wallWidth(), 1e-9);
            assertEquals(3.2, decodedPreview.preview().wallHeight(), 1e-9);
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void serverSessionStoreIsolatesNullDetachedStateAndSupportsClear() {
        var store = new ServerSessionStore<>(() -> new int[]{0});
        int[] detached = store.get(null);
        detached[0] = 42;
        assertSame(detached, store.peek(null));
        store.remove(null);
        assertNull(store.peek(null));
        assertEquals(0, store.get(null)[0]);
    }

    @Test
    void clientVfxManagerFrameGeometryRingAvoidsPassAliasingAndReusesSlots() {
        var first = ClientVfxManager.acquireFrameGeometryList();
        var second = ClientVfxManager.acquireFrameGeometryList();
        var third = ClientVfxManager.acquireFrameGeometryList();
        var fourth = ClientVfxManager.acquireFrameGeometryList();

        assertNotSame(first, second);
        assertNotSame(first, third);
        assertNotSame(first, fourth);
        assertNotSame(second, third);

        first.add(new VfxGeometry(1L));
        second.add(new VfxGeometry(2L));
        assertEquals(1, first.size());
        assertEquals(1, second.size());

        // 5th acquisition wraps back to slot 0 and clears only that slot, leaving other passes intact.
        var wrapped = ClientVfxManager.acquireFrameGeometryList();
        assertSame(first, wrapped);
        assertTrue(wrapped.isEmpty());
        assertEquals(1, second.size());
    }
}
