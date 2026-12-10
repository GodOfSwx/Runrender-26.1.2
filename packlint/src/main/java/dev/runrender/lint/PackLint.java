package dev.runrender.lint;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.runrender.contract.SkillVdfContracts;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.*;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Standalone single-root skill and VDF authoring check; no game or window required. */
public final class PackLint {
    private static final Set<String> DATA_KINDS = Set.of("skills", "skill_passives", "skill_reactions");
    private static final int MAX_FILE = 8 * 1024 * 1024;
    private static final int MAX_TOTAL = 64 * 1024 * 1024;
    private static final int MAX_ENTRIES = 8192;
    private final Map<String, String> skills = new LinkedHashMap<>(), passives = new LinkedHashMap<>(),
            reactions = new LinkedHashMap<>();
    private final Map<String, SkillDefinition> vdfs = new LinkedHashMap<>();
    private final Map<String, Set<String>> sources = new HashMap<>();
    private final Map<String, Boolean> singleStage = new HashMap<>();
    private final Map<String, String> declaredSkills = new HashMap<>();
    private final List<String> output = new ArrayList<>();
    private SkillSpec.EngineResourceConfig config = SkillSpec.EngineResourceConfig.DEFAULT;
    private int files, bytes, errors;

    private PackLint() {}

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: PackLint <unpacked-resource-root>");
            System.exit(2);
        }
        System.exit(run(Path.of(args[0]), System.out));
    }

    static int run(Path root, PrintStream stdout) {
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
        } catch (IOException | UncheckedIOException e) {
            lint.issue(true, ".", "$", e.getMessage());
        }
        Collections.sort(lint.output);
        lint.output.forEach(stdout::println);
        stdout.printf("RunRender: %d resources, %d error(s), %d warning(s)%n", lint.files, lint.errors, lint.output.size() - lint.errors);
        return lint.errors == 0 ? 0 : 1;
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
                if (++files > MAX_ENTRIES) throw new IOException("Pack exceeds " + MAX_ENTRIES + " RunRender resources");
                String id = engineConfig ? "skill_engine" : bits[1] + ":" + bits[3].substring(0, bits[3].length() - extension.length());
                if (!engineConfig && (!bits[1].matches("[a-z0-9_.-]+") || !bits[3].matches("[a-z0-9_./-]+"))) {
                    issue(true, rel, "$", "Invalid resource identifier: " + id);
                    continue;
                }
                String json;
                try (var in = Files.newInputStream(file)) {
                    byte[] content = in.readNBytes(Math.min(MAX_FILE, MAX_TOTAL - bytes) + 1);
                    if (content.length > MAX_TOTAL - bytes) throw new IOException("Pack JSON exceeds " + MAX_TOTAL + " bytes");
                    bytes += content.length;
                    if (content.length > MAX_FILE) { issue(true, rel, "$", "JSON exceeds file limit"); continue; }
                    json = new String(content, StandardCharsets.UTF_8);
                }
                try {
                    if (vdf) { vdfs.put(id, VdfJsonReader.load(json)); continue; }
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
                        if (!alias.isEmpty()) effective = alias.contains(":") ? alias : bits[1] + ":" + alias;
                    }
                    remember(effective, rel);
                    if (kind.equals("skills")) {
                        singleStage.put(effective, obj.has("stage") && !obj.has("stages"));
                        String prev = declaredSkills.putIfAbsent(effective, rel);
                        if (prev != null) issue(true, rel, "$.id", "Duplicate skill ID '" + effective + "' also used by " + prev);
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

    private void remember(String id, String file) {
        sources.computeIfAbsent(id, unused -> new TreeSet<>()).add(file);
    }

    private void compiledDiagnostic(Diagnostic d) {
        String file = String.join(" | ", sources.getOrDefault(d.skillId(), Set.of(d.skillId())));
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
