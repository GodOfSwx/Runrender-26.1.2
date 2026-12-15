package dev.runrender.runtime.network;

import dev.runrender.engine.definition.CatalogLimits;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.client.ClientPacketHandler;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Network contract carrying deterministic VFX lifecycle and parameter updates from server to clients. */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class VfxPayloads {
    public static final byte ANCHOR_WORLD = 0;
    public static final byte ANCHOR_ENTITY = 1;
    public static final byte ANCHOR_ENTITY_EYES = 2;
    public static final byte ANCHOR_ENTITY_FIXED_YAW = 3;
    public static final byte ANCHOR_ENTITY_HAND = 4;
    public static final byte ANCHOR_ENTITY_OFFHAND = 5;

    private static final int MAX_PARAMS = 32;
    public static final int MAX_HISTORY = 64;

    private VfxPayloads() {}

    public enum ControlAction {
        SIGNAL,
        SET_PARAM,
        STOP,
        ANCHOR_POSE,
        WORLD_POSITION,
        REDIRECT,
        EXTEND,
        MOTION
    }

    public record OrbitMotion(
            double startRadius,
            double endRadius,
            double angularSpeedDegPerSec,
            double baseAngleDeg,
            double heightOffset,
            double durationSeconds
    ) {
        public OrbitMotion {
            if (!Double.isFinite(startRadius) || !Double.isFinite(endRadius)
                    || startRadius <= 0 || endRadius <= 0 || !Double.isFinite(angularSpeedDegPerSec)
                    || !Double.isFinite(baseAngleDeg) || !Double.isFinite(heightOffset)
                    || !Double.isFinite(durationSeconds) || durationSeconds <= 0) {
                throw new IllegalArgumentException("Invalid VFX orbit");
            }
        }

        static void encode(RegistryFriendlyByteBuf buf, OrbitMotion orbit) {
            buf.writeDouble(orbit.startRadius);
            buf.writeDouble(orbit.endRadius);
            buf.writeDouble(orbit.angularSpeedDegPerSec);
            buf.writeDouble(orbit.baseAngleDeg);
            buf.writeDouble(orbit.heightOffset);
            buf.writeDouble(orbit.durationSeconds);
        }

        static OrbitMotion decode(RegistryFriendlyByteBuf buf) {
            return new OrbitMotion(
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble());
        }
    }

    /** A null orbit detaches to a stationary world pose. A center freeze keeps the original epoch. */
    public record Motion(long epoch, int entityId, OrbitMotion orbit) {
        public Motion {
            if (epoch < 0 || entityId < -1 || (orbit == null && entityId != -1)) {
                throw new IllegalArgumentException("Invalid VFX motion source");
            }
        }
    }

    public record Start(
            long instanceId,
            Identifier asset,
            String isolatedPhase,
            boolean loopIsolated,
            long startGameTime,
            long expiresAtGameTime,
            byte anchorMode,
            int anchorEntityId,
            double x,
            double y,
            double z,
            float yawDeg,
            float pitchDeg,
            Map<String, Double> params,
            List<Control> history,
            double forwardOffset,
            boolean holdAtEnd,
            Control anchorPose,
            double rightOffset,
            double upOffset,
            OrbitMotion orbit
    ) implements CustomPacketPayload {
        public static final Type<Start> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx_start"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Start> STREAM_CODEC =
                StreamCodec.of(Start::encode, Start::decode);

        public Start {
            isolatedPhase = isolatedPhase == null ? "" : isolatedPhase;
            params = params == null || params.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(params));
            history = history == null ? List.of() : List.copyOf(history);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)
                    || !Double.isFinite(forwardOffset) || !Double.isFinite(rightOffset)
                    || !Double.isFinite(upOffset)) {
                throw new IllegalArgumentException("Non-finite VFX transform for instance " + instanceId);
            }
            for (Control input : history) {
                if (input.motion() != null && input.motion().epoch() < startGameTime) {
                    throw new IllegalArgumentException("VFX motion precedes start");
                }
                if (input.instanceId() != instanceId || input.action() == ControlAction.STOP
                        || input.action() == ControlAction.ANCHOR_POSE
                        || input.action() == ControlAction.WORLD_POSITION
                        || input.action() == ControlAction.EXTEND) {
                    throw new IllegalArgumentException("Invalid VFX playback history for instance " + instanceId);
                }
            }
            if (anchorPose != null && (anchorPose.instanceId() != instanceId
                    || !anchorPose.isStartAnchorState() || (anchorPose.action() == ControlAction.WORLD_POSITION
                    && anchorMode != ANCHOR_WORLD))) {
                throw new IllegalArgumentException("Invalid VFX anchor pose for instance " + instanceId);
            }
        }

        public Start(long instanceId, Identifier asset, String isolatedPhase, boolean loopIsolated,
                     long startGameTime, long expiresAtGameTime, byte anchorMode, int anchorEntityId,
                     double x, double y, double z, float yawDeg, float pitchDeg,
                     Map<String, Double> params, List<Control> history, double forwardOffset,
                     boolean holdAtEnd, Control anchorPose, double rightOffset, double upOffset) {
            this(instanceId, asset, isolatedPhase, loopIsolated, startGameTime, expiresAtGameTime,
                    anchorMode, anchorEntityId, x, y, z, yawDeg, pitchDeg, params, history,
                    forwardOffset, holdAtEnd, anchorPose, rightOffset, upOffset, null);
        }

        public Start(long instanceId, Identifier asset, String isolatedPhase, boolean loopIsolated,
                     long startGameTime, long expiresAtGameTime, byte anchorMode, int anchorEntityId,
                     double x, double y, double z, float yawDeg, float pitchDeg,
                     Map<String, Double> params, List<Control> history, double forwardOffset,
                     boolean holdAtEnd, Control anchorPose) {
            this(instanceId, asset, isolatedPhase, loopIsolated, startGameTime, expiresAtGameTime,
                    anchorMode, anchorEntityId, x, y, z, yawDeg, pitchDeg, params, history,
                    forwardOffset, holdAtEnd, anchorPose, 0.0, 0.0, null);
        }

        public Start(long instanceId, Identifier asset, String isolatedPhase, boolean loopIsolated,
                     long startGameTime, long expiresAtGameTime, byte anchorMode, int anchorEntityId,
                     double x, double y, double z, float yawDeg, float pitchDeg,
                     Map<String, Double> params, List<Control> history, double forwardOffset, boolean holdAtEnd) {
            this(instanceId, asset, isolatedPhase, loopIsolated, startGameTime, expiresAtGameTime,
                    anchorMode, anchorEntityId, x, y, z, yawDeg, pitchDeg, params, history, forwardOffset, holdAtEnd, null, 0.0, 0.0);
        }

        public Start(long instanceId, Identifier asset, String isolatedPhase, boolean loopIsolated,
                     long startGameTime, long expiresAtGameTime, byte anchorMode, int anchorEntityId,
                     double x, double y, double z, float yawDeg, float pitchDeg,
                     Map<String, Double> params, List<Control> history) {
            this(instanceId, asset, isolatedPhase, loopIsolated, startGameTime, expiresAtGameTime,
                    anchorMode, anchorEntityId, x, y, z, yawDeg, pitchDeg, params, history, 0.0, false);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void encode(RegistryFriendlyByteBuf buf, Start msg) {
            buf.writeVarLong(msg.instanceId);
            Identifier.STREAM_CODEC.encode(buf, msg.asset);
            buf.writeUtf(msg.isolatedPhase, 128);
            buf.writeBoolean(msg.loopIsolated);
            buf.writeVarLong(msg.startGameTime);
            buf.writeVarLong(msg.expiresAtGameTime);
            buf.writeByte(msg.anchorMode);
            buf.writeVarInt(msg.anchorEntityId);
            buf.writeDouble(msg.x);
            buf.writeDouble(msg.y);
            buf.writeDouble(msg.z);
            buf.writeFloat(msg.yawDeg);
            buf.writeFloat(msg.pitchDeg);
            int count = Math.min(MAX_PARAMS, msg.params.size());
            buf.writeVarInt(count);
            int written = 0;
            for (var entry : msg.params.entrySet()) {
                if (written++ >= count) break;
                buf.writeUtf(entry.getKey(), CatalogLimits.MAX_VFX_START_PARAM_CHARS);
                buf.writeDouble(entry.getValue());
            }
            int historyCount = Math.min(MAX_HISTORY, msg.history.size());
            buf.writeVarInt(historyCount);
            int startIdx = msg.history.size() - historyCount;
            for (int i = startIdx; i < msg.history.size(); i++) Control.encode(buf, msg.history.get(i));
            buf.writeDouble(msg.forwardOffset);
            buf.writeBoolean(msg.holdAtEnd);
            buf.writeBoolean(msg.anchorPose != null);
            if (msg.anchorPose != null) Control.encode(buf, msg.anchorPose);
            buf.writeDouble(msg.rightOffset);
            buf.writeDouble(msg.upOffset);
            buf.writeBoolean(msg.orbit != null);
            if (msg.orbit != null) OrbitMotion.encode(buf, msg.orbit);
        }

        private static Start decode(RegistryFriendlyByteBuf buf) {
            long id = buf.readVarLong();
            Identifier asset = Identifier.STREAM_CODEC.decode(buf);
            String phase = buf.readUtf(128);
            boolean loop = buf.readBoolean();
            long startTick = buf.readVarLong();
            long expiresAtTick = buf.readVarLong();
            byte mode = buf.readByte();
            int entityId = buf.readVarInt();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();
            float yaw = buf.readFloat();
            float pitch = buf.readFloat();
            int paramCount = buf.readVarInt();
            if (paramCount < 0 || paramCount > MAX_PARAMS) {
                throw new IllegalArgumentException("Invalid VFX parameter count " + paramCount);
            }
            Map<String, Double> params = new LinkedHashMap<>(paramCount);
            for (int i = 0; i < paramCount; i++) {
                String k = buf.readUtf(CatalogLimits.MAX_VFX_START_PARAM_CHARS);
                double v = buf.readDouble();
                params.put(k, v);
            }
            int historyCount = buf.readVarInt();
            if (historyCount < 0 || historyCount > MAX_HISTORY || historyCount > buf.readableBytes()) {
                throw new IllegalArgumentException("Invalid VFX history count " + historyCount);
            }
            List<Control> history = new ArrayList<>(historyCount);
            for (int i = 0; i < historyCount; i++) history.add(Control.decode(buf));
            return new Start(id, asset, phase, loop, startTick, expiresAtTick, mode, entityId,
                    x, y, z, yaw, pitch, params, history, buf.readDouble(), buf.readBoolean(),
                    buf.readBoolean() ? Control.decode(buf) : null, buf.readDouble(), buf.readDouble(),
                    buf.readBoolean() ? OrbitMotion.decode(buf) : null);
        }
    }

    public record Control(
            long instanceId,
            ControlAction action,
            long gameTime,
            String textArg,
            double numericArg,
            Vec3 targetPoint,
            Vec3 worldForward,
            Motion motion
    ) implements CustomPacketPayload {
        public static final Type<Control> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "vfx_control"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Control> STREAM_CODEC =
                StreamCodec.of(Control::encode, Control::decode);

        public Control(long instanceId, ControlAction action, long gameTime, String textArg, double numericArg,
                       Vec3 targetPoint, Vec3 worldForward) {
            this(instanceId, action, gameTime, textArg, numericArg, targetPoint, worldForward, null);
        }

        public Control {
            textArg = textArg == null ? "" : textArg;
            if ((action == ControlAction.MOTION) != (motion != null)
                    || motion != null && (!finite(targetPoint) || motion.epoch() > gameTime
                    || !textArg.isEmpty() || numericArg != 0
                    || (motion.orbit() != null ? worldForward != null
                    : !finite(worldForward) || worldForward.lengthSqr() < 1e-8 || !Double.isFinite(worldForward.lengthSqr())))) {
                throw new IllegalArgumentException("Invalid timed VFX motion");
            }
            if (action == ControlAction.REDIRECT && (!finite(targetPoint) || !finite(worldForward)
                    || !Double.isFinite(numericArg) || numericArg < 0 || numericArg > 1)) {
                throw new IllegalArgumentException("Invalid reflected flight pose");
            }
            if (action == ControlAction.ANCHOR_POSE && (textArg.isBlank() || !Double.isFinite(numericArg)
                    || numericArg < 0.0 || !finite(targetPoint) || !finite(worldForward)
                    || worldForward.lengthSqr() < 1e-8 || !Double.isFinite(worldForward.lengthSqr()))) {
                throw new IllegalArgumentException("Invalid VFX anchor pose");
            }
            if (action == ControlAction.WORLD_POSITION && (!finite(targetPoint) || worldForward != null)) {
                throw new IllegalArgumentException("Invalid moving world anchor");
            }
        }

        private static boolean finite(Vec3 v) {
            return v != null && Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
        }

        public static Control anchorPose(long id, long tick, Vec3 origin, Vec3 forward, String lengthParam, double length) {
            return new Control(id, ControlAction.ANCHOR_POSE, tick, lengthParam, length, origin, forward);
        }

        public static Control motion(long id, long tick, Vec3 center, Vec3 forward, Motion source) {
            return new Control(id, ControlAction.MOTION, tick, "", 0, center, forward, source);
        }

        public static Control worldPosition(long id, long tick, Vec3 origin) {
            return new Control(id, ControlAction.WORLD_POSITION, tick, "", 0, origin, null);
        }

        // Beam snapshots use SET_PARAM to carry the length while following the caster's eyes.
        private boolean isStartAnchorState() {
            return action == ControlAction.WORLD_POSITION || action == ControlAction.ANCHOR_POSE || (action == ControlAction.SET_PARAM
                    && !textArg.isBlank() && Double.isFinite(numericArg) && numericArg >= 0.0
                    && targetPoint == null && worldForward == null);
        }

        public static Control stop(long instanceId) {
            return new Control(instanceId, ControlAction.STOP, 0L, "", 0.0, null, null);
        }

        public static Control signal(long instanceId, long gameTime, String signalName, Vec3 targetPoint) {
            return signal(instanceId, gameTime, signalName, targetPoint, null);
        }

        public static Control signal(long instanceId, long gameTime, String signalName, Vec3 targetPoint,
                                     Vec3 worldForward) {
            return new Control(instanceId, ControlAction.SIGNAL, gameTime, signalName, 0.0, targetPoint, worldForward);
        }

        public static Control setParam(long instanceId, long gameTime, String name, double value) {
            return new Control(instanceId, ControlAction.SET_PARAM, gameTime, name, value, null, null);
        }

        public static Control extend(long instanceId, long expiresAtGameTime) {
            return new Control(instanceId, ControlAction.EXTEND, expiresAtGameTime, "", 0.0, null, null);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void encode(RegistryFriendlyByteBuf buf, Control msg) {
            buf.writeVarLong(msg.instanceId);
            buf.writeEnum(msg.action);
            buf.writeVarLong(msg.gameTime);
            buf.writeUtf(msg.textArg, CatalogLimits.MAX_VFX_CONTROL_CHARS);
            buf.writeDouble(msg.numericArg);
            writeOptionalVec(buf, msg.targetPoint);
            writeOptionalVec(buf, msg.worldForward);
            if (msg.action == ControlAction.MOTION) {
                buf.writeVarLong(msg.motion.epoch);
                buf.writeVarInt(msg.motion.entityId);
                buf.writeBoolean(msg.motion.orbit != null);
                if (msg.motion.orbit != null) OrbitMotion.encode(buf, msg.motion.orbit);
            }
        }

        private static Control decode(RegistryFriendlyByteBuf buf) {
            long id = buf.readVarLong();
            var action = buf.readEnum(ControlAction.class);
            long gameTime = buf.readVarLong();
            String text = buf.readUtf(CatalogLimits.MAX_VFX_CONTROL_CHARS);
            double value = buf.readDouble();
            Vec3 target = readOptionalVec(buf);
            Vec3 forward = readOptionalVec(buf);
            Motion motion = action == ControlAction.MOTION
                    ? new Motion(buf.readVarLong(), buf.readVarInt(), buf.readBoolean() ? OrbitMotion.decode(buf) : null)
                    : null;
            return new Control(id, action, gameTime, text, value, target, forward, motion);
        }

        private static void writeOptionalVec(RegistryFriendlyByteBuf buf, Vec3 vector) {
            buf.writeBoolean(vector != null);
            if (vector != null) {
                buf.writeDouble(vector.x());
                buf.writeDouble(vector.y());
                buf.writeDouble(vector.z());
            }
        }

        private static Vec3 readOptionalVec(RegistryFriendlyByteBuf buf) {
            return buf.readBoolean() ? new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()) : null;
        }
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        // Protocol 13: ordered changes of anchor motion in live controls and Start history.
        PayloadRegistrar registrar = event.registrar("13");
        registrar.playToClient(Start.TYPE, Start.STREAM_CODEC, ClientPacketHandler::handleStart);
        registrar.playToClient(Control.TYPE, Control.STREAM_CODEC, ClientPacketHandler::handleControl);
        EnginePayloads.register(registrar);
        registrar.playToClient(SkillPosePayload.TYPE, SkillPosePayload.STREAM_CODEC, ClientPacketHandler::handleSkillPose);
    }
}
