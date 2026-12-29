package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class AuxiliaryWorldLifecycleTest {
    // Only the flat surface is needed by the real CPU terrain extractor. No renderer or socket.
    private static final class FlatLevel extends ClientLevel {
        private FlatLevel() { super(null, null, null, null, 0, 0, null, false, 0, 0); }
        @Override public BlockState getBlockState(BlockPos pos) {
            return (pos.getY() == 63 ? Blocks.STONE : Blocks.AIR).defaultBlockState();
        }
    }

    private final IEventBus events = BusBuilder.builder().build();
    private final CameraRenderState camera = new CameraRenderState();
    private ClientLevel oldLevel, newLevel;

    @BeforeEach
    void setUp() throws Exception {
        oldLevel = UnsafeAllocator.INSTANCE.newInstance(FlatLevel.class);
        newLevel = UnsafeAllocator.INSTANCE.newInstance(FlatLevel.class);
        camera.pos = new Vec3(0, 66, -6);
        camera.orientation = new Quaternionf();
        events.register(ClientVfxManager.class);
    }

    @AfterEach
    void reset() {
        ClientTerrainEffects.clearStateOnly();
        ClientEntityAttachedVfx.clear();
    }

    private void seedTether(ClientLevel level) {
        startTether(level, 2);
        ClientEntityAttachedVfx.tick(level);
        assertTrue(tetherVertices(level) > 0);
    }

    private void startTether(ClientLevel level, float duration) {
        ClientEntityAttachedVfx.tick(level);
        ClientEntityAttachedVfx.onDynamicTether(new EnginePayloads.DynamicTetherCue(
                7, -1, -1, 0, 65, 0, 3, 65, 2, -1, -1, .1f, .3f, duration, EnginePayloads.TETHER_CHAIN_ENERGY));
    }

    private int tetherVertices(ClientLevel level) {
        return tetherVertices(level, .5f);
    }

    private int tetherVertices(ClientLevel level, float fraction) {
        var geometry = ClientEntityAttachedVfx.extract(level, camera, fraction, new VfxFrameBudget());
        return geometry == null ? 0 : geometry.batchVertexCount();
    }

    private void seedDecal(ClientLevel level) {
        ClientTerrainEffects.tick(level);
        ClientTerrainEffects.spawnDecal(0, 64, 0, 1, EnginePayloads.DECAL_CRATER, -1, 2);
        ClientTerrainEffects.tick(level);
        assertTrue(terrainVertices(level, List.of()) > 0);
    }

    private int terrainVertices(ClientLevel level, List<VfxGeometry> lights) {
        var geometry = ClientTerrainEffects.extract(level, camera, .5f, lights, new VfxFrameBudget());
        return geometry == null ? 0 : geometry.batchVertexCount();
    }

    @Test
    void subTickAndOneTickTethersRenderBeforeTheirEnd() {
        for (float duration : new float[]{.04f, .05f}) {
            ClientEntityAttachedVfx.clear();
            startTether(oldLevel, duration);
            assertEquals(0, tetherVertices(oldLevel), "no pre-tick flash");
            ClientEntityAttachedVfx.tick(oldLevel);
            assertTrue(tetherVertices(oldLevel) > 0, "cue renders at 25 ms of " + duration + " s");
            assertEquals(0, tetherVertices(oldLevel, 1), "no geometry past the cue's end");
            ClientEntityAttachedVfx.tick(oldLevel);
            assertEquals(0, tetherVertices(oldLevel), "no lingering geometry in the next interval");
            ClientEntityAttachedVfx.tick(oldLevel);
            assertEquals(0, ClientEntityAttachedVfx.activeTetherCountForTest());
        }
    }

    @Test
    void finalTetherIntervalFadesUnlessExplicitlyStopped() {
        startTether(oldLevel, .12f);
        for (int i = 0; i < 3; i++) ClientEntityAttachedVfx.tick(oldLevel);
        assertTrue(tetherVertices(oldLevel, .2f) > 0, "110 ms is still part of the fade");
        assertEquals(0, tetherVertices(oldLevel, .8f), "140 ms is outside the cue");
        ClientEntityAttachedVfx.onDynamicTether(EnginePayloads.DynamicTetherCue.stop(7));
        assertEquals(0, tetherVertices(oldLevel, .2f), "explicit STOP does not leave a pending fade");
        assertEquals(0, ClientEntityAttachedVfx.activeTetherCountForTest());
    }

    @Test
    void noOldTetherBeforeFirstTickOfReplacementLevel() {
        seedTether(oldLevel);
        events.post(new LevelEvent.Unload(oldLevel));
        assertEquals(0, tetherVertices(newLevel));
        assertEquals(0, ClientEntityAttachedVfx.activeTetherCountForTest());
    }

    @Test
    void noOldDecalButNewLightProjectsBeforeFirstTick() {
        var source = new VfxGeometry(1);
        source.setDynamicLight(0, 65, 0, 2, -1);
        var lights = List.of(source);
        int lightOnly = terrainVertices(newLevel, lights);
        assertTrue(lightOnly > 0);
        seedDecal(oldLevel);
        events.post(new LevelEvent.Unload(oldLevel));
        assertEquals(0, terrainVertices(newLevel, List.of()));
        assertEquals(0, ClientTerrainEffects.activeDecalCountForTest());
        assertEquals(lightOnly, terrainVertices(newLevel, lights));
    }

    @Test
    void eachPoolOnlyRetiresItsOwnLevel() throws Exception {
        seedDecal(oldLevel);
        seedTether(oldLevel);
        events.post(new LevelEvent.Unload(UnsafeAllocator.INSTANCE.newInstance(ServerLevel.class)));
        events.post(new LevelEvent.Unload(newLevel));
        assertTrue(tetherVertices(oldLevel) > 0);
        assertTrue(terrainVertices(oldLevel, List.of()) > 0);

        // The pools can switch independently. An old unload must not retire a newer tether.
        seedTether(newLevel);
        events.post(new LevelEvent.Unload(oldLevel));
        assertTrue(tetherVertices(newLevel) > 0);
        assertEquals(0, terrainVertices(newLevel, List.of()));
        seedDecal(newLevel);
        events.post(new LevelEvent.Unload(oldLevel));
        assertTrue(terrainVertices(newLevel, List.of()) > 0);
        assertTrue(tetherVertices(newLevel) > 0);
    }
}
