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
            buf.writeUtf(msg.skillId, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeEnum(msg.action);
            buf.writeVarInt(msg.correlationId);
        }

        private static SkillInput decode(RegistryFriendlyByteBuf buf) {
            return new SkillInput(buf.readUtf(CatalogLimits.MAX_OPTION_CHARS), buf.readEnum(InputAction.class), buf.readVarInt());
        }
    }

    public record SelectSkill(String skillId) implements CustomPacketPayload {
        public static final Type<SelectSkill> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_select_skill"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SelectSkill> STREAM_CODEC =
                StreamCodec.of((buf, msg) -> buf.writeUtf(msg.skillId, CatalogLimits.MAX_OPTION_CHARS),
                        buf -> new SelectSkill(buf.readUtf(CatalogLimits.MAX_OPTION_CHARS)));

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
            boolean requiresHoldAction,
            boolean dynamicEnergyCost,
            boolean dynamicCooldown
    ) {
        private static final int HOLD = 1;
        private static final int DYNAMIC_ENERGY = 2;
        private static final int DYNAMIC_COOLDOWN = 4;

        public SkillOption(String skillId, String displayName, double energyCost, int cooldownTicks,
                           int maxCharges, boolean requiresHoldAction) {
            this(skillId, displayName, energyCost, cooldownTicks, maxCharges, requiresHoldAction, false, false);
        }

        private int flags() {
            return (requiresHoldAction ? HOLD : 0) | (dynamicEnergyCost ? DYNAMIC_ENERGY : 0)
                    | (dynamicCooldown ? DYNAMIC_COOLDOWN : 0);
        }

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
                buf.writeDouble(Double.isFinite(opt.energyCost()) ? opt.energyCost() : 0.0);
                buf.writeVarInt(opt.cooldownTicks());
                buf.writeVarInt(opt.maxCharges());
                buf.writeByte(opt.flags());
            }
        }

        private static SkillCatalogSync decode(RegistryFriendlyByteBuf buf) {
            int n = CatalogLimits.checkedSkillCount(buf.readVarInt());
            var list = new java.util.ArrayList<SkillOption>(n);
            for (int i = 0; i < n; i++) {
                String id = buf.readUtf(CatalogLimits.MAX_OPTION_CHARS);
                String name = buf.readUtf(CatalogLimits.MAX_OPTION_CHARS);
                double cost = buf.readDouble();
                int cooldown = buf.readVarInt();
                int charges = buf.readVarInt();
                int flags = buf.readUnsignedByte();
                list.add(new SkillOption(id, name, cost, cooldown, charges,
                        (flags & SkillOption.HOLD) != 0, (flags & SkillOption.DYNAMIC_ENERGY) != 0,
                        (flags & SkillOption.DYNAMIC_COOLDOWN) != 0));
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
            buf.writeUtf(msg.activeSkillId, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeUtf(msg.displayName, CatalogLimits.MAX_OPTION_CHARS);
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
            buf.writeUtf(msg.activeSustainedSkillId, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeBoolean(msg.channeling);
            buf.writeVarInt(msg.controlLockMask);
            buf.writeVarLong(msg.controlLockExpiresServerTick);
            buf.writeVarInt(msg.controlLockDurationTicks);
        }

        private static HudSync decode(RegistryFriendlyByteBuf buf) {
            return new HudSync(
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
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
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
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
            buf.writeUtf(spec.skillId(), CatalogLimits.MAX_OPTION_CHARS);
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
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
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

    public static final byte MODE_INSTANT = 0;
    public static final byte MODE_CHARGE = 1;
    public static final byte MODE_CHANNEL = 2;
    public static final byte MODE_TOGGLE = 3;
    public static final byte MODE_COMBO = 4;

    public static final int STATUS_STUN_BIT = 1;
    public static final int STATUS_SILENCE_BIT = 2;
    public static final int STATUS_ROOT_BIT = 4;

    public static final byte TOAST_REACTION = 0;
    public static final byte TOAST_PASSIVE = 1;
    public static final byte TOAST_WALL_SLAM = 2;
    public static final byte TOAST_OVERKILL = 3;

    public static final int VISUAL_FROST_BIT = 1;
    public static final int VISUAL_SHOCK_BIT = 2;
    public static final int VISUAL_SHIELD_BIT = 4;
    public static final int VISUAL_BURN_BIT = 8;
    public static final int VISUAL_STUN_BIT = 16;
    public static final int VISUAL_MARK_BIT = 32;

    public static final int MAX_DOCK_ACTIVE_SLOTS = 7;
    public static final int MAX_DOCK_PASSIVE_SLOTS = 10;

    public record ActiveSlotHud(
            String skillId,
            String displayName,
            byte castMode,
            double energyCost,
            int cooldownRemainingTicks,
            int cooldownTotalTicks,
            int chargesAvailable,
            int maxCharges,
            long recastExpiresServerTick,
            int comboStep,
            int comboTotalSteps,
            long comboExpiresServerTick,
            boolean sustaining
    ) {
        public ActiveSlotHud {
            skillId = skillId == null ? "" : skillId;
            displayName = displayName == null ? "" : displayName;
            energyCost = Double.isFinite(energyCost) ? Math.max(0.0, energyCost) : 0.0;
            cooldownRemainingTicks = Math.max(0, cooldownRemainingTicks);
            cooldownTotalTicks = Math.max(0, cooldownTotalTicks);
            maxCharges = Math.max(1, maxCharges);
            chargesAvailable = Math.clamp(chargesAvailable, 0, maxCharges);
            recastExpiresServerTick = Math.max(0L, recastExpiresServerTick);
            comboStep = Math.max(0, comboStep);
            comboTotalSteps = Math.max(0, comboTotalSteps);
            comboExpiresServerTick = Math.max(0L, comboExpiresServerTick);
        }

        private static void encode(RegistryFriendlyByteBuf buf, ActiveSlotHud s) {
            buf.writeUtf(s.skillId, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeUtf(s.displayName, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeByte(s.castMode);
            buf.writeDouble(s.energyCost);
            buf.writeVarInt(s.cooldownRemainingTicks);
            buf.writeVarInt(s.cooldownTotalTicks);
            buf.writeVarInt(s.chargesAvailable);
            buf.writeVarInt(s.maxCharges);
            buf.writeVarLong(s.recastExpiresServerTick);
            buf.writeVarInt(s.comboStep);
            buf.writeVarInt(s.comboTotalSteps);
            buf.writeVarLong(s.comboExpiresServerTick);
            buf.writeBoolean(s.sustaining);
        }

        private static ActiveSlotHud decode(RegistryFriendlyByteBuf buf) {
            return new ActiveSlotHud(
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS), buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
                    buf.readByte(), buf.readDouble(),
                    buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readVarLong(), buf.readVarInt(), buf.readVarInt(), buf.readVarLong(),
                    buf.readBoolean());
        }
    }

    public record PassiveSlotHud(
            String passiveId,
            String displayName,
            int icdRemainingTicks,
            int icdTotalTicks
    ) {
        public PassiveSlotHud {
            passiveId = passiveId == null ? "" : passiveId;
            displayName = displayName == null ? "" : displayName;
            icdRemainingTicks = Math.max(0, icdRemainingTicks);
            icdTotalTicks = Math.max(0, icdTotalTicks);
        }

        private static void encode(RegistryFriendlyByteBuf buf, PassiveSlotHud p) {
            buf.writeUtf(p.passiveId, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeUtf(p.displayName, CatalogLimits.MAX_OPTION_CHARS);
            buf.writeVarInt(p.icdRemainingTicks);
            buf.writeVarInt(p.icdTotalTicks);
        }

        private static PassiveSlotHud decode(RegistryFriendlyByteBuf buf) {
            return new PassiveSlotHud(buf.readUtf(CatalogLimits.MAX_OPTION_CHARS),
                    buf.readUtf(CatalogLimits.MAX_OPTION_CHARS), buf.readVarInt(), buf.readVarInt());
        }
    }

    public record DockSync(
            java.util.List<ActiveSlotHud> activeSlots,
            int selectedIndex,
            int windowOffset,
            int totalSkills,
            java.util.List<PassiveSlotHud> passives,
            int statusFlags
    ) implements CustomPacketPayload {
        public static final Type<DockSync> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_dock_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DockSync> STREAM_CODEC =
                StreamCodec.of(DockSync::encode, DockSync::decode);

        public DockSync {
            activeSlots = activeSlots == null ? java.util.List.of() : java.util.List.copyOf(activeSlots);
            passives = passives == null ? java.util.List.of() : java.util.List.copyOf(passives);
            selectedIndex = Math.max(0, selectedIndex);
            windowOffset = Math.max(0, windowOffset);
            totalSkills = Math.max(0, totalSkills);
            statusFlags = Math.max(0, statusFlags);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }

        private static void encode(RegistryFriendlyByteBuf buf, DockSync msg) {
            int ac = Math.min(MAX_DOCK_ACTIVE_SLOTS, msg.activeSlots.size());
            buf.writeVarInt(ac);
            for (int i = 0; i < ac; i++) ActiveSlotHud.encode(buf, msg.activeSlots.get(i));
            buf.writeVarInt(msg.selectedIndex);
            buf.writeVarInt(msg.windowOffset);
            buf.writeVarInt(msg.totalSkills);
            int pc = Math.min(MAX_DOCK_PASSIVE_SLOTS, msg.passives.size());
            buf.writeVarInt(pc);
            for (int i = 0; i < pc; i++) PassiveSlotHud.encode(buf, msg.passives.get(i));
            buf.writeVarInt(msg.statusFlags);
        }

        private static DockSync decode(RegistryFriendlyByteBuf buf) {
            int ac = Math.clamp(buf.readVarInt(), 0, MAX_DOCK_ACTIVE_SLOTS);
            var active = new java.util.ArrayList<ActiveSlotHud>(ac);
            for (int i = 0; i < ac; i++) active.add(ActiveSlotHud.decode(buf));
            int selIdx = buf.readVarInt();
            int winOff = buf.readVarInt();
            int total = buf.readVarInt();
            int pc = Math.clamp(buf.readVarInt(), 0, MAX_DOCK_PASSIVE_SLOTS);
            var pass = new java.util.ArrayList<PassiveSlotHud>(pc);
            for (int i = 0; i < pc; i++) pass.add(PassiveSlotHud.decode(buf));
            int flags = buf.readVarInt();
            return new DockSync(active, selIdx, winOff, total, pass, flags);
        }
    }

    public record CombatToast(byte kind, String idOrKey, double numericValue) implements CustomPacketPayload {
        public static final Type<CombatToast> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "engine_combat_toast"));

        public static final StreamCodec<RegistryFriendlyByteBuf, CombatToast> STREAM_CODEC =
                StreamCodec.of(
                        (buf, msg) -> {
                            buf.writeByte(msg.kind);
                            buf.writeUtf(msg.idOrKey, CatalogLimits.MAX_OPTION_CHARS);
                            buf.writeDouble(Double.isFinite(msg.numericValue) ? msg.numericValue : 0.0);
                        },
                        buf -> new CombatToast(buf.readByte(), buf.readUtf(CatalogLimits.MAX_OPTION_CHARS), buf.readDouble()));

        public CombatToast {
            idOrKey = idOrKey == null ? "" : idOrKey;
            numericValue = Double.isFinite(numericValue) ? numericValue : 0.0;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static final byte DECAL_NONE = 0;
    public static final byte DECAL_CRATER = 1;
    public static final byte DECAL_ARCANE_RUNE = 2;
    public static final byte DECAL_FROST_CRACK = 3;

    public static final byte TETHER_CHAIN_ENERGY = 0;
    public static final byte TETHER_LIGHTNING = 1;
    public static final byte TETHER_ARCANE_BIND = 2;

    public static final byte TRAIL_SLASH_ARC = 0;
    public static final byte TRAIL_THRUST = 1;
    public static final byte TRAIL_SLASH_REVERSE = 2;

    public record EntityStatusVisuals(int entityId, int visualMask) implements CustomPacketPayload {
        public static final Type<EntityStatusVisuals> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "entity_status_visuals"));

        public static final StreamCodec<RegistryFriendlyByteBuf, EntityStatusVisuals> STREAM_CODEC =
                StreamCodec.of(
                        (buf, msg) -> {
                            buf.writeVarInt(msg.entityId);
                            buf.writeVarInt(msg.visualMask);
                        },
                        buf -> new EntityStatusVisuals(buf.readVarInt(), buf.readVarInt()));

        public EntityStatusVisuals {
            visualMask = Math.max(0, visualMask);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * Terrain-conforming ground decal and/or real-block-texture 3D debris eruption cue.
     */
    public record TerrainImpact(
            double x, double y, double z,
            float radius,
            int debrisCount,
            byte decalStyle,
            int tintArgb,
            float durationSec,
            float dirX, float dirY, float dirZ
    ) implements CustomPacketPayload {
        public static final Type<TerrainImpact> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "terrain_impact"));

        public static final StreamCodec<RegistryFriendlyByteBuf, TerrainImpact> STREAM_CODEC =
                StreamCodec.of(
                        (buf, msg) -> {
                            buf.writeDouble(msg.x);
                            buf.writeDouble(msg.y);
                            buf.writeDouble(msg.z);
                            buf.writeFloat(msg.radius);
                            buf.writeVarInt(msg.debrisCount);
                            buf.writeByte(msg.debrisCount >= 0 ? msg.decalStyle : DECAL_NONE);
                            buf.writeInt(msg.tintArgb);
                            buf.writeFloat(msg.durationSec);
                            buf.writeFloat(msg.dirX);
                            buf.writeFloat(msg.dirY);
                            buf.writeFloat(msg.dirZ);
                        },
                        buf -> new TerrainImpact(
                                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                buf.readFloat(), buf.readVarInt(), buf.readByte(),
                                buf.readInt(), buf.readFloat(),
                                buf.readFloat(), buf.readFloat(), buf.readFloat()));

        public TerrainImpact {
            radius = Math.clamp(Float.isFinite(radius) ? radius : 1.0f, 0.35f, 12.0f);
            debrisCount = Math.clamp(debrisCount, 0, 48);
            durationSec = Math.clamp(Float.isFinite(durationSec) ? durationSec : 1.5f, 0.15f, 30.0f);
            if (!Float.isFinite(dirX)) dirX = 0.0f;
            if (!Float.isFinite(dirY)) dirY = 1.0f;
            if (!Float.isFinite(dirZ)) dirZ = 0.0f;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * Articulated 3D weapon-swing ribbon trail attached directly to an entity's live hand & blade tip.
     */
    public record WeaponTrailCue(
            int entityId,
            boolean offHand,
            int primaryArgb,
            int edgeArgb,
            float length,
            float durationSec,
            byte style
    ) implements CustomPacketPayload {
        public static final Type<WeaponTrailCue> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "weapon_trail_cue"));

        public static final StreamCodec<RegistryFriendlyByteBuf, WeaponTrailCue> STREAM_CODEC =
                StreamCodec.of(
                        (buf, msg) -> {
                            buf.writeVarInt(msg.entityId);
                            buf.writeBoolean(msg.offHand);
                            buf.writeInt(msg.primaryArgb);
                            buf.writeInt(msg.edgeArgb);
                            buf.writeFloat(msg.length);
                            buf.writeFloat(msg.durationSec);
                            buf.writeByte(msg.style);
                        },
                        buf -> new WeaponTrailCue(
                                buf.readVarInt(), buf.readBoolean(),
                                buf.readInt(), buf.readInt(),
                                buf.readFloat(), buf.readFloat(), buf.readByte()));

        public WeaponTrailCue {
            length = Math.clamp(Float.isFinite(length) ? length : 1.55f, 0.45f, 4.5f);
            durationSec = Math.clamp(Float.isFinite(durationSec) ? durationSec : 0.45f, 0.10f, 5.0f);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * Dynamic 2-endpoint 3D catenary/helical/lightning tether between two live entities or world points.
     * Pass {@code durationSec <= 0} with a matching {@code tetherId} to stop an active tether early.
     */
    public record DynamicTetherCue(
            long tetherId,
            int sourceEntityId,
            int targetEntityId,
            double sx, double sy, double sz,
            double tx, double ty, double tz,
            int primaryArgb,
            int coreArgb,
            float radius,
            float sag,
            float durationSec,
            byte style
    ) implements CustomPacketPayload {
        public static final Type<DynamicTetherCue> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic_tether_cue"));

        public static final StreamCodec<RegistryFriendlyByteBuf, DynamicTetherCue> STREAM_CODEC =
                StreamCodec.of(
                        (buf, msg) -> {
                            buf.writeVarLong(msg.tetherId);
                            buf.writeVarInt(msg.sourceEntityId);
                            buf.writeVarInt(msg.targetEntityId);
                            buf.writeDouble(msg.sx);
                            buf.writeDouble(msg.sy);
                            buf.writeDouble(msg.sz);
                            buf.writeDouble(msg.tx);
                            buf.writeDouble(msg.ty);
                            buf.writeDouble(msg.tz);
                            buf.writeInt(msg.primaryArgb);
                            buf.writeInt(msg.coreArgb);
                            buf.writeFloat(msg.radius);
                            buf.writeFloat(msg.sag);
                            buf.writeFloat(msg.durationSec);
                            buf.writeByte(msg.style);
                        },
                        buf -> new DynamicTetherCue(
                                buf.readVarLong(), buf.readVarInt(), buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                buf.readInt(), buf.readInt(),
                                buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readByte()));

        public DynamicTetherCue {
            radius = Math.clamp(Float.isFinite(radius) ? radius : 0.08f, 0.02f, 0.65f);
            sag = Math.clamp(Float.isFinite(sag) ? sag : 0.45f, -2.0f, 4.0f);
            durationSec = Math.clamp(Float.isFinite(durationSec) ? durationSec : 0.0f, 0.0f, 30.0f);
        }

        public static DynamicTetherCue stop(long tetherId) {
            return new DynamicTetherCue(tetherId, -1, -1, 0, 0, 0, 0, 0, 0, 0, 0, 0.05f, 0.0f, 0.0f, TETHER_CHAIN_ENERGY);
        }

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
        registrar.playToClient(DockSync.TYPE, DockSync.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applyDock(msg)));
        registrar.playToClient(CombatToast.TYPE, CombatToast.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> EngineClientState.applyCombatToast(msg)));
        registrar.playToClient(EntityStatusVisuals.TYPE, EntityStatusVisuals.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> dev.runrender.runtime.client.ClientEntityStatusVisuals.apply(msg.entityId(), msg.visualMask())));
        registrar.playToClient(TerrainImpact.TYPE, TerrainImpact.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> dev.runrender.runtime.client.ClientTerrainEffects.onTerrainImpact(msg)));
        registrar.playToClient(WeaponTrailCue.TYPE, WeaponTrailCue.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> dev.runrender.runtime.client.ClientEntityAttachedVfx.onWeaponTrail(msg)));
        registrar.playToClient(DynamicTetherCue.TYPE, DynamicTetherCue.STREAM_CODEC, (msg, ctx) ->
                ctx.enqueueWork(() -> dev.runrender.runtime.client.ClientEntityAttachedVfx.onDynamicTether(msg)));
    }
}
