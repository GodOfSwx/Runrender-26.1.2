package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ClientEntityStatusVisualsTest {
    private final IEventBus bus = BusBuilder.builder().build();
    private ClientLevel client;
    private ServerLevel server;

    @BeforeEach
    void registerHandlers() throws Exception {
        // Only the type of each level is used. Do not construct a renderer, server or connection.
        client = UnsafeAllocator.INSTANCE.newInstance(ClientLevel.class);
        server = UnsafeAllocator.INSTANCE.newInstance(ServerLevel.class);
        bus.register(ClientEntityStatusVisuals.class);
    }

    @AfterEach
    void clearMasks() {
        ClientEntityStatusVisuals.clear();
    }

    @Test
    void untrackingRemovesJustThatMaskAndReentryCanReceiveAFreshOne() {
        var original = new ArmorStand(EntityType.ARMOR_STAND, null);
        int id = original.getId();
        ClientEntityStatusVisuals.apply(id, EnginePayloads.VISUAL_FROST_BIT);
        ClientEntityStatusVisuals.apply(id + 1, EnginePayloads.VISUAL_SHIELD_BIT);
        bus.post(new EntityLeaveLevelEvent(original, server));
        assertEquals(EnginePayloads.VISUAL_FROST_BIT, ClientEntityStatusVisuals.getMask(id));
        bus.post(new EntityLeaveLevelEvent(original, client));
        assertEquals(0, ClientEntityStatusVisuals.getMask(id));
        assertEquals(EnginePayloads.VISUAL_SHIELD_BIT, ClientEntityStatusVisuals.getMask(id + 1));

        // An effect expiring out of range sends this watcher no zero-mask update.
        var replacement = new ArmorStand(EntityType.ARMOR_STAND, null);
        replacement.setId(id);
        bus.post(new EntityJoinLevelEvent(replacement, client));
        assertEquals(0, ClientEntityStatusVisuals.getMask(id));
        ClientEntityStatusVisuals.apply(id, EnginePayloads.VISUAL_BURN_BIT);
        assertEquals(EnginePayloads.VISUAL_BURN_BIT, ClientEntityStatusVisuals.getMask(id));
    }

    @Test
    void dimensionChangeClearsMasksWithoutReleasingSharedTextures() throws Exception {
        ClientEntityStatusVisuals.apply(42, EnginePayloads.VISUAL_STUN_BIT);
        ClientEntityStatusVisuals.apply(84, EnginePayloads.VISUAL_MARK_BIT);
        bus.post(new LevelEvent.Unload(server));
        assertEquals(EnginePayloads.VISUAL_STUN_BIT, ClientEntityStatusVisuals.getMask(42));
        var registered = ClientEntityStatusVisuals.class.getDeclaredField("texturesRegistered");
        registered.setAccessible(true);
        boolean previous = registered.getBoolean(null);
        try {
            registered.setBoolean(null, true);
            bus.post(new LevelEvent.Unload(client));
            assertTrue(registered.getBoolean(null));
            assertEquals(0, ClientEntityStatusVisuals.getMask(42));
            assertEquals(0, ClientEntityStatusVisuals.getMask(84));
        } finally {
            registered.setBoolean(null, previous);
        }
        ClientEntityStatusVisuals.apply(42, EnginePayloads.VISUAL_SHOCK_BIT);
        bus.post(new ClientPlayerNetworkEvent.LoggingOut(null, null, null));
        assertEquals(0, ClientEntityStatusVisuals.getMask(42));
    }
}
