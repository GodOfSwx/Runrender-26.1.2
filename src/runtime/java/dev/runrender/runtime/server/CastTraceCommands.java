package dev.runrender.runtime.server;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.runrender.engine.model.SkillSpec;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Private, opt-in trace: an explicit real /skill cast, never the next unrelated player input. */
final class CastTraceCommands {
    private CastTraceCommands() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("trace")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("cast")
                        .then(Commands.argument("skill", IdentifierArgument.id())
                                .executes(c -> cast(c.getSource(), IdentifierArgument.getId(c, "skill").toString(), 0.75))
                                .then(Commands.argument("chargeSeconds", DoubleArgumentType.doubleArg(0, 10))
                                        .executes(c -> cast(c.getSource(), IdentifierArgument.getId(c, "skill").toString(),
                                                DoubleArgumentType.getDouble(c, "chargeSeconds"))))))
                .then(Commands.literal("show").executes(c -> show(c.getSource(), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, CastTrace.LIMIT / CastTrace.PAGE))
                                .executes(c -> show(c.getSource(), IntegerArgumentType.getInteger(c, "page")))))
                .then(Commands.literal("clear").executes(c -> clear(c.getSource())));
    }

    private static int cast(CommandSourceStack source, String id, double seconds) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return fail(source, "Requires a player.");
        SkillSpec spec = SkillCatalog.get(id);
        if (spec == null) return fail(source, "Unknown skill: " + id);
        EngineServerState st = EngineServerRuntime.state(player.level().getServer());
        long now = player.level().getGameTime();
        if (st.trace != null && !st.trace.expired(now) && !st.trace.owner.equals(player.getUUID())) {
            return fail(source, "Another player owns the current trace.");
        }
        var trace = new CastTrace(player.getUUID(), spec.id(), now);
        st.trace = trace;
        st.tracedWindup = null;
        var before = st.pendingWindups.get(trace.owner);
        trace.dispatching = true;
        trace.event(now, "cast " + id + " chargeSeconds=" + seconds);
        boolean ok;
        try {
            ok = EngineServerRuntime.castDirect(player, spec, seconds);
        } finally {
            trace.dispatching = false;
        }
        var after = st.pendingWindups.get(trace.owner);
        if (ok && !trace.bound() && after != null && after != before) {
            st.tracedWindup = after;
            trace.event(now, "windup until tick " + after.releaseTick());
        }
        if (!ok) trace.stop("cast rejected");
        source.sendSuccess(() -> Component.literal("Trace " + trace.status() + ": /skill trace show"), false);
        return ok ? 1 : 0;
    }

    private static int show(CommandSourceStack source, int page) {
        if (!(source.getEntity() instanceof ServerPlayer p)) return fail(source, "Requires a player.");
        var trace = EngineServerRuntime.state(p.level().getServer()).trace;
        if (trace == null || !trace.owner.equals(p.getUUID())) return fail(source, "No trace for this player.");
        if (page > trace.pages()) return fail(source, "No such trace page.");
        source.sendSuccess(() -> Component.literal(trace.skill + ": " + trace.status() + " (" + page + "/" + trace.pages() + ")"), false);
        for (var line : trace.page(page)) source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }

    private static int clear(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer p)) return fail(source, "Requires a player.");
        var st = EngineServerRuntime.state(p.level().getServer());
        if (st.trace == null || !st.trace.owner.equals(p.getUUID())) return fail(source, "No trace for this player.");
        st.clearTrace();
        source.sendSuccess(() -> Component.literal("Trace cleared."), false);
        return 1;
    }

    private static int fail(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal(message));
        return 0;
    }
}
