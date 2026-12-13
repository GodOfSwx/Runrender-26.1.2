package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.runtime.network.VfxPayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SyncedEntityTrackingTest {
    private static final SkillDefinition DEFINITION = VdfJsonReader.load("""
            {"vdf_version":2,"id":"test:tracking","initial_phase":"bound","phases":{
              "bound":{"duration":5,"elements":[{"id":"marker","duration":5,"plane":{"width":1,"height":1}}],
                "transitions":[{"on":"SIGNAL","signal":"land","to":"fixed"}]},
              "fixed":{"duration":3,"elements":[{"id":"end","duration":3,"plane":{"width":1,"height":1}}]}}}
            """);
    private final IEventBus events = BusBuilder.builder().build();
    private final ArmorStand anchor = new ArmorStand(EntityType.ARMOR_STAND, null);
    private ClientLevel level;
    private Map<Long, VfxPlayback> synced;
    private Map<Integer, VfxPlayback> local;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        // Inject only the manager's active maps and level identity. No renderer or connection.
        level = UnsafeAllocator.INSTANCE.newInstance(ClientLevel.class);
        synced = (Map<Long, VfxPlayback>) field("SYNCED").get(null);
        local = (Map<Integer, VfxPlayback>) field("LOCAL").get(null);
        assertTrue(synced.isEmpty() && local.isEmpty());
        field("activeWorld").set(null, level);
        events.register(ClientVfxManager.class);
    }

    private static Field field(String name) throws ReflectiveOperationException {
        var field = ClientVfxManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @AfterEach
    void reset() throws Exception {
        ClientVfxManager.handleSyncedControl(VfxPayloads.Control.stop(0));
        ClientVfxManager.stopAllLocal();
        field("markerWorld").set(null, null);
        field("lastFixedMarkerAnchor").set(null, null);
        ((SyncedVfxBudget) field("SYNCED_BUDGET").get(null)).nextTick();
        ClientCameraShake.reset();
    }

    private static <T> T wire(StreamCodec<RegistryFriendlyByteBuf, T> codec, T message) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            codec.encode(buf, message);
            return codec.decode(buf);
        } finally {
            buf.release();
        }
    }

    private VfxPlayback start(long id, int entity, long now, boolean held, VfxPayloads.Control pose,
                              VfxPayloads.OrbitMotion orbit) {
        var msg = wire(VfxPayloads.Start.STREAM_CODEC, new VfxPayloads.Start(id, Identifier.parse(DEFINITION.id()),
                held ? "bound" : "", false, 100, held ? Long.MAX_VALUE : 340,
                entity < 0 ? VfxPayloads.ANCHOR_WORLD : VfxPayloads.ANCHOR_ENTITY, entity,
                0, 0, 0, 0, 0, Map.of(), List.of(), 0, held, pose, 0, 0, orbit));
        var pb = new VfxPlayback(id, msg.asset(), DEFINITION, msg.isolatedPhase(), false,
                msg.anchorEntityId(), false, Vec3.ZERO, VfxPlayback.Placement.horizontal(0), msg.params());
        if (msg.orbit() != null) pb.configureOrbit(msg.orbit(), Vec3.ZERO);
        pb.beginSynced(msg, now);
        synced.put(id, pb);
        return pb;
    }

    private static void control(VfxPayloads.Control input) {
        ClientVfxManager.handleSyncedControl(wire(VfxPayloads.Control.STREAM_CODEC, input));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "stopAll", "leave"})
    void emptyOwnerSurvivesSameTickReentryButNotWorldUnload(String removal) throws Exception {
        var budget = (SyncedVfxBudget) field("SYNCED_BUDGET").get(null);
        budget.nextTick();
        for (int i = 0; i < 8; i++) assertTrue(budget.tryStart(0, false, true));
        ClientCameraShake.reset();
        ClientCameraShake.add(.25f);
        var effect = start(1, anchor.getId(), 105, false, null, null);
        if (removal.equals("leave")) events.post(new EntityLeaveLevelEvent(anchor, level));
        else control(VfxPayloads.Control.stop(removal.equals("stopAll") ? 0 : 1));
        assertFalse(effect.isRenderable());
        assertTrue(synced.isEmpty() && local.isEmpty());
        events.post(new LevelEvent.Unload(UnsafeAllocator.INSTANCE.newInstance(ServerLevel.class)));
        events.post(new LevelEvent.Unload(UnsafeAllocator.INSTANCE.newInstance(ClientLevel.class)));
        // A Start in this same tick must not see a world change and get a fresh budget.
        assertSame(level, field("activeWorld").get(null));
        assertFalse(budget.tryStart(0, false, true));
        assertEquals(.25f, ClientCameraShake.trauma());
        events.post(new LevelEvent.Unload(level));
        assertNull(field("activeWorld").get(null));
        assertEquals(0, ClientCameraShake.trauma());
        assertTrue(budget.tryStart(0, false, true));
    }

    @Test
    void unloadStopsPausedPreviewAndHeldEffectBeforeAnyNewTick() throws Exception {
        var held = start(1, anchor.getId(), 105, true, null, null);
        var preview = new VfxPlayback(1, held.asset(), DEFINITION, "bound", true,
                -1, false, Vec3.ZERO, VfxPlayback.Placement.horizontal(0), Map.of());
        preview.setPaused(true);
        local.put(1, preview);
        assertTrue(held.isRenderable() && preview.isRenderable());
        events.post(new LevelEvent.Unload(level));
        assertTrue(synced.isEmpty() && local.isEmpty());
        assertFalse(held.isRenderable() || preview.isRenderable());
        assertNull(field("activeWorld").get(null));
    }

    @Test
    void hiddenMarkerHasItsOwnLevelLifetimeAndLateUnloadCannotStopReusedId() throws Exception {
        var original = start(1, -1, 105, false, null, null);
        field("markerWorld").set(null, level);
        var cached = ClientVfxManager.fixedMarkerAnchor(original);
        control(VfxPayloads.Control.stop(1));
        ClientVfxManager.stopAllLocal();
        assertNull(field("activeWorld").get(null));
        var newer = UnsafeAllocator.INSTANCE.newInstance(ClientLevel.class);
        events.post(new LevelEvent.Unload(newer));
        assertSame(cached, ClientVfxManager.fixedMarkerAnchor(null));
        events.post(new LevelEvent.Unload(level));
        assertNull(field("markerWorld").get(null));
        assertNull(ClientVfxManager.fixedMarkerAnchor(null));

        field("activeWorld").set(null, newer);
        field("markerWorld").set(null, newer);
        var replacement = start(1, -1, 105, false, null, null);
        var marker = ClientVfxManager.fixedMarkerAnchor(replacement);
        events.post(new LevelEvent.Unload(level));
        assertSame(newer, field("activeWorld").get(null));
        assertSame(newer, field("markerWorld").get(null));
        assertSame(marker, ClientVfxManager.fixedMarkerAnchor(null));
        assertSame(replacement, synced.get(1L));
        assertTrue(replacement.isRenderable());
    }

    @Test
    void untrackingPrunesOnlyMatchingSyncedAttachmentsAndAllowsReentry() throws Exception {
        int id = anchor.getId();
        var plain = start(1, id, 105, false, null, null);
        var held = start(2, id, 105, true, null, null);
        var other = start(3, id + 1, 105, false, null, null);
        var world = start(4, -1, 105, false, null, null);
        var preview = new VfxPlayback(1, plain.asset(), DEFINITION, null, false, id, false,
                Vec3.ZERO, VfxPlayback.Placement.horizontal(0), Map.of());
        local.put(1, preview);
        events.post(new EntityLeaveLevelEvent(anchor, UnsafeAllocator.INSTANCE.newInstance(ServerLevel.class)));
        events.post(new EntityLeaveLevelEvent(anchor, UnsafeAllocator.INSTANCE.newInstance(ClientLevel.class)));
        assertEquals(4, synced.size());
        events.post(new EntityLeaveLevelEvent(anchor, level));
        events.post(new EntityLeaveLevelEvent(anchor, level));
        assertEquals(Map.of(3L, other, 4L, world), synced);
        assertFalse(plain.isRenderable());
        assertFalse(held.isRenderable());
        assertSame(preview, local.get(1));
        assertTrue(preview.isRenderable());
        // A watcher that missed STOP sees only a fresh Start for any surviving instance.
        var resumed = start(1, id, 110, false, null, null);
        assertEquals(0.5, resumed.effectTime(), 1e-8);
        assertTrue(resumed.isRenderable());
        control(VfxPayloads.Control.stop(1));
        assertFalse(resumed.isRenderable());
        assertFalse(synced.containsKey(1L));
    }

    @Test
    void leaveBeforeTheNextStepPreservesQueuedAndAppliedHandoffs() {
        int id = anchor.getId();
        var target = new Vec3(4, 2, 7);
        var east = new Vec3(1, 0, 0);
        var moving = start(1, id, 101, false, null, null);
        control(VfxPayloads.Control.worldPosition(1, 102, target));
        control(new VfxPayloads.Control(1, VfxPayloads.ControlAction.REDIRECT, 102, "", 0, target, east));
        var fixed = start(2, id, 101, false, null, null);
        control(VfxPayloads.Control.signal(2, 102, "land", target, east));
        var orbit = start(3, id, 101, false, null, new VfxPayloads.OrbitMotion(2, 2, 360, 0, 1, 3));
        control(VfxPayloads.Control.worldPosition(3, 102, target));
        var beam = start(4, id, 101, false, VfxPayloads.Control.anchorPose(4, 100, target, east, "length", 3), null);
        var plain = start(5, id, 101, false, null, null);
        control(VfxPayloads.Control.setParam(5, 101, "unused", 1));
        events.post(new EntityLeaveLevelEvent(anchor, level));
        assertFalse(plain.isRenderable());
        assertEquals(Map.of(1L, moving, 2L, fixed, 3L, orbit, 4L, beam), synced);
        for (var pb : synced.values()) pb.advanceSynced(102);
        events.post(new EntityLeaveLevelEvent(anchor, level));
        assertEquals(4, synced.size());
        assertEquals("fixed", fixed.currentPhase());
        assertEquals(target, fixed.worldAnchorPosition());
        control(VfxPayloads.Control.worldPosition(1, 103, target.add(east)));
        moving.advanceSynced(103);
        assertEquals(target.add(east), moving.worldAnchorPosition());
    }
}
