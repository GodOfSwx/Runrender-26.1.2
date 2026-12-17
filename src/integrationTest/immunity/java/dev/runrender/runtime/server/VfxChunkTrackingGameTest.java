package dev.runrender.runtime.server;

import com.mojang.authlib.GameProfile;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.runtime.network.VfxPayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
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
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:vfx_history_overflow"),
                () -> (Consumer<GameTestHelper>) VfxChunkTrackingGameTest::historyOverflow);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:vfx_handoff_tracking"),
                () -> (Consumer<GameTestHelper>) VfxChunkTrackingGameTest::handoff);
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:visual_recast"),
                () -> (Consumer<GameTestHelper>) VfxChunkTrackingGameTest::visualRecast);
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

        // Other concurrent tests may own VFX in this chunk. Never filter out a global STOP or Forget.
        List<Object> fixture(List<Long> ids) {
            return received.stream().filter(message -> switch (message) {
                case VfxPayloads.Control c -> c.instanceId() == 0 || ids.contains(c.instanceId());
                case VfxPayloads.Start s -> ids.contains(s.instanceId());
                default -> true;
            }).toList();
        }

        VfxPayloads.Start start(long id) {
            return received.stream().filter(VfxPayloads.Start.class::isInstance).map(VfxPayloads.Start.class::cast)
                    .filter(s -> s.instanceId() == id).findFirst().orElseThrow();
        }
    }

    private static PlayerMap roster(ChunkMap map) throws ReflectiveOperationException {
        var field = ChunkMap.class.getDeclaredField("playerMap");
        field.setAccessible(true);
        return (PlayerMap) field.get(map);
    }

    private static void visualRecast(GameTestHelper test) {
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var level = test.getLevel();
        var origin = test.absolutePos(new BlockPos(1, 56, 1));
        var viewer = new Viewer(level, "VisualGT", ChunkTrackingView.of(ChunkPos.containing(origin), 2));
        var player = viewer.player;
        player.connection.markClientLoaded();
        player.setPos(Vec3.atBottomCenterOf(origin));
        var cow = test.spawnWithNoFreeWill(EntityType.COW, 1, 57, 2);
        cow.setNoGravity(true);
        cow.setPos(player.getEyePosition().add(0, 0, 1));
        try {
            var roster = roster(level.getChunkSource().chunkMap);
            roster.addPlayer(player, false);
            try {
                var spec = SkillCatalog.get("runrender:zz_visual_recast_gt");
                test.assertTrue(spec != null, "Visual recast fixture loaded");
                var st = new EngineServerState();
                st.energy.reconfigure(new SkillSpec.EngineResourceConfig(100, 0, ""));
                long now = level.getGameTime();
                var id = player.getUUID();
                CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                        spec.id(), EnginePayloads.InputAction.PRESS, 1));
                var field = st.activeStages.getFirst();
                viewer.start(field.vfxInstanceId);
                test.assertValueEqual(field.activeId, st.recasts.peek(id, spec.id(), now).activeId(),
                        "An override alone arms the field");
                float hp = cow.getHealth();
                var velocity = cow.getDeltaMovement();
                int before = viewer.received.size();
                CastCoordinator.handleInput(st, player, new EnginePayloads.SkillInput(
                        spec.id(), EnginePayloads.InputAction.PRESS, 2));
                test.assertValueEqual(83.0, st.energy.current(id, now), "Recast charged once");
                test.assertTrue(st.activeStages.isEmpty() && !st.recasts.isArmed(id, spec.id(), now),
                        "Ending the override retires the field and window");
                test.assertTrue(cow.getHealth() == hp && velocity.equals(cow.getDeltaMovement())
                                && st.status.markStacks(cow.getUUID(), "visualgt", now) == 0,
                        "Visual-only recast must not resolve hits");
                var messages = viewer.received.subList(before, viewer.received.size());
                test.assertTrue(messages.size() == 2 && messages.getFirst() instanceof VfxPayloads.Start
                                && VfxPayloads.Control.stop(field.vfxInstanceId).equals(messages.getLast()),
                        "Expected one override START, then field STOP; got " + messages);
                var visual = (VfxPayloads.Start) messages.getFirst();
                test.assertValueEqual(Identifier.parse("aimcheck:generic"), visual.asset(), "Skill overrides stage");
                test.assertTrue(visual.anchorMode() == VfxPayloads.ANCHOR_WORLD && visual.x() == field.posX
                                && visual.y() == field.posY + 0.5 && visual.z() == field.posZ
                                && visual.expiresAtGameTime() == now + 20,
                        "Visual uses the usual burst center and lifetime");
                test.assertValueEqual(Map.of("radius", 2.0, "diameter", 4.0), visual.params(), "Burst parameters");

                for (int damage : new int[]{0, 3}) {
                    var fallback = SkillJsonReader.parseSkill("""
                            {"schema_version":2,"recast":{"min_delay_ticks":0,"window_ticks":40,"end_on_recast":false},
                             "stage":{"motion":{"mode":"STATIONARY","cast_range":0,"ground":{"anchor_to_surface":false}},
                              "detector":{"shape":"POINT_SPHERE","radius":2,"radial_falloff":false},
                              "cadence":{"mode":"PERIODIC","duration_ticks":40,"interval_ticks":5},
                              "effects":{"recast_damage":%d,"recast_vfx_asset":"aimcheck:beam"}},
                             "vfx":{"asset":"runrender:void_orb_drop"}}
                            """.formatted(damage), "runrender:fallback_gt");
                    var state = new EngineServerState();
                    test.assertTrue(StageRunner.launch(state, player, fallback, 1, -1, now), "Launch fallback");
                    var live = state.activeStages.getFirst();
                    before = viewer.received.size();
                    test.assertTrue(StageRunner.executeRecast(state, player, fallback, live.activeId, fallback.recast(), now)
                                    && state.activeStages.contains(live),
                            "Non-ending recast keeps field");
                    test.assertTrue(viewer.received.size() == before + 1
                                    && viewer.received.getLast() instanceof VfxPayloads.Start start
                                    && start.asset().equals(Identifier.parse("aimcheck:beam")),
                            "Stage fallback starts once with or without damage, no STOP");
                    test.assertValueEqual(hp - damage, cow.getHealth(), "Damage only from the real burst");
                }
            } finally {
                roster.removePlayer(player);
                for (Object packet : viewer.received) {
                    if (packet instanceof VfxPayloads.Start start) VfxServerRuntime.stop(start.instanceId());
                }
            }
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        } finally {
            cow.discard();
        }
        test.succeed();
    }

    private static void handoff(GameTestHelper test) {
        var level = test.getLevel();
        var map = level.getChunkSource().chunkMap;
        var origin = Vec3.atCenterOf(test.absolutePos(BlockPos.ZERO));
        var target = origin.add(128, 0, 0);
        var from = ChunkPos.containing(BlockPos.containing(origin));
        var to = ChunkPos.containing(BlockPos.containing(target));
        var owner = new Viewer(level, "OwnerGT", ChunkTrackingView.EMPTY);
        var left = new Viewer(level, "OldGT", ChunkTrackingView.of(from, 2));
        var both = new Viewer(level, "BothGT", ChunkTrackingView.of(from, 12));
        var joined = new Viewer(level, "NewGT", ChunkTrackingView.of(to, 2));
        var observers = List.of(left, both, joined);
        owner.player.setPos(origin);
        level.addNewPlayer(owner.player);
        try {
            var roster = roster(map);
            try {
                for (var viewer : observers) {
                    viewer.player.setPos(viewer == joined ? target : origin);
                    viewer.player.setLastSectionPos(SectionPos.of(viewer.player));
                    roster.addPlayer(viewer.player, false);
                    map.move(viewer.player); // Populate the real entity tracking sets.
                }
                var prior = map.getPlayersWatching(owner.player);
                test.assertTrue(prior.contains(left.player) && prior.contains(both.player)
                        && !prior.contains(joined.player) && !prior.contains(owner.player), "Self is not in seenBy");
                owner.player.setChunkTrackingView(ChunkTrackingView.of(from, 2));
                assertHandoff(test, owner, left, both, joined, target, false);
                // Model self watching the destination in the orbit case, with no pending send.
                owner.chunkSender.dropChunk(owner.player, to);
                owner.player.setChunkTrackingView(ChunkTrackingView.of(from, 12));
                assertHandoff(test, owner, left, both, joined, target, true);
                assertStageMotionTracking(test, owner, left, both, joined, target);
            } finally {
                for (var viewer : observers) {
                    viewer.player.setChunkTrackingView(ChunkTrackingView.EMPTY);
                    map.move(viewer.player);
                    roster.removePlayer(viewer.player);
                }
            }
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("Unable to enroll test viewers", ex);
        } finally {
            level.removePlayerImmediately(owner.player, Entity.RemovalReason.DISCARDED);
        }
        test.succeed();
    }

    private static void assertStageMotionTracking(GameTestHelper test, Viewer owner, Viewer left, Viewer both,
                                                  Viewer joined, Vec3 target) {
        var level = test.getLevel();
        var source = VfxAnchor.world(level, target.x, target.y, target.z, 0, 0);
        long id = VfxServerRuntime.startMoving(Identifier.parse("runrender:void_orb_drop"), source, Map.of(), 30);
        long fork = -1;
        try {
            var before = joined.start(id);
            long tick = level.getGameTime();
            var ids = List.of(id);
            var center = owner.player.position();
            var orbit = new VfxPayloads.OrbitMotion(3, 3, 90, 0, 0.5, 12);
            var motion = new VfxPayloads.Motion(tick, owner.player.getId(), orbit);
            var spin = VfxPayloads.Control.motion(id, tick, center, null, motion);
            for (var viewer : List.of(owner, left, both, joined)) viewer.received.clear();
            VfxServerRuntime.changeMotion(id, center, null, owner.player, orbit);
            test.assertValueEqual(List.of(spin), both.fixture(ids), "Overlap keeps the existing ID");
            test.assertValueEqual(List.of(spin), owner.fixture(ids), "Self is included exactly once");
            test.assertValueEqual(List.of(VfxPayloads.Control.stop(id)), joined.fixture(ids), "World-only watcher leaves");
            var start = left.start(id);
            test.assertTrue(start.history().equals(List.of(spin)) && start.anchorPose().equals(before.anchorPose())
                    && start.startGameTime() == before.startGameTime() && start.orbit() == null,
                    "New entity watcher receives moving world source and timed orbit");
            fork = VfxServerRuntime.forkPlayback(level, id);
            var clone = left.start(fork);
            test.assertTrue(clone.startGameTime() == start.startGameTime() && clone.anchorPose().instanceId() == fork
                            && clone.history().equals(List.of(VfxPayloads.Control.motion(fork, tick, center, null, motion))),
                    "Fork rebinding changes IDs without losing motion or resetting the clock");
            for (var viewer : List.of(owner, left, both, joined)) viewer.received.clear();
            VfxServerRuntime.freezeWorldPosition(id, target);
            var hold = VfxPayloads.Control.motion(id, tick, target, null, new VfxPayloads.Motion(tick, -1, orbit));
            test.assertValueEqual(List.of(hold), both.fixture(ids), "Overlap holds the orbital center");
            test.assertValueEqual(List.of(spin, hold), joined.start(id).history(), "Restored world watcher replays both changes");
            test.assertValueEqual(List.of(VfxPayloads.Control.stop(id)), left.fixture(ids), "Entity-only watcher leaves");
        } finally {
            VfxServerRuntime.stop(id);
            if (fork > 0) VfxServerRuntime.stop(fork);
        }
    }

    private static void assertHandoff(GameTestHelper test, Viewer owner, Viewer left, Viewer both,
                                      Viewer joined, Vec3 target, boolean orbit) {
        var asset = Identifier.parse("runrender:void_orb_drop");
        var anchor = VfxAnchor.entity(owner.player);
        var config = orbit ? new VfxPayloads.OrbitMotion(1, 2, 90, 0, 0.5, 3) : null;
        long id = orbit ? VfxServerRuntime.startOrbit(asset, anchor, config, Map.of(), 5)
                : VfxServerRuntime.start(asset, anchor);
        long now = test.getLevel().getGameTime();
        var ids = List.of(id);
        try {
            var before = owner.start(id);
            test.assertTrue(before.equals(left.start(id)) && before.equals(both.start(id))
                    && joined.fixture(ids).isEmpty(), "Only previous watchers and self receive the initial Start");
            VfxServerRuntime.setParam(id, "scale", 2);
            for (var viewer : List.of(owner, left, both, joined)) viewer.received.clear();
            VfxServerRuntime.freezeWorldPosition(id, target);
            var pose = VfxPayloads.Control.worldPosition(id, now, target);
            var turn = new VfxPayloads.Control(id, VfxPayloads.ControlAction.REDIRECT, now, "", 0,
                    target, new Vec3(1, 0, 0));
            if (!orbit) VfxServerRuntime.redirectFlight(id, now, 0, target, turn.worldForward());
            var overlap = orbit ? List.of(pose) : List.of(pose, turn);
            var exit = List.of(VfxPayloads.Control.stop(id));
            test.assertValueEqual(overlap, both.fixture(ids), "Overlap keeps the original playback");
            var oldOnly = left.fixture(ids);
            var newOnly = joined.fixture(ids);
            test.assertTrue(oldOnly.equals(exit) && !newOnly.isEmpty() && newOnly.getFirst() instanceof VfxPayloads.Start,
                    "Expected STOP for old and START for new; old=" + oldOnly + ", new=" + newOnly);
            test.assertValueEqual(orbit ? overlap : exit, owner.fixture(ids), "Explicit self receives exactly one handoff");
            var after = joined.start(id);
            test.assertTrue(after.anchorMode() == VfxPayloads.ANCHOR_WORLD && after.anchorEntityId() == -1
                    && after.startGameTime() == before.startGameTime() && after.expiresAtGameTime() == before.expiresAtGameTime()
                    && pose.equals(after.anchorPose()) && java.util.Objects.equals(config, after.orbit())
                    && after.history().equals(List.of(VfxPayloads.Control.setParam(id, now, "scale", 2))),
                    "New watcher receives the authoritative clock, pose and pre-turn history");
            test.assertValueEqual(orbit ? List.of(after) : List.of(after, turn), newOnly,
                    "New watcher receives Start before subsequent controls");
        } finally {
            VfxServerRuntime.stop(id);
        }
    }

    private static void historyOverflow(GameTestHelper test) {
        var level = test.getLevel();
        var chunk = level.getChunkAt(test.absolutePos(BlockPos.ZERO));
        var pos = chunk.getPos();
        var anchor = VfxAnchor.world(level, pos.getMiddleBlockX(), 64, pos.getMiddleBlockZ(), 0, 0);
        long id = VfxServerRuntime.start(Identifier.parse("runrender:void_orb_drop"), anchor);
        long tick = level.getGameTime();
        var history = new ArrayList<VfxPayloads.Control>();
        try {
            test.assertTrue(VfxServerRuntime.setParam(id, "scale", 2), "Server accepts the persistent parameter");
            history.add(VfxPayloads.Control.setParam(id, tick, "scale", 2));
            for (int i = 1; i <= VfxPayloads.MAX_HISTORY; i++) {
                String signal = "pulse_" + i;
                test.assertTrue(VfxServerRuntime.signal(id, signal, null), "Server accepts the transient signal");
                history.add(VfxPayloads.Control.signal(id, tick, signal, null));
                if (history.size() < VfxPayloads.MAX_HISTORY - 1) continue;

                var late = new Viewer(level, "LateHistory" + history.size(), ChunkTrackingView.of(pos, 2));
                EventHooks.fireChunkSent(late.player, chunk, level);
                var start = late.start(id);
                test.assertValueEqual(List.of(start), late.fixture(List.of(id)), "One Start for this instance");
                test.assertTrue(start.startGameTime() == tick && !start.params().containsKey("scale"),
                        "Start preserves the original clock and does not move the update into initial parameters");
                var expected = new ArrayList<>(history);
                if (expected.size() > VfxPayloads.MAX_HISTORY) expected.remove(1);
                test.assertValueEqual(expected, start.history(), "Decoded replay at " + history.size() + " controls");
            }
        } finally {
            VfxServerRuntime.stop(id);
        }
        test.succeed();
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
            var roster = roster(level.getChunkSource().chunkMap);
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
                test.assertValueEqual(List.of(VfxPayloads.Control.stop(fixed), pos), leaving.fixture(instances),
                        "Only the static instance stops for the departing watcher, before Forget");
                test.assertTrue(staying.fixture(instances).isEmpty(), "No stop for the other watcher");
                VfxServerRuntime.setParam(fixed, "scale", 2);
                var param = VfxPayloads.Control.setParam(fixed, level.getGameTime(), "scale", 2);
                test.assertValueEqual(List.of(param), staying.fixture(instances), "Other watcher keeps receiving updates");

                leaving.received.clear();
                leaving.player.setChunkTrackingView(view);
                EventHooks.fireChunkSent(leaving.player, chunk, level);
                var resumed = leaving.start(fixed);
                test.assertTrue(initial.startGameTime() == resumed.startGameTime() && resumed.history().equals(List.of(param)),
                        "Watching again restores the original clock and missed controls");
                leaving.received.clear();
                drop.invoke(null, leaving.player, neighbor);
                test.assertValueEqual(List.of(VfxPayloads.Control.stop(moving), neighbor), leaving.fixture(instances),
                        "A moving VFX belongs to its current chunk");

                leaving.received.clear();
                leaving.chunkSender.markChunkPendingToSend(chunk);
                drop.invoke(null, leaving.player, pos);
                test.assertTrue(leaving.fixture(instances).isEmpty(), "An unsent chunk needs neither STOP nor Forget");
                leaving.accepting = false;
                EventHooks.fireChunkUnWatch(leaving.player, pos, level);
                test.assertTrue(leaving.fixture(instances).isEmpty(), "No STOP when the listener is closing");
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
