package dev.runrender.runtime.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Server commands (/skill ...) for inspecting, selecting, casting, and testing data-driven skills. */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class SkillCommands {
    private SkillCommands() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var list = Commands.literal("list").executes(ctx -> listSkills(ctx.getSource()));

        var cast = Commands.literal("cast")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> castSelected(ctx.getSource(), 0.75))
                .then(Commands.argument("skill", IdentifierArgument.id())
                        .executes(ctx -> castSkill(ctx.getSource(), IdentifierArgument.getId(ctx, "skill").toString(), 0.75))
                        .then(Commands.argument("chargeSeconds", DoubleArgumentType.doubleArg(0.0, 10.0))
                                .executes(ctx -> castSkill(
                                        ctx.getSource(),
                                        IdentifierArgument.getId(ctx, "skill").toString(),
                                        DoubleArgumentType.getDouble(ctx, "chargeSeconds")))));

        var select = Commands.literal("select")
                .then(Commands.argument("skill", StringArgumentType.greedyString())
                        .executes(ctx -> selectSkill(ctx.getSource(), StringArgumentType.getString(ctx, "skill"))));

        var energy = Commands.literal("energy")
                .then(Commands.literal("refill")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .executes(ctx -> refillEnergy(ctx.getSource())))
                .then(Commands.literal("get").executes(ctx -> getEnergy(ctx.getSource())));

        var cooldown = Commands.literal("cooldown")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("reset").executes(ctx -> resetCooldowns(ctx.getSource())));

        var reload = Commands.literal("reload")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> reloadSkills(ctx.getSource()));

        var validate = Commands.literal("validate")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> validateSkills(ctx.getSource(), "all"))
                .then(Commands.argument("skill", StringArgumentType.greedyString())
                        .executes(ctx -> validateSkills(ctx.getSource(), StringArgumentType.getString(ctx, "skill"))));

        var inspect = Commands.literal("inspect")
                .executes(ctx -> inspectSelected(ctx.getSource()))
                .then(Commands.argument("skill", StringArgumentType.greedyString())
                        .executes(ctx -> inspectSkill(ctx.getSource(), StringArgumentType.getString(ctx, "skill"))));

        var passive = Commands.literal("passive")
                .then(Commands.literal("list")
                        .executes(ctx -> listPassivesForSource(ctx.getSource(), null))
                        .then(Commands.argument("target", EntityArgument.player())
                                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                                .executes(ctx -> listPassivesForSource(ctx.getSource(), EntityArgument.getPlayer(ctx, "target")))))
                .then(Commands.literal("grant")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(Commands.argument("passive", StringArgumentType.greedyString())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(SkillCatalog.passives().keySet(), b))
                                        .executes(ctx -> modifyPassiveGrants(
                                                ctx.getSource(),
                                                EntityArgument.getPlayers(ctx, "targets"),
                                                StringArgumentType.getString(ctx, "passive"),
                                                true)))))
                .then(Commands.literal("revoke")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(Commands.argument("passive", StringArgumentType.greedyString())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(SkillCatalog.passives().keySet(), b))
                                        .executes(ctx -> modifyPassiveGrants(
                                                ctx.getSource(),
                                                EntityArgument.getPlayers(ctx, "targets"),
                                                StringArgumentType.getString(ctx, "passive"),
                                                false)))));

        dispatcher.register(
                Commands.literal("skill").then(list).then(inspect).then(reload).then(validate)
                        .then(CastTraceCommands.command()).then(cast).then(select).then(energy).then(cooldown).then(passive));
    }

    private static int listSkills(CommandSourceStack source) {
        var all = SkillCatalog.all();
        if (all.isEmpty()) {
            source.sendFailure(Component.literal("No RunRender skills loaded."));
            return 0;
        }
        for (SkillSpec s : all.values()) {
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "- %s [%s/%d] cd=%dt cost=%.0f dmg=%.1f..%.1f range=%.1f",
                    s.id(), s.entryStage().motion().getClass().getSimpleName(), s.stages().size(),
                    s.cooldownTicks(), s.energyCost(),
                    s.summaryDamageMin(), s.summaryDamageMax(), s.summaryRange())), false);
        }
        return all.size();
    }

    private static int castSelected(CommandSourceStack source, double chargeSeconds) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("/skill cast requires a player"));
            return 0;
        }
        String skillId = EngineServerRuntime.getSelectedSkillId(player.getUUID());
        return castSkill(source, skillId, chargeSeconds);
    }

    private static int castSkill(CommandSourceStack source, String rawSkillId, double chargeSeconds) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("/skill cast requires a player"));
            return 0;
        }
        SkillSpec spec = SkillCatalog.get(rawSkillId);
        if (spec == null) {
            source.sendFailure(Component.literal("Unknown skill: " + rawSkillId));
            return 0;
        }
        boolean ok = EngineServerRuntime.castDirect(player, spec, chargeSeconds);
        if (ok) {
            source.sendSuccess(() -> Component.literal("Cast skill: " + spec.id()), false);
            return 1;
        }
        return 0;
    }

    private static int selectSkill(CommandSourceStack source, String rawSkillId) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        if (!EngineServerRuntime.selectSkill(player, rawSkillId)) {
            source.sendFailure(Component.literal("Unknown skill: " + rawSkillId));
            return 0;
        }
        String resolved = EngineServerRuntime.getSelectedSkillId(player.getUUID());
        source.sendSuccess(() -> Component.literal("Selected skill: " + resolved), false);
        return 1;
    }

    private static int refillEnergy(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        EngineServerRuntime.refillEnergy(player);
        source.sendSuccess(() -> Component.literal("Skill energy refilled."), false);
        return 1;
    }

    private static int getEnergy(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        double cur = EngineServerRuntime.currentEnergy(player.getUUID(), player.level().getGameTime());
        double max = EngineServerRuntime.maxEnergy();
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "Energy: %.1f / %.1f", cur, max)), false);
        return 1;
    }

    private static int resetCooldowns(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        EngineServerRuntime.resetCooldowns(player);
        source.sendSuccess(() -> Component.literal("Skill cooldowns reset."), false);
        return 1;
    }

    private static int reloadSkills(CommandSourceStack source) {
        SkillCatalog.ReloadResult res = SkillCatalog.reloadFromServer(source.getServer());
        int errs = 0;
        int warns = 0;
        for (Diagnostic d : res.diagnostics()) {
            if (d.isError()) errs++;
            else warns++;
        }
        if (errs == 0 && warns == 0) {
            source.sendSuccess(() -> Component.literal(
                    "Reloaded " + res.skillCount() + " RunRender skills."), true);
            return Math.max(1, res.skillCount());
        }
        if (errs == 0) {
            int warnCount = warns;
            source.sendSuccess(() -> Component.literal(
                    "Reloaded " + res.skillCount() + " RunRender skills with " + warnCount + " warning(s):"), true);
            for (Diagnostic d : res.diagnostics()) {
                source.sendSuccess(() -> Component.literal("  " + d.format()), false);
            }
            return Math.max(1, res.skillCount());
        }
        int errCount = errs;
        int warnCount = warns;
        source.sendFailure(Component.literal(
                "Reload rejected; keeping " + res.skillCount() + " active skills. " + errCount + " error(s), " + warnCount + " warning(s):"));
        for (Diagnostic d : res.diagnostics()) {
            source.sendFailure(Component.literal("  " + d.format()));
        }
        return 0;
    }

    private static int validateSkills(CommandSourceStack source, String filter) {
        List<Diagnostic> diags = SkillCatalog.validateFromServer(source.getServer(), filter);
        int errs = 0;
        int warns = 0;
        for (Diagnostic d : diags) {
            if (d.isError()) errs++;
            else warns++;
        }
        if (errs == 0 && warns == 0) {
            source.sendSuccess(() -> Component.literal(
                    "Validated cleanly (" + filter + "): 0 error(s), 0 warning(s)."), false);
            return 1;
        }
        if (errs == 0) {
            int warnCount = warns;
            source.sendSuccess(() -> Component.literal(
                    "Validated (" + filter + "): 0 error(s), " + warnCount + " warning(s):"), false);
            for (Diagnostic d : diags) {
                source.sendSuccess(() -> Component.literal("  " + d.format()), false);
            }
            return 1;
        }
        int errCount = errs;
        int warnCount = warns;
        source.sendFailure(Component.literal(
                "Validation failed (" + filter + "): " + errCount + " error(s), " + warnCount + " warning(s):"));
        for (Diagnostic d : diags) {
            source.sendFailure(Component.literal("  " + d.format()));
        }
        return 0;
    }

    private static int inspectSelected(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("/skill inspect <id> requires a skill id on console"));
            return 0;
        }
        return inspectSkill(source, EngineServerRuntime.getSelectedSkillId(player.getUUID()));
    }

    private static int inspectSkill(CommandSourceStack source, String rawSkillId) {
        SkillSpec spec = SkillCatalog.get(rawSkillId);
        if (spec == null) {
            source.sendFailure(Component.literal("Unknown skill: " + rawSkillId));
            return 0;
        }
        List<String> lines = formatInspectLines(spec);
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return spec.stages().size();
    }

    static List<String> formatInspectLines(SkillSpec s) {
        List<String> lines = new ArrayList<>();
        lines.add(String.format(Locale.ROOT,
                "[skill] %s (stages=%d cd=%dt cost=%.1f charges=%d vfx=%s)",
                s.id(), s.stages().size(), s.cooldownTicks(), s.energyCost(), s.maxCharges(), s.vfx().asset()));
        lines.add(String.format(Locale.ROOT,
                "  origin=%s recast=%s target=%s dmg=%.1f..%.1f range=%.1f",
                s.resolvedCastOrigin().base(),
                s.recast().enabled() ? (s.recast().minDelayTicks() + ".." + s.recast().windowTicks() + "t") : "off",
                s.targetFilter(),
                s.summaryDamageMin(), s.summaryDamageMax(), s.summaryRange()));
        List<SkillStageSpec> stages = s.stages();
        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec st = stages.get(i);
            DetectorSpec det = st.detector();
            CadenceSpec cad = st.cadence();
            StageEffectSpec fx = st.effects();
            lines.add(String.format(Locale.ROOT,
                    "  [%d] %s | motion=%s(r=%.1f) | det=%s(r=%.1f,a=%.0f) | cad=%s(tot=%dt,int=%dt) | fx=dmg[%.1f..%.1f] kb=%.2f pull=%.2f | tr=%s",
                    i, st.id(), st.motion().getClass().getSimpleName(), st.motion().summaryRange(),
                    det.shape(), det.radius(), det.halfAngleDeg(),
                    cad.mode(), cad.totalTicks(), cad.intervalTicks(),
                    fx.minDamage(), fx.maxDamage(), fx.knockbackStrength(), fx.pullStrength(),
                    formatTransitions(st.transitions())));
        }
        return lines;
    }

    private static int modifyPassiveGrants(
            CommandSourceStack source,
            java.util.Collection<ServerPlayer> targets,
            String rawPassiveId,
            boolean grant
    ) {
        String id = SkillCatalog.normalizeId(rawPassiveId != null ? rawPassiveId.trim() : "");
        if (grant && SkillCatalog.getPassive(id) == null) {
            source.sendFailure(Component.literal("Unknown passive: " + rawPassiveId));
            return 0;
        }
        var server = source.getServer();
        EngineServerState st = EngineServerRuntime.state(server);
        int changed = 0;
        for (ServerPlayer player : targets) {
            boolean ok = grant
                    ? GrantedPassivesSavedData.grant(server, st, player.getUUID(), id)
                    : GrantedPassivesSavedData.revoke(server, st, player.getUUID(), id);
            if (ok) changed++;
        }
        int total = changed;
        if (changed == 0) {
            source.sendSuccess(() -> Component.literal((grant ? "Already granted" : "Not granted") + ": " + id), false);
        } else {
            source.sendSuccess(() -> Component.literal(
                    (grant ? "Granted" : "Revoked") + " passive " + id + " for " + total + " player(s)."), true);
        }
        return targets.size();
    }

    private static int listPassivesForSource(CommandSourceStack source, ServerPlayer explicitTarget) {
        ServerPlayer target = explicitTarget != null
                ? explicitTarget
                : (source.getEntity() instanceof ServerPlayer sp ? sp : null);
        if (target == null) {
            var loaded = SkillCatalog.passives();
            source.sendSuccess(() -> Component.literal("Loaded passives (" + loaded.size() + "): "
                    + (loaded.isEmpty() ? "(none)" : String.join(", ", loaded.keySet()))), false);
            return loaded.size();
        }
        EngineServerState st = EngineServerRuntime.state(source.getServer());
        GrantedPassivesSavedData.ensureLoaded(source.getServer(), st);
        List<String> active = new ArrayList<>();
        PassiveService.collectActivePassiveIds(st, target.getUUID(), active);
        var granted = GrantedPassivesSavedData.grantedFor(source.getServer(), st, target.getUUID());
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "Passives for %s: active=%s granted=%s",
                target.getGameProfile().name(),
                active.isEmpty() ? "[]" : active.toString(),
                granted.isEmpty() ? "[]" : granted.toString())), false);
        return active.size();
    }

    private static String formatTransitions(StageTransitions tr) {
        List<String> parts = new ArrayList<>();
        appendTr(parts, "hover", tr.onGroundHover());
        appendTr(parts, "block", tr.blockHitRoutes());
        appendTr(parts, "entity", tr.entityHitRoutes());
        appendTr(parts, "kill", tr.onKill());
        appendTr(parts, "expire", tr.expireRoutes());
        appendTr(parts, "recast", tr.onRecast());
        return parts.isEmpty() ? "-" : String.join(",", parts);
    }

    private static void appendTr(List<String> parts, String label, StageTransitions.Routes routes) {
        for (int i = 0; i < routes.branches().size(); i++) {
            var branch = routes.branches().get(i);
            appendTr(parts, routes.path(label, i) + (branch.when() == null ? "" : "?"), branch.target());
        }
    }

    private static void appendTr(List<String> parts, String label, StageTransitions.Target t) {
        if (t != null && t.isPresent()) {
            parts.add(t.vfxSignal().isBlank() ? (label + "->" + t.nextStageId()) : (label + "->" + t.nextStageId() + "(" + t.vfxSignal() + ")"));
        }
    }
}
