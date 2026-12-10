package dev.runrender.runtime.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Map;

/** Server-side /vfx commands syncing RunRender effects to all nearby tracking players. */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class VfxServerCommands {
    private VfxServerCommands() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var spawn = Commands.literal("spawn")
                .then(Commands.argument("effect", IdentifierArgument.id())
                        .executes(ctx -> spawnWorld(ctx.getSource(), IdentifierArgument.getId(ctx, "effect"), ""))
                        .then(Commands.argument("phase", StringArgumentType.word())
                                .executes(ctx -> spawnWorld(
                                        ctx.getSource(),
                                        IdentifierArgument.getId(ctx, "effect"),
                                        StringArgumentType.getString(ctx, "phase")))));

        var attach = Commands.literal("attach")
                .then(Commands.argument("target", EntityArgument.entity())
                        .then(Commands.argument("effect", IdentifierArgument.id())
                                .executes(ctx -> attachEntity(
                                        ctx.getSource(),
                                        EntityArgument.getEntity(ctx, "target"),
                                        IdentifierArgument.getId(ctx, "effect"),
                                        0))
                                .then(Commands.literal("eyes")
                                        .executes(ctx -> attachEntity(
                                                ctx.getSource(),
                                                EntityArgument.getEntity(ctx, "target"),
                                                IdentifierArgument.getId(ctx, "effect"),
                                                1)))
                                .then(Commands.literal("hand")
                                        .executes(ctx -> attachEntity(
                                                ctx.getSource(),
                                                EntityArgument.getEntity(ctx, "target"),
                                                IdentifierArgument.getId(ctx, "effect"),
                                                2)))
                                .then(Commands.literal("offhand")
                                        .executes(ctx -> attachEntity(
                                                ctx.getSource(),
                                                EntityArgument.getEntity(ctx, "target"),
                                                IdentifierArgument.getId(ctx, "effect"),
                                                3)))));

        var decal = Commands.literal("decal")
                .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 8.0))
                        .executes(ctx -> spawnDecal(ctx.getSource(), DoubleArgumentType.getDouble(ctx, "radius"), "crater"))
                        .then(Commands.argument("style", StringArgumentType.word())
                                .executes(ctx -> spawnDecal(ctx.getSource(),
                                        DoubleArgumentType.getDouble(ctx, "radius"),
                                        StringArgumentType.getString(ctx, "style")))));

        var debris = Commands.literal("debris")
                .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 6.0))
                        .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 48))
                                .executes(ctx -> spawnDebris(ctx.getSource(),
                                        DoubleArgumentType.getDouble(ctx, "radius"),
                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count")))));

        var tether = Commands.literal("tether")
                .then(Commands.argument("source", EntityArgument.entity())
                        .then(Commands.argument("target", EntityArgument.entity())
                                .executes(ctx -> spawnTether(ctx.getSource(),
                                        EntityArgument.getEntity(ctx, "source"),
                                        EntityArgument.getEntity(ctx, "target"), "chain"))
                                .then(Commands.argument("style", StringArgumentType.word())
                                        .executes(ctx -> spawnTether(ctx.getSource(),
                                                EntityArgument.getEntity(ctx, "source"),
                                                EntityArgument.getEntity(ctx, "target"),
                                                StringArgumentType.getString(ctx, "style"))))));

        var trail = Commands.literal("trail")
                .executes(ctx -> spawnTrail(ctx.getSource(), ctx.getSource().getEntityOrException(), "slash", 0.65))
                .then(Commands.argument("target", EntityArgument.entity())
                        .executes(ctx -> spawnTrail(ctx.getSource(), EntityArgument.getEntity(ctx, "target"), "slash", 0.65))
                        .then(Commands.argument("style", StringArgumentType.word())
                                .executes(ctx -> spawnTrail(ctx.getSource(),
                                        EntityArgument.getEntity(ctx, "target"),
                                        StringArgumentType.getString(ctx, "style"), 0.65))
                                .then(Commands.argument("duration", DoubleArgumentType.doubleArg(0.15, 4.0))
                                        .executes(ctx -> spawnTrail(ctx.getSource(),
                                                EntityArgument.getEntity(ctx, "target"),
                                                StringArgumentType.getString(ctx, "style"),
                                                DoubleArgumentType.getDouble(ctx, "duration"))))));

        var signal = Commands.literal("signal")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> signalAll(ctx.getSource(), StringArgumentType.getString(ctx, "name"))));

        var param = Commands.literal("param")
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("value", DoubleArgumentType.doubleArg())
                                        .executes(ctx -> setParam(
                                                ctx.getSource(),
                                                LongArgumentType.getLong(ctx, "id"),
                                                StringArgumentType.getString(ctx, "name"),
                                                DoubleArgumentType.getDouble(ctx, "value"))))));

        var stop = Commands.literal("stop")
                .executes(ctx -> stopAll(ctx.getSource()))
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                        .executes(ctx -> stopOne(ctx.getSource(), LongArgumentType.getLong(ctx, "id"))));

        dispatcher.register(
                Commands.literal("vfx")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(spawn).then(attach).then(decal).then(debris).then(tether).then(trail)
                        .then(signal).then(param).then(stop));
    }

    private static int spawnWorld(CommandSourceStack source, Identifier effect, String phase) {
        Vec3 pos = source.getPosition();
        float yaw = 0f;
        float pitch = 0f;
        if (source.getEntity() instanceof Entity caster) {
            yaw = caster.getYRot();
            double yawRad = Math.toRadians(yaw);
            Vec3 horizontalForward = new Vec3(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
            pos = caster.getEyePosition().add(horizontalForward.scale(3.2));
            pitch = 0.0f;
        }
        String isolated = phase == null || phase.isBlank() ? null : phase;
        long id = VfxServerRuntime.start(
                effect,
                VfxAnchor.world(source.getLevel(), pos.x, pos.y, pos.z, yaw, pitch),
                isolated,
                isolated != null,
                Map.of(),
                12.0);
        source.sendSuccess(() -> Component.literal("Synced VFX #" + id + ": " + effect), false);
        return (int) id;
    }

    private static int attachEntity(CommandSourceStack source, Entity target, Identifier effect, int mode) {
        VfxAnchor anchor = switch (mode) {
            case 1 -> VfxAnchor.entityEyes(target);
            case 2 -> VfxAnchor.entityHand(target, false);
            case 3 -> VfxAnchor.entityHand(target, true);
            default -> VfxAnchor.entity(target);
        };
        long id = VfxServerRuntime.start(effect, anchor);
        source.sendSuccess(() -> Component.literal("Attached VFX #" + id + " -> " + target.getName().getString()), false);
        return (int) id;
    }

    private static int spawnDecal(CommandSourceStack source, double radius, String rawStyle) {
        Vec3 pos = source.getPosition();
        String s = rawStyle == null ? "crater" : rawStyle.toLowerCase(java.util.Locale.ROOT);
        byte style = switch (s) {
            case "rune", "arcane" -> dev.runrender.runtime.network.EnginePayloads.DECAL_ARCANE_RUNE;
            case "frost", "ice" -> dev.runrender.runtime.network.EnginePayloads.DECAL_FROST_CRACK;
            default -> dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER;
        };
        int tint = switch (style) {
            case dev.runrender.runtime.network.EnginePayloads.DECAL_ARCANE_RUNE -> 0xFF5EE8DF;
            case dev.runrender.runtime.network.EnginePayloads.DECAL_FROST_CRACK -> 0xFF8CEEFF;
            default -> 0xFFFFA84D;
        };
        WorldVfxCues.sendTerrainImpact(source.getLevel(), pos.x, pos.y, pos.z,
                (float) radius, 0, style, tint, 6.0f, 0.0f, 1.0f, 0.0f);
        source.sendSuccess(() -> Component.literal("Spawned terrain decal (" + s + ", r=" + radius + ")"), false);
        return 1;
    }

    private static int spawnDebris(CommandSourceStack source, double radius, int count) {
        Vec3 pos = source.getPosition();
        WorldVfxCues.sendTerrainImpact(source.getLevel(), pos.x, pos.y, pos.z,
                (float) radius, count, dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER,
                0xFFFFA84D, 3.0f, 0.0f, 1.0f, 0.0f);
        source.sendSuccess(() -> Component.literal("Spawned " + count + " 3D block debris chunks (r=" + radius + ")"), false);
        return count;
    }

    private static int spawnTether(CommandSourceStack source, Entity a, Entity b, String rawStyle) {
        String s = rawStyle == null ? "chain" : rawStyle.toLowerCase(java.util.Locale.ROOT);
        byte style = switch (s) {
            case "lightning", "arc", "shock" -> dev.runrender.runtime.network.EnginePayloads.TETHER_LIGHTNING;
            case "bind", "arcane", "helix" -> dev.runrender.runtime.network.EnginePayloads.TETHER_ARCANE_BIND;
            default -> dev.runrender.runtime.network.EnginePayloads.TETHER_CHAIN_ENERGY;
        };
        int primary = style == dev.runrender.runtime.network.EnginePayloads.TETHER_ARCANE_BIND ? 0xFFB86BFF : 0xFF64E8FF;
        WorldVfxCues.sendDynamicTether(source.getLevel(), 0L, a.getId(), b.getId(),
                a.getBoundingBox().getCenter(), b.getBoundingBox().getCenter(),
                primary, 0xFFF2FDFF, 0.08f, 0.55f, 5.0f, style);
        source.sendSuccess(() -> Component.literal("Spawned dynamic 3D tether (" + s + "): "
                + a.getName().getString() + " <-> " + b.getName().getString()), false);
        return 1;
    }

    private static int spawnTrail(CommandSourceStack source, Entity target, String rawStyle, double durationSec) {
        String s = rawStyle == null ? "slash" : rawStyle.toLowerCase(java.util.Locale.ROOT);
        byte style = switch (s) {
            case "reverse", "rev", "back" -> dev.runrender.runtime.network.EnginePayloads.TRAIL_SLASH_REVERSE;
            case "thrust", "stab" -> dev.runrender.runtime.network.EnginePayloads.TRAIL_THRUST;
            default -> dev.runrender.runtime.network.EnginePayloads.TRAIL_SLASH_ARC;
        };
        WorldVfxCues.sendWeaponTrail(target, false, 0xFF64E8FF, 0xFFF5FDFF,
                1.85f, (float) durationSec, style);
        source.sendSuccess(() -> Component.literal("Spawned 3D weapon trail (" + s + ", " + durationSec + "s) on "
                + target.getName().getString()), false);
        return 1;
    }

    private static int signalAll(CommandSourceStack source, String signalName) {
        int count = VfxServerRuntime.signalAll(signalName);
        source.sendSuccess(() -> Component.literal("Signaled '" + signalName + "' to " + count + " synced effects"), false);
        return count;
    }

    private static int setParam(CommandSourceStack source, long id, String name, double value) {
        boolean ok = VfxServerRuntime.setParam(id, name, value);
        if (!ok) {
            source.sendFailure(Component.literal("No active synced VFX #" + id));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Updated #" + id + " " + name + "=" + value), false);
        return 1;
    }

    private static int stopOne(CommandSourceStack source, long id) {
        boolean ok = VfxServerRuntime.stop(id);
        if (!ok) {
            source.sendFailure(Component.literal("No active synced VFX #" + id));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stopped synced VFX #" + id), false);
        return 1;
    }

    private static int stopAll(CommandSourceStack source) {
        int count = VfxServerRuntime.stopAll();
        source.sendSuccess(() -> Component.literal("Stopped " + count + " synced VFX effects"), false);
        return count;
    }
}
