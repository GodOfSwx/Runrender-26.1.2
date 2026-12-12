package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.definition.CatalogLimits;
import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.engine.model.CatalogIds;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.AddServerReloadListenersEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Server datapack loader for {@code data/<namespace>/skills/*.json} and {@code data/runrender/skill_engine.json}.
 */
@EventBusSubscriber(modid = RunRenderMod.ID)
public final class SkillCatalog {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Identifier LISTENER_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_catalog");
    private static final Identifier ENGINE_CONFIG_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_engine.json");

    public record Snapshot(SkillSpec.EngineResourceConfig config, Map<String, SkillSpec> skills, List<String> orderedIds,
                           List<SkillSpec> globalShields, List<StatusReactionSpec> reactions,
                           Map<String, PassiveSpec> passives, List<Diagnostic> diagnostics) {
        public Snapshot(SkillSpec.EngineResourceConfig config, Map<String, SkillSpec> skills, List<String> orderedIds,
                        List<SkillSpec> globalShields, List<StatusReactionSpec> reactions,
                        List<Diagnostic> diagnostics) {
            this(config, skills, orderedIds, globalShields, reactions, Map.of(), diagnostics);
        }
        public Snapshot(SkillSpec.EngineResourceConfig config, Map<String, SkillSpec> skills, List<String> orderedIds,
                        List<SkillSpec> globalShields, List<StatusReactionSpec> reactions) {
            this(config, skills, orderedIds, globalShields, reactions, Map.of(), List.of());
        }
        public Snapshot(SkillSpec.EngineResourceConfig config, Map<String, SkillSpec> skills, List<String> orderedIds,
                        List<SkillSpec> globalShields) {
            this(config, skills, orderedIds, globalShields, List.of(), Map.of(), List.of());
        }
        public Snapshot(SkillSpec.EngineResourceConfig config, Map<String, SkillSpec> skills, List<String> orderedIds) {
            this(config, skills, orderedIds, orderedIds.stream().map(skills::get)
                    .filter(s -> s.damageImmunity().onIncomingHit() != null && s.damageImmunity().onIncomingHit().passiveAnywhere())
                    .toList(), List.of(), Map.of(), List.of());
        }
    }

    public record ReloadResult(int skillCount, List<String> errors, List<Diagnostic> diagnostics) {
        public ReloadResult(int skillCount, List<String> errors) {
            this(skillCount, errors, List.of());
        }
    }

    private static volatile Snapshot current = loadBuiltinFallback();
    private static volatile Runnable postReloadHook;

    private SkillCatalog() {}

    public static void setPostReloadAuditHook(Runnable hook) {
        postReloadHook = hook;
    }

    @SubscribeEvent
    public static void onAddReloadListeners(AddServerReloadListenersEvent event) {
        event.addListener(LISTENER_ID, new SimplePreparableReloadListener<Snapshot>() {
            @Override
            protected Snapshot prepare(ResourceManager rm, ProfilerFiller profiler) {
                Snapshot candidate = loadFromResources(rm, false);
                // Failing preparation also prevents partial application during a full datapack reload.
                var error = candidate.diagnostics().stream().filter(Diagnostic::isError).findFirst();
                if (error.isPresent()) throw new IllegalStateException("RunRender catalog rejected: " + error.get().format());
                return candidate;
            }

            @Override
            protected void apply(Snapshot snap, ResourceManager rm, ProfilerFiller profiler) {
                Snapshot prev = current;
                Snapshot chosen = selectSafeSnapshot(prev, snap);
                boolean keptPrevious = chosen == prev && snap != prev;
                current = chosen;
                var server = ServerLifecycleHooks.getCurrentServer();
                if (!keptPrevious) {
                    if (server != null && !server.isSameThread()) {
                        server.execute(() -> EngineServerRuntime.onCatalogReloaded(server, chosen.config()));
                    } else {
                        EngineServerRuntime.onCatalogReloaded(server, chosen.config());
                    }
                    LOGGER.info("Loaded {} RunRender skills (default={}, maxEnergy={})",
                            chosen.skills().size(), chosen.config().defaultSkill(), chosen.config().maxEnergy());
                } else {
                    LOGGER.warn("Kept previous active RunRender skill catalog ({} skills) because reloaded datapack had errors",
                            prev.skills().size());
                }
                Runnable hook = postReloadHook;
                if (hook != null) hook.run();
            }
        });
    }

    public static SkillSpec.EngineResourceConfig config() {
        return current.config();
    }

    public static Map<String, SkillSpec> all() {
        return current.skills();
    }

    public static List<String> orderedIds() {
        return current.orderedIds();
    }

    public static List<SkillSpec> globalShields() {
        return current.globalShields();
    }

    public static List<StatusReactionSpec> reactions() {
        return current.reactions();
    }

    public static Map<String, PassiveSpec> passives() {
        return current.passives();
    }

    public static PassiveSpec getPassive(String id) {
        if (id == null || id.isBlank()) return null;
        return current.passives().get(CatalogIds.qualify(id));
    }

    public static List<Diagnostic> lastDiagnostics() {
        return current.diagnostics();
    }

    public static SkillSpec get(String id) {
        if (id == null || id.isBlank()) return defaultSkill();
        return current.skills().get(normalizeId(id));
    }

    /** Reloads skill_engine.json and {@code data/<namespace>/skills/*.json} in-place without requiring a full vanilla /reload. */
    public static ReloadResult reloadFromServer(MinecraftServer server) {
        if (server == null) {
            List<Diagnostic> unavailable = List.of(new Diagnostic(
                    Diagnostic.Severity.ERROR, "<server>", "$", "Server is unavailable"));
            return new ReloadResult(current.skills().size(), List.of("Server is unavailable"), unavailable);
        }
        Snapshot prev = current;
        Snapshot snap = loadFromResources(server.getResourceManager(), true);
        return applyManualReload(snap, prev.skills().size(), () -> {
            current = snap;
            if (!server.isSameThread()) {
                server.execute(() -> EngineServerRuntime.onCatalogReloaded(server, snap.config()));
            } else {
                EngineServerRuntime.onCatalogReloaded(server, snap.config());
            }
            Runnable hook = postReloadHook;
            if (hook != null) hook.run();
        });
    }

    static ReloadResult applyManualReload(Snapshot snap, int previousCount, Runnable publishAndNotify) {
        List<String> errors = snap.diagnostics().stream().filter(Diagnostic::isError).map(Diagnostic::format).toList();
        if (!errors.isEmpty()) {
            LOGGER.warn("Rejected RunRender catalog ({} errors); keeping {} active skills", errors.size(), previousCount);
            return new ReloadResult(previousCount, errors, snap.diagnostics());
        }
        publishAndNotify.run();
        LOGGER.info("Reloaded {} RunRender skills ({} warnings)", snap.skills().size(), snap.diagnostics().size());
        return new ReloadResult(snap.skills().size(), List.of(), snap.diagnostics());
    }

    static boolean hasErrors(Snapshot snap) {
        if (snap == null) return true;
        for (Diagnostic d : snap.diagnostics()) {
            if (d.isError()) return true;
        }
        return false;
    }

    /** Preserves an active non-empty catalog when a reload candidate contains validation/parse errors. */
    static Snapshot selectSafeSnapshot(Snapshot active, Snapshot candidate) {
        if (candidate == null) return active;
        if (hasErrors(candidate) && active != null && !active.skills().isEmpty()) {
            return active;
        }
        return candidate;
    }

    /**
     * Compiles and validates datapack skills directly from the server {@link ResourceManager}
     * without altering the active runtime {@link #current} snapshot.
     */
    public static List<Diagnostic> validateFromServer(MinecraftServer server, String filterSkillId) {
        if (server == null) {
            return List.of(new Diagnostic(Diagnostic.Severity.ERROR, "<server>", "$", "Server is unavailable"));
        }
        List<Diagnostic> diags = new ArrayList<>();
        var budget = new CatalogLimits.ReadBudget();
        SkillSpec.EngineResourceConfig cfg = readEngineConfig(server.getResourceManager(), diags, budget);
        var result = compileBundleFromResources(server.getResourceManager(), cfg, diags, budget);
        String target = (filterSkillId == null || filterSkillId.isBlank() || "all".equalsIgnoreCase(filterSkillId.trim()))
                ? null : normalizeId(filterSkillId.trim());
        if (target == null) {
            return Collections.unmodifiableList(diags);
        }
        List<Diagnostic> filtered = new ArrayList<>();
        for (Diagnostic d : diags) {
            if (target.equals(d.skillId())) {
                filtered.add(d);
            }
        }
        if (filtered.isEmpty()
                && !result.compiledSkills().containsKey(target)
                && !result.reactions().containsKey(target)
                && !result.passives().containsKey(target)) {
            filtered.add(new Diagnostic(Diagnostic.Severity.ERROR, target, "$",
                    "Skill/reaction/passive '" + target + "' was not found in datapack resources"));
        }
        return Collections.unmodifiableList(filtered);
    }

    public static SkillSpec defaultSkill() {
        SkillSpec s = current.skills().get(current.config().defaultSkill());
        if (s != null) return s;
        return current.skills().values().stream().findFirst().orElse(null);
    }

    public static String normalizeId(String raw) {
        if (raw == null || raw.isBlank()) return current.config().defaultSkill();
        return CatalogIds.qualify(raw);
    }

    private static Snapshot loadFromResources(ResourceManager rm, boolean preserveExistingOnEmpty) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        var budget = new CatalogLimits.ReadBudget();
        SkillSpec.EngineResourceConfig config = readEngineConfig(rm, diagnostics, budget);
        var bundle = compileBundleFromResources(rm, config, diagnostics, budget);

        Map<String, SkillSpec> skills = new LinkedHashMap<>();
        for (var entry : bundle.compiledSkills().entrySet()) {
            skills.put(entry.getKey(), entry.getValue().spec());
        }
        List<StatusReactionSpec> reactionList = List.copyOf(bundle.reactions().values());
        Map<String, PassiveSpec> passiveMap = Collections.unmodifiableMap(new LinkedHashMap<>(bundle.passives()));

        if (skills.isEmpty()) {
            if (preserveExistingOnEmpty && !current.skills().isEmpty()) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, "<catalog>", "$",
                        "Reload produced 0 valid skills; preserving previous active catalog (" + current.skills().size() + " skills)"));
                // Leave the candidate empty: applyManualReload rejects it without replacing current.
            }
            Snapshot fallback = loadBuiltinFallback();
            return snapshotOf(config, new LinkedHashMap<>(fallback.skills()), reactionList,
                    passiveMap, Collections.unmodifiableList(diagnostics));
        }
        return snapshotOf(config, skills, reactionList, passiveMap, Collections.unmodifiableList(diagnostics));
    }

    private static SkillSpec.EngineResourceConfig readEngineConfig(ResourceManager rm, List<Diagnostic> diagnosticsOut, CatalogLimits.ReadBudget budget) {
        SkillSpec.EngineResourceConfig config = SkillSpec.EngineResourceConfig.DEFAULT;
        Optional<Resource> cfgRes = rm.getResource(ENGINE_CONFIG_ID);
        if (cfgRes.isPresent()) {
            try (var stream = cfgRes.get().open()) {
                budget.reserveFiles(1);
                config = SkillJsonReader.parseEngineConfig(budget.readJson(stream));
            } catch (Exception ex) {
                LOGGER.warn("Failed to parse {}: {}", ENGINE_CONFIG_ID, ex.getMessage());
                diagnosticsOut.add(new Diagnostic(Diagnostic.Severity.ERROR, "skill_engine", "$", ex.getMessage()));
            }
        }
        return config;
    }

    private static SkillPreprocessor.CompileBundleResult compileBundleFromResources(
            ResourceManager rm, SkillSpec.EngineResourceConfig config, List<Diagnostic> diagnosticsOut, CatalogLimits.ReadBudget budget
    ) {
        Map<String, String> rawSkills = readJsonFolder(rm, "skills", diagnosticsOut, budget);
        Map<String, String> rawReactions = readJsonFolder(rm, "skill_reactions", diagnosticsOut, budget);
        Map<String, String> rawPassives = readJsonFolder(rm, "skill_passives", diagnosticsOut, budget);

        var bundle = SkillPreprocessor.compileBundle(rawSkills, rawReactions, rawPassives, config);
        for (Diagnostic d : bundle.diagnostics()) {
            if (d.isError()) {
                LOGGER.warn("Validation error {}: {}", d.skillId(), d.format());
            } else {
                LOGGER.info("Validation warning {}: {}", d.skillId(), d.format());
            }
            diagnosticsOut.add(d);
        }
        return bundle;
    }

    private static Map<String, String> readJsonFolder(
            ResourceManager rm, String folder, List<Diagnostic> diagnosticsOut, CatalogLimits.ReadBudget budget
    ) {
        String prefix = folder + "/";
        Map<String, String> out = new LinkedHashMap<>();
        Map<Identifier, Resource> raw = rm.listResources(folder, id -> id.getPath().endsWith(".json"));
        try {
            budget.reserveFiles(raw.size());
        } catch (java.io.IOException ex) {
            diagnosticsOut.add(new Diagnostic(Diagnostic.Severity.ERROR, folder, "$", ex.getMessage()));
            return out;
        }
        List<Identifier> keys = new ArrayList<>(raw.keySet());
        keys.sort(Comparator.comparing(Identifier::toString));
        for (Identifier resId : keys) {
            String path = resId.getPath();
            String trimmed = path.substring(prefix.length(), path.length() - ".json".length());
            String entryId = resId.getNamespace() + ":" + trimmed;
            try (var stream = raw.get(resId).open()) {
                out.put(entryId, budget.readJson(stream));
            } catch (Exception ex) {
                LOGGER.warn("Failed to read {} datapack {}: {}", folder, resId, ex.getMessage());
                diagnosticsOut.add(new Diagnostic(Diagnostic.Severity.ERROR, entryId, "$",
                        "Failed to read file: " + ex.getMessage()));
            }
        }
        return out;
    }

    private static Snapshot loadBuiltinFallback() {
        SkillSpec.EngineResourceConfig cfg = SkillSpec.EngineResourceConfig.DEFAULT;
        try (var s = SkillCatalog.class.getResourceAsStream("/data/runrender/skill_engine.json")) {
            if (s != null) {
                cfg = SkillJsonReader.parseEngineConfig(new String(s.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
        return snapshotOf(cfg, Map.of(), List.of());
    }

    private static Snapshot snapshotOf(
            SkillSpec.EngineResourceConfig cfg,
            Map<String, SkillSpec> rawSkills,
            List<StatusReactionSpec> reactions
    ) {
        return snapshotOf(cfg, rawSkills, reactions, Map.of(), List.of());
    }

    private static Snapshot snapshotOf(
            SkillSpec.EngineResourceConfig cfg,
            Map<String, SkillSpec> rawSkills,
            List<StatusReactionSpec> reactions,
            Map<String, PassiveSpec> passives,
            List<Diagnostic> diagnostics
    ) {
        List<String> order = new ArrayList<>();
        if (rawSkills.containsKey(cfg.defaultSkill())) {
            order.add(cfg.defaultSkill());
        }
        List<String> rest = new ArrayList<>();
        for (String id : rawSkills.keySet()) {
            if (!id.equals(cfg.defaultSkill())) rest.add(id);
        }
        Collections.sort(rest);
        order.addAll(rest);

        Map<String, SkillSpec> orderedMap = new LinkedHashMap<>();
        for (String id : order) orderedMap.put(id, rawSkills.get(id));
        List<SkillSpec> shields = order.stream().map(orderedMap::get)
                .filter(s -> s.damageImmunity().onIncomingHit() != null && s.damageImmunity().onIncomingHit().passiveAnywhere())
                .toList();
        return new Snapshot(cfg, Collections.unmodifiableMap(orderedMap), Collections.unmodifiableList(order),
                shields, reactions, passives, diagnostics);
    }
}
