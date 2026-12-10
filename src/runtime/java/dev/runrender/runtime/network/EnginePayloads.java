package dev.runrender.runtime.network;

import dev.runrender.engine.definition.CatalogLimits;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.runtime.client.EngineClientState;
import dev.runrender.runtime.server.EngineServerRuntime;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Network payloads connecting client skill input/switching/HUD with the authoritative server Skill Engine. */
public final class EnginePayloads {
    private EnginePayloads() {}

    public enum InputAction {
        PRESS,
        RELEASE,
        CANCEL
    }

    public record SkillInput(String skillId, InputAction action, int correlationId) implements CustomPacketPayload {
        public static final Type<SkillInput> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_skill_input"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SkillInput> STREAM_CODEC =
                StreamCodec.of(SkillInput::encode, SkillInput::decode);

        public SkillInput {
            skillId = skillId == null ? "" : skillId;
            if (action == null) throw new IllegalArgumentException("action is required");
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void encode(RegistryFriendlyByteBuf buf, SkillInput msg) {
            buf.writeUtf(msg.skillId, 128);
            buf.writeEnum(msg.action);
            buf.writeVarInt(msg.correlationId);
        }

        private static SkillInput decode(RegistryFriendlyByteBuf buf) {
            return new SkillInput(buf.readUtf(128), buf.readEnum(InputAction.class), buf.readVarInt());
        }
    }

    public record SelectSkill(String skillId) implements CustomPacketPayload {
        public static final Type<SelectSkill> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_select_skill"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SelectSkill> STREAM_CODEC =
                StreamCodec.of((buf, msg) -> buf.writeUtf(msg.skillId, 128),
                        buf -> new SelectSkill(buf.readUtf(128)));

        public SelectSkill {
            skillId = skillId == null ? "" : skillId;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SkillOption(
            String skillId,
            String displayName,
            double energyCost,
            int cooldownTicks,
            int maxCharges,
            boolean requiresHoldAction
    ) {
        public SkillOption(
                String skillId,
                String displayName,
                double energyCost,
                int cooldownTicks,
                int maxCharges
        ) {
            this(skillId, displayName, energyCost, cooldownTicks, maxCharges, false);
        }

        public SkillOption {
            skillId = skillId == null ? "" : skillId;
            displayName = displayName == null ? "" : displayName;
            cooldownTicks = Math.max(0, cooldownTicks);
            maxCharges = Math.max(1, maxCharges);
        }
    }

    public record SkillCatalogSync(java.util.List<SkillOption> skills) implements CustomPacketPayload {
        public static final Type<SkillCatalogSync> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_skill_catalog"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SkillCatalogSync> STREAM_CODEC =
                StreamCodec.of(SkillCatalogSync::encode, SkillCatalogSync::decode);

        public SkillCatalogSync {
            if (skills != null) CatalogLimits.checkedSkillCount(skills.size());
            skills = skills == null ? java.util.List.of() : java.util.List.copyOf(skills);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void encode(RegistryFriendlyByteBuf buf, SkillCatalogSync msg) {
            buf.writeVarInt(msg.skills.size());
            for (SkillOption opt : msg.skills) {
                buf.writeUtf(opt.skillId(), CatalogLimits.MAX_OPTION_CHARS);
                buf.writeUtf(opt.displayName(), CatalogLimits.MAX_OPTION_CHARS);
                buf.writeDouble(opt.energyCost());
                buf.writeVarInt(opt.cooldownTicks());
                buf.writeVarInt(opt.maxCharges());
                buf.writeBoolean(opt.requiresHoldAction());
            }
        }

        private static SkillCatalogSync decode(RegistryFriendlyByteBuf buf) {
            int n = CatalogLimits.checkedSkillCount(buf.readVarInt());
            var list = new java.util.ArrayList<SkillOption>(n);
            for (int i = 0; i < n; i++) {
                list.add(new SkillOption(
                        buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
                        buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
                        buf.readDouble(),
                        buf.readVarInt(),
                        buf.readVarInt(),
                        buf.readBoolean()
                ));
            }
            return new SkillCatalogSync(list);
        }
    }

    public record CycleSkill(int delta) implements CustomPacketPayload {
        public static final Type<CycleSkill> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_cycle_skill"));

        public static final StreamCodec<RegistryFriendlyByteBuf, CycleSkill> STREAM_CODEC =
                StreamCodec.of((buf, msg) -> buf.writeVarInt(msg.delta), buf -> new CycleSkill(buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record HudSync(
            String activeSkillId,
            String displayName,
            int cooldownRemainingTicks,
            int cooldownTotalTicks,
            int chargeHeldTicks,
            int minChargeTicks,
            int maxChargeTicks,
            boolean charging,
            double energy,
            double maxEnergy,
            String feedbackKey,
            int selectedIndex,
            int totalSkills,
            int chargesAvailable,
            int maxCharges,
            int recastRemainingTicks,
            double shieldPotency,
            int comboStep,
            long comboExpiresServerTick,
            String activeSustainedSkillId,
            boolean channeling,
            int controlLockMask,
            long controlLockExpiresServerTick,
            int controlLockDurationTicks
    ) implements CustomPacketPayload {
        public static final Type<HudSync> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_hud_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, HudSync> STREAM_CODEC =
                StreamCodec.of(HudSync::encode, HudSync::decode);

        public HudSync {
            activeSkillId = activeSkillId == null ? "" : activeSkillId;
            displayName = displayName == null ? "" : displayName;
            feedbackKey = feedbackKey == null ? "" : feedbackKey;
            maxCharges = Math.max(1, maxCharges);
            chargesAvailable = Math.clamp(chargesAvailable, 0, maxCharges);
            recastRemainingTicks = Math.max(0, recastRemainingTicks);
            shieldPotency = Double.isFinite(shieldPotency) ? Math.max(0.0, shieldPotency) : 0.0;
            comboStep = Math.max(0, comboStep);
            comboExpiresServerTick = Math.max(0L, comboExpiresServerTick);
            activeSustainedSkillId = activeSustainedSkillId == null ? "" : activeSustainedSkillId;
            controlLockMask = Math.max(0, controlLockMask);
            controlLockExpiresServerTick = Math.max(0L, controlLockExpiresServerTick);
            controlLockDurationTicks = Math.max(0, controlLockDurationTicks);
        }

        public HudSync(
                String activeSkillId, String displayName,
                int cooldownRemainingTicks, int cooldownTotalTicks,
                int chargeHeldTicks, int minChargeTicks, int maxChargeTicks,
                boolean charging, double energy, double maxEnergy, String feedbackKey,
                int selectedIndex, int totalSkills,
                int chargesAvailable, int maxCharges, int recastRemainingTicks,
                double shieldPotency
        ) {
            this(activeSkillId, displayName, cooldownRemainingTicks, cooldownTotalTicks,
                    chargeHeldTicks, minChargeTicks, maxChargeTicks, charging, energy, maxEnergy,
                    feedbackKey, selectedIndex, totalSkills, chargesAvailable, maxCharges, recastRemainingTicks,
                    shieldPotency, 0, 0L, "", false, 0, 0L, 0);
        }

        public HudSync(
                String activeSkillId, String displayName,
                int cooldownRemainingTicks, int cooldownTotalTicks,
                int chargeHeldTicks, int minChargeTicks, int maxChargeTicks,
                boolean charging, double energy, double maxEnergy, String feedbackKey,
                int selectedIndex, int totalSkills,
                int chargesAvailable, int maxCharges, int recastRemainingTicks
        ) {
            this(activeSkillId, displayName, cooldownRemainingTicks, cooldownTotalTicks,
                    chargeHeldTicks, minChargeTicks, maxChargeTicks, charging, energy, maxEnergy,
                    feedbackKey, selectedIndex, totalSkills, chargesAvailable, maxCharges, recastRemainingTicks, 0.0);
        }

        public HudSync(
                String activeSkillId, String displayName,
                int cooldownRemainingTicks, int cooldownTotalTicks,
                int chargeHeldTicks, int minChargeTicks, int maxChargeTicks,
                boolean charging, double energy, double maxEnergy, String feedbackKey,
                int selectedIndex, int totalSkills
        ) {
            this(activeSkillId, displayName, cooldownRemainingTicks, cooldownTotalTicks,
                    chargeHeldTicks, minChargeTicks, maxChargeTicks, charging, energy, maxEnergy,
                    feedbackKey, selectedIndex, totalSkills, 1, 1, 0);
        }

        public HudSync(
                String activeSkillId, String displayName,
                int cooldownRemainingTicks, int cooldownTotalTicks,
                int chargeHeldTicks, int minChargeTicks, int maxChargeTicks,
                boolean charging, double energy, double maxEnergy, String feedbackKey
        ) {
            this(activeSkillId, displayName, cooldownRemainingTicks, cooldownTotalTicks,
                    chargeHeldTicks, minChargeTicks, maxChargeTicks, charging, energy, maxEnergy, feedbackKey, 1, 1);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        private static void encode(RegistryFriendlyByteBuf buf, HudSync msg) {
            buf.writeUtf(msg.activeSkillId, 128);
            buf.writeUtf(msg.displayName, 128);
            buf.writeVarInt(msg.cooldownRemainingTicks);
            buf.writeVarInt(msg.cooldownTotalTicks);
            buf.writeVarInt(msg.chargeHeldTicks);
            buf.writeVarInt(msg.minChargeTicks);
            buf.writeVarInt(msg.maxChargeTicks);
            buf.writeBoolean(msg.charging);
            buf.writeDouble(msg.energy);
            buf.writeDouble(msg.maxEnergy);
            buf.writeUtf(msg.feedbackKey, 128);
            buf.writeVarInt(msg.selectedIndex);
            buf.writeVarInt(msg.totalSkills);
            buf.writeVarInt(msg.chargesAvailable);
            buf.writeVarInt(msg.maxCharges);
            buf.writeVarInt(msg.recastRemainingTicks);
            buf.writeDouble(msg.shieldPotency);
            buf.writeVarInt(msg.comboStep);
            buf.writeVarLong(msg.comboExpiresServerTick);
            buf.writeUtf(msg.activeSustainedSkillId, 128);
            buf.writeBoolean(msg.channeling);
            buf.writeVarInt(msg.controlLockMask);
            buf.writeVarLong(msg.controlLockExpiresServerTick);
            buf.writeVarInt(msg.controlLockDurationTicks);
        }

        private static HudSync decode(RegistryFriendlyByteBuf buf) {
            return new HudSync(
                    buf.readUtf(128),
                    buf.readUtf(128),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readBoolean(),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readUtf(128),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readDouble(),
                    buf.readVarInt(),
                    buf.readVarLong(),
                    buf.readUtf(128),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readVarLong(),
                    buf.readVarInt()
            );
        }
    }

    public record SkillPreviewSync(AimPreviewSpec preview) implements CustomPacketPayload {
        public static final Type<SkillPreviewSync> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_preview"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SkillPreviewSync> STREAM_CODEC =
                StreamCodec.of(SkillPreviewSync::encode, SkillPreviewSync::decode);

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }

        private static void encode(RegistryFriendlyByteBuf buf, SkillPreviewSync msg) {
            var spec = msg.preview;
            buf.writeBoolean(spec != null);
            if (spec == null) return;
            buf.writeUtf(spec.skillId(), 128);
            buf.writeEnum(spec.trajectory());
            buf.writeDouble(spec.range());
            buf.writeDouble(spec.areaRadius());
            buf.writeDouble(spec.hitRadius());
            buf.writeDouble(spec.halfAngleDeg());
            buf.writeDouble(spec.forwardOffset());
            buf.writeDouble(spec.snapDownRange());
            buf.writeBoolean(spec.allowLockOn());
            buf.writeDouble(spec.travelPerTick());
            buf.writeDouble(spec.gravityPerTick());
            buf.writeDouble(spec.arcHeight());
            buf.writeDouble(spec.hoverHeight());
            buf.writeBoolean(spec.stopAtHover());
            buf.writeDouble(spec.stepUp());
            buf.writeDouble(spec.maxDrop());
            buf.writeBoolean(spec.pierceEntities());
            buf.writeVarInt(spec.maxBounces());
            TargetFilter filter = spec.targetFilter();
            buf.writeEnum(filter.mode());
            buf.writeBoolean(filter.excludeTamed());
            buf.writeBoolean(filter.excludeAllies());
            buf.writeBoolean(filter.excludeVillagers());
            buf.writeBoolean(filter.excludeArmorStands());
            buf.writeBoolean(filter.respectPvpRule());
            buf.writeDouble(spec.wallWidth());
            buf.writeDouble(spec.wallHeight());
            CastOriginSpec origin = spec.castOrigin();
            buf.writeEnum(origin.base());
            buf.writeDouble(origin.rightOffset());
            buf.writeDouble(origin.upOffset());
            buf.writeDouble(origin.forwardOffset());
            buf.writeBoolean(origin.mirrorMainArm());
        }

        private static SkillPreviewSync decode(RegistryFriendlyByteBuf buf) {
            return new SkillPreviewSync(buf.readBoolean()
                    ? new AimPreviewSpec(
                    buf.readUtf(128),
                    buf.readEnum(AimPreviewSpec.PreviewTrajectory.class),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readDouble(), buf.readBoolean(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readBoolean(), buf.readDouble(), buf.readDouble(),
                    buf.readBoolean(), buf.readVarInt(),
                    new TargetFilter(buf.readEnum(TargetFilter.Mode.class), buf.readBoolean(), buf.readBoolean(),
                            buf.readBoolean(), buf.readBoolean(), buf.readBoolean()),
                    buf.readDouble(), buf.readDouble(),
                    new CastOriginSpec(buf.readEnum(CastOriginSpec.Base.class), buf.readDouble(),
                            buf.readDouble(), buf.readDouble(), buf.readBoolean()))
                    : null);
        }
    }

    public record SetLockTarget(int entityId) implements CustomPacketPayload {
        public static final Type<SetLockTarget> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "set_lock_target"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SetLockTarget> STREAM_CODEC =
                StreamCodec.of((buf, msg) -> buf.writeVarInt(msg.entityId), buf -> new SetLockTarget(buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LockTargetAck(int entityId) implements CustomPacketPayload {
        public static final Type<LockTargetAck> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "lock_target_ack"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LockTargetAck> STREAM_CODEC =
                StreamCodec.of((buf, msg) -> buf.writeVarInt(msg.entityId), buf -> new LockTargetAck(buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(SkillInput.TYPE, SkillInput.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer sp) {
                        EngineServerRuntime.handleInput(sp, msg);
                    }
                }));
        registrar.playToServer(CycleSkill.TYPE, CycleSkill.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer sp) {
                        EngineServerRuntime.cycleSkill(sp, msg.delta());
                    }
                }));
        registrar.playToServer(SelectSkill.TYPE, SelectSkill.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer sp) {
                        EngineServerRuntime.selectSkill(sp, msg.skillId());
                    }
                }));
        registrar.playToClient(SkillCatalogSync.TYPE, SkillCatalogSync.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applyCatalog(msg.skills())));
        registrar.playToClient(HudSync.TYPE, HudSync.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applySync(msg)));
        registrar.playToClient(SkillPreviewSync.TYPE, SkillPreviewSync.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applyPreview(msg.preview())));
        registrar.playToServer(SetLockTarget.TYPE, SetLockTarget.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer player) {
                        EngineServerRuntime.setLockTarget(player, msg.entityId());
                    }
                }));
        registrar.playToClient(LockTargetAck.TYPE, LockTargetAck.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applyLock(msg.entityId())));
    }
}
