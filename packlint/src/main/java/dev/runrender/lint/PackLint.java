package dev.runrender.lint;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.runrender.contract.SkillVdfContracts;
import dev.runrender.contract.VdfReadBudget;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.*;
import dev.runrender.engine.model.CatalogIds;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.model.Epsilons;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Standalone single-root skill and VDF authoring check; no game or window required. */
public final class PackLint {
    private static final Set<String> DATA_KINDS = Set.of("skills", "skill_passives", "skill_reactions");
    private final VdfReadBudget vdfBudget = new VdfReadBudget();
    private final CatalogLimits.ReadBudget dataBudget = new CatalogLimits.ReadBudget();
    private final Map<String, String> skills = new LinkedHashMap<>(), passives = new LinkedHashMap<>(),
            reactions = new LinkedHashMap<>();
    private final Map<String, SkillDefinition> vdfs = new LinkedHashMap<>();
    private final Map<String, Set<String>> sources = new HashMap<>(), passiveSources = new HashMap<>(),
            reactionSources = new HashMap<>();
    private final Map<String, Boolean> singleStage = new HashMap<>();
    private final List<String> output = new ArrayList<>();
    private SkillSpec.EngineResourceConfig config = SkillSpec.EngineResourceConfig.DEFAULT;
    private int files, vdfFiles, errors;

    private PackLint() {}

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2 || (args.length == 2 && !args[1].equals("--check-pal-clips"))) {
            System.err.println("Usage: PackLint <unpacked-resource-root> [--check-pal-clips]");
            System.exit(2);
        }
        System.exit(run(Path.of(args[0]), System.out, args.length == 2));
    }

    static int run(Path root, PrintStream stdout) {
        return run(root, stdout, false);
    }

    static int run(Path root, PrintStream stdout, boolean checkPalClips) {
        PackLint lint = new PackLint();
        try {
            if (!Files.isDirectory(root)) throw new IOException("Not a pack directory: " + root);
            lint.scan(root, "data");
            lint.scan(root, "assets");
            if (lint.files == 0) throw new IOException("No RunRender JSON resources under data/ or assets/");
            var bundle = SkillPreprocessor.compileBundle(lint.skills, lint.reactions, lint.passives, lint.config);
            bundle.diagnostics().forEach(lint::compiledDiagnostic);
            var specs = bundle.compiledSkills().values().stream().map(SkillPreprocessor.SkillSpecEntry::spec).toList();
            SkillVdfContracts.check(specs, lint.vdfs).forEach(lint::compiledDiagnostic);
            SkillVdfContracts.checkPassives(bundle.passives().values(), lint.vdfs)
                    .forEach(d -> lint.compiledDiagnostic(d, lint.passiveSources));
            SkillVdfContracts.checkReactions(bundle.reactions().values(), lint.vdfs)
                    .forEach(d -> lint.compiledDiagnostic(d, lint.reactionSources));
            if (checkPalClips) lint.checkPalClips(root, specs);
        } catch (IOException | UncheckedIOException e) {
            lint.issue(true, ".", "$", e.getMessage());
        }
        Collections.sort(lint.output);
        lint.output.forEach(stdout::println);
        stdout.printf("RunRender: %d resources, %d error(s), %d warning(s)%n", lint.files, lint.errors, lint.output.size() - lint.errors);
        return lint.errors == 0 ? 0 : 1;
    }

    private void checkPalClips(Path root, List<SkillSpec> specs) {
        if (specs.stream().noneMatch(skill -> skill.animation().hasAny())) return;
        var clips = PalClipIndex.scan(root, (file, message) -> issue(false, file, "$", message));
        for (SkillSpec skill : specs) {
            checkPalClip(skill.id(), "$.animation.windup", skill.animation().windupClip(), clips);
            checkPalClip(skill.id(), "$.animation.active", skill.animation().activeClip(), clips);
        }
    }

    private void checkPalClip(String skillId, String path, String clip, Set<String> indexed) {
        if (!clip.isEmpty() && !indexed.contains(clip)) {
            compiledDiagnostic(new Diagnostic(Diagnostic.Severity.WARNING, skillId, path,
                    "PAL clip '" + clip + "' not found in this pack root (it may be supplied externally)"));
        }
    }

    private void scan(Path root, String side) throws IOException {
        Path top = root.resolve(side);
        if (!Files.isDirectory(top, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> paths = Files.walk(top)) {
            var it = paths.iterator();
            while (it.hasNext()) {
                Path file = it.next();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                String rel = root.relativize(file).toString().replace(File.separatorChar, '/');
                String[] bits = rel.split("/", 4);
                boolean engineConfig = rel.equals("data/runrender/skill_engine.json");
                if (!engineConfig && bits.length != 4) continue;
                String kind = engineConfig ? "config" : bits[2];
                boolean vdf = side.equals("assets") && kind.equals("vdf");
                if (!engineConfig && !vdf && (!side.equals("data") || !DATA_KINDS.contains(kind))) continue;
                String extension = vdf ? ".vdf.json" : ".json";
                if (!rel.endsWith(extension)) continue;
                files++;
                try {
                    if (vdf) {
                        if (++vdfFiles > VdfReadBudget.MAX_FILES) throw new IOException("Pack exceeds " + VdfReadBudget.MAX_FILES + " VDF resources");
                    } else {
                        dataBudget.reserveFiles(1);
                    }
                } catch (IOException ex) {
                    issue(true, rel, "$", ex.getMessage());
                    return;
                }
                String id = engineConfig ? "skill_engine" : bits[1] + ":" + bits[3].substring(0, bits[3].length() - extension.length());
                if (!engineConfig && (!bits[1].matches("[a-z0-9_.-]+") || !bits[3].matches("[a-z0-9_./-]+"))) {
                    issue(true, rel, "$", "Invalid resource identifier: " + id);
                    continue;
                }
                String json;
                try (var in = Files.newInputStream(file)) {
                    json = vdf ? vdfBudget.readJson(in) : dataBudget.readJson(in);
                } catch (IOException ex) {
                    issue(true, rel, "$", ex.getMessage());
                    if (vdf && vdfBudget.exhausted()) return;
                    continue;
                }
                try {
                    if (vdf) {
                        var definition = VdfJsonReader.load(json);
                        vdfs.put(id, definition);
                        checkInitialTimeLoop(rel, definition);
                        continue;
                    }
                    remember(id, rel);
                    if (engineConfig) { config = SkillJsonReader.parseEngineConfig(json); continue; }
                    if (kind.equals("skills")) skills.put(id, json);
                    else if (kind.equals("skill_passives")) passives.put(id, json);
                    else reactions.put(id, json);
                    // The existing compiler emits diagnostics by effective ID, not always by filename.
                    JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                    String effective = id;
                    if (obj.has("id") && obj.get("id").isJsonPrimitive() && obj.get("id").getAsJsonPrimitive().isString()) {
                        String alias = obj.get("id").getAsString().trim();
                        if (!alias.isEmpty()) effective = kind.equals("skills") && !alias.contains(":")
                                ? bits[1] + ":" + alias : alias;
                    }
                    if (kind.equals("skill_passives")) {
                        effective = CatalogIds.qualify(effective);
                        remember(passiveSources, effective, rel);
                    } else if (kind.equals("skill_reactions")) {
                        remember(reactionSources, effective, rel);
                    }
                    remember(effective, rel);
                    if (kind.equals("skills")) {
                        singleStage.put(effective, obj.has("stage") && !obj.has("stages"));
                    }
                } catch (RuntimeException ex) {
                    // The engine compiler reports malformed skill/reaction/passive JSON itself.
                    if (engineConfig || vdf) {
                        String path = ex instanceof VdfException err ? err.path() : "$";
                        if (!path.startsWith("$")) path = "$." + path;
                        issue(true, rel, path, ex.getMessage());
                    }
                }
            }
        }
    }

    // Default playback only: locked phase previews bypass automatic transitions.
    // Stop at any signal opportunity or positive delay instead of guessing which
    // path is taken later. Follow the first eligible TIME in declaration order.
    private void checkInitialTimeLoop(String file, SkillDefinition definition) {
        Set<String> visited = new HashSet<>();
        String phase = definition.initialPhase();
        while (visited.add(phase)) {
            String next = null;
            for (var transition : definition.phase(phase).transitions()) {
                if (transition.trigger() == SkillDefinition.TransitionTrigger.SIGNAL) return;
                if (next == null && transition.trigger() == SkillDefinition.TransitionTrigger.TIME
                        && transition.atSeconds() <= Epsilons.TIME) {
                    if (transition.atSeconds() > 0.0) return;
                    next = transition.targetPhase();
                }
            }
            if (next == null) return;
            phase = next;
        }
        issue(false, file, "$.phases." + phase,
                "Default playback loops through TIME transitions at 0 without advancing the clock");
    }

    private void remember(String id, String file) {
        remember(sources, id, file);
    }

    private static void remember(Map<String, Set<String>> index, String id, String file) {
        index.computeIfAbsent(id, unused -> new TreeSet<>()).add(file);
    }

    private void compiledDiagnostic(Diagnostic d) {
        compiledDiagnostic(d, sources);
    }

    private void compiledDiagnostic(Diagnostic d, Map<String, Set<String>> index) {
        String file = String.join(" | ", index.getOrDefault(d.skillId(), Set.of(d.skillId())));
        String path = d.jsonPath();
        if (singleStage.getOrDefault(d.skillId(), false) && path.startsWith("$.stages[0]")) {
            path = "$.stage" + path.substring("$.stages[0]".length());
        }
        issue(d.isError(), file, path, d.message());
    }

    private void issue(boolean error, String file, String path, String message) {
        if (error) ++errors;
        output.add(file + ":" + path + " [" + (error ? "ERROR" : "WARNING") + "] " + message);
    }
}
