package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.VfxPayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.PlayerMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class VfxChunkTrackingGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:vfx_chunk_tracking"),
                () -> (Consumer<GameTestHelper>) VfxChunkTrackingGameTest::tracking);
    }

    // Keep real tracking views, chunk sender and packet distributor; capture outgoing payloads
    // instead of opening a socket. The superclass installs this listener on the FakePlayer.
    private static final class Viewer extends ServerGamePacketListenerImpl {
        final List<Object> received = new ArrayList<>();
        boolean accepting = true;

        Viewer(ServerLevel level, String name, ChunkTrackingView view) {
            this(new FakePlayer(level, new GameProfile(UUID.randomUUID(), name)));
            player.setChunkTrackingView(view);
        }

        private Viewer(FakePlayer player) {
            super(player.level().getServer(), player.connection.getConnection(), player,
                    CommonListenerCookie.createInitial(player.getGameProfile(), false));
        }

        @Override public boolean isAcceptingMessages() { return accepting; }

        @Override
        public void send(Packet<?> packet) {
            if (packet instanceof ClientboundForgetLevelChunkPacket forget) received.add(forget.pos());
            if (packet instanceof ClientboundCustomPayloadPacket custom) {
                if (custom.payload() instanceof VfxPayloads.Control c) received.add(wire(VfxPayloads.Control.STREAM_CODEC, c));
                if (custom.payload() instanceof VfxPayloads.Start s) received.add(wire(VfxPayloads.Start.STREAM_CODEC, s));
            }
        }

        private <T> T wire(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess());
            try {
                codec.encode(buf, payload);
                return codec.decode(buf);
            } finally {
                buf.release();
            }
        }

        VfxPayloads.Start start(long id) {
            return received.stream().filter(VfxPayloads.Start.class::isInstance).map(VfxPayloads.Start.class::cast)
                    .filter(s -> s.instanceId() == id).findFirst().orElseThrow();
        }
    }

    private static void tracking(GameTestHelper test) {
        var level = test.getLevel();
        var chunk = level.getChunkAt(test.absolutePos(BlockPos.ZERO));
        var pos = chunk.getPos();
        var neighbor = new ChunkPos(pos.x() + 1, pos.z());
        var view = ChunkTrackingView.of(pos, 2);
        var leaving = new Viewer(level, "LeavingGT", view);
        var staying = new Viewer(level, "StayingGT", view);
        var asset = Identifier.parse("runrender:void_orb_drop");
        var origin = new Vec3(pos.getMiddleBlockX(), 64, pos.getMiddleBlockZ());
        var anchor = VfxAnchor.world(level, origin.x, origin.y, origin.z, 0, 0);
        var instances = new ArrayList<Long>();
        try {
            // Enroll only in ChunkMap's recipient list, without real logins or player tickets.
            var field = ChunkMap.class.getDeclaredField("playerMap");
            field.setAccessible(true);
            var roster = (PlayerMap) field.get(level.getChunkSource().chunkMap);
            var drop = ChunkMap.class.getDeclaredMethod("dropChunk", ServerPlayer.class, ChunkPos.class);
            drop.setAccessible(true);
            roster.addPlayer(leaving.player, false);
            roster.addPlayer(staying.player, false);
            try {
                long fixed = VfxServerRuntime.start(asset, anchor);
                instances.add(fixed);
                long moving = VfxServerRuntime.startMoving(asset, anchor, Map.of(), 5);
                instances.add(moving);
                leaving.player.setPos(origin);
                instances.add(VfxServerRuntime.start(asset, VfxAnchor.entity(leaving.player)));
                instances.add(VfxServerRuntime.start(asset, VfxAnchor.world(level.getServer().getLevel(Level.NETHER),
                        origin.x, origin.y, origin.z, 0, 0)));
                var initial = leaving.start(fixed);
                test.assertValueEqual(initial, staying.start(fixed), "Both watchers receive the same world VFX");
                VfxServerRuntime.moveWorld(moving, origin.add(16, 0, 0));
                leaving.received.clear();
                staying.received.clear();

                // ChunkMap fires UnWatch before Forget while the old tracking view is still installed.
                drop.invoke(null, leaving.player, pos);
                leaving.player.setChunkTrackingView(ChunkTrackingView.EMPTY);
                test.assertValueEqual(List.of(VfxPayloads.Control.stop(fixed), pos), leaving.received,
                        "Only the static instance stops for the departing watcher, before Forget");
                test.assertTrue(staying.received.isEmpty(), "No stop for the other watcher");
                VfxServerRuntime.setParam(fixed, "scale", 2);
                var param = VfxPayloads.Control.setParam(fixed, level.getGameTime(), "scale", 2);
                test.assertValueEqual(List.of(param), staying.received, "Other watcher keeps receiving updates");

                leaving.received.clear();
                leaving.player.setChunkTrackingView(view);
                EventHooks.fireChunkSent(leaving.player, chunk, level);
                var resumed = leaving.start(fixed);
                test.assertTrue(initial.startGameTime() == resumed.startGameTime() && resumed.history().equals(List.of(param)),
                        "Watching again restores the original clock and missed controls");
                leaving.received.clear();
                drop.invoke(null, leaving.player, neighbor);
                test.assertValueEqual(List.of(VfxPayloads.Control.stop(moving), neighbor), leaving.received,
                        "A moving VFX belongs to its current chunk");

                leaving.received.clear();
                leaving.chunkSender.markChunkPendingToSend(chunk);
                drop.invoke(null, leaving.player, pos);
                test.assertTrue(leaving.received.isEmpty(), "An unsent chunk needs neither STOP nor Forget");
                leaving.accepting = false;
                EventHooks.fireChunkUnWatch(leaving.player, pos, level);
                test.assertTrue(leaving.received.isEmpty(), "No STOP when the listener is closing");
            } finally {
                roster.removePlayer(leaving.player);
                roster.removePlayer(staying.player);
                instances.forEach(VfxServerRuntime::stop);
            }
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("Unable to exercise ChunkMap drop", ex);
        }
        test.succeed();
    }
}
