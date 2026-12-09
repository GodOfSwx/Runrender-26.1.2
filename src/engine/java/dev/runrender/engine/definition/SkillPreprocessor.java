package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Four-pass pure-JVM skill datapack pipeline:
 * raw JSON parse -> {@code extends} inheritance merge (with cycle & missing-parent checks)
 * -> {@code variables} (${var}) typed/string substitution -> parse & multi-error {@link SkillValidator}.
 */
public final class SkillPreprocessor {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern VAR_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_.]*$");

    public record CompileResult(
            Map<String, SkillSpecEntry> compiledSkills,
            List<Diagnostic> diagnostics
    ) {
        public boolean hasErrors() {
            for (int i = 0; i < diagnostics.size(); i++) {
                if (diagnostics.get(i).isError()) return true;
            }
            return false;
        }
    }

    public record SkillSpecEntry(
            String skillId,
            dev.runrender.engine.model.SkillSpec spec
    ) {}

    public record CompileBundleResult(
            Map<String, SkillSpecEntry> compiledSkills,
            Map<String, dev.runrender.engine.model.StatusReactionSpec> reactions,
            Map<String, dev.runrender.engine.model.PassiveSpec> passives,
            List<Diagnostic> diagnostics
    ) {
        public boolean hasErrors() {
            for (int i = 0; i < diagnostics.size(); i++) {
                if (diagnostics.get(i).isError()) return true;
            }
            return false;
        }
    }

    private enum VisitState { UNVISITED, VISITING, RESOLVED, FAILED }

    private static final class RawEntry {
        final String keyId;
        String effectiveId;
        boolean isAbstract;
        JsonObject rawObject;
        JsonObject mergedObject;
        VisitState state = VisitState.UNVISITED;

        RawEntry(String keyId) {
            this.keyId = keyId;
            this.effectiveId = keyId;
        }
    }

    private SkillPreprocessor() {}

    public static CompileResult compileCatalog(Map<String, String> rawJsons) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, SkillSpecEntry> compiled = new LinkedHashMap<>();
        if (rawJsons == null || rawJsons.isEmpty()) {
            return new CompileResult(compiled, diagnostics);
        }

        // Pass 1: Raw JSON syntax & abstract/id discovery
        List<RawEntry> orderedEntries = new ArrayList<>(rawJsons.size());
        Map<String, RawEntry> byEffectiveId = new LinkedHashMap<>();
        List<String> sortedKeys = new ArrayList<>(rawJsons.keySet());
        sortedKeys.sort(String::compareTo);

        for (String keyId : sortedKeys) {
            RawEntry entry = new RawEntry(keyId);
            orderedEntries.add(entry);
            String json = rawJsons.get(keyId);
            try {
                JsonElement el = JsonParser.parseString(json);
                if (!el.isJsonObject()) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, keyId, "$",
                            "Expected root JSON object"));
                    entry.state = VisitState.FAILED;
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();
                if (obj.has("id") && obj.get("id").isJsonPrimitive() && obj.get("id").getAsJsonPrimitive().isString()) {
                    String declared = obj.get("id").getAsString().trim();
                    if (!declared.isEmpty()) {
                        entry.effectiveId = normalizeId(declared, keyId);
                    }
                }
                if (obj.has("abstract")) {
                    JsonElement absEl = obj.get("abstract");
                    if (absEl.isJsonPrimitive() && absEl.getAsJsonPrimitive().isBoolean()) {
                        entry.isAbstract = absEl.getAsBoolean();
                    } else {
                        diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.abstract",
                                "Field 'abstract' must be a boolean"));
                        entry.state = VisitState.FAILED;
                        continue;
                    }
                }
                entry.rawObject = obj;
                byEffectiveId.put(entry.effectiveId, entry);
                byEffectiveId.putIfAbsent(keyId, entry);
            } catch (Exception ex) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, keyId, "$",
                        "Malformed JSON: " + ex.getMessage()));
                entry.state = VisitState.FAILED;
            }
        }

        // Pass 2: Resolve 'extends' inheritance with cycle & missing-parent detection
        for (RawEntry entry : orderedEntries) {
            if (entry.state == VisitState.UNVISITED) {
                resolveExtends(entry, byEffectiveId, diagnostics, new ArrayList<>());
            }
        }

        // Pass 3 & 4: Resolve ${var}, parse via SkillJsonReader, and validate with multi-error diagnostics
        for (RawEntry entry : orderedEntries) {
            if (entry.state != VisitState.RESOLVED || entry.mergedObject == null) {
                continue;
            }
            if (entry.isAbstract) {
                // Still validate variable syntax in abstract templates if present? Skip runnable spec checks since abstract templates can be partial.
                continue;
            }
            List<Diagnostic> itemDiagnostics = new ArrayList<>();
            JsonObject substituted = substituteVariables(entry.mergedObject, entry.effectiveId, itemDiagnostics);
            dev.runrender.engine.model.SkillSpec spec = SkillJsonReader.parseSkillCollecting(
                    substituted, entry.effectiveId, itemDiagnostics);
            diagnostics.addAll(itemDiagnostics);
            boolean hasError = false;
            for (int i = 0; i < itemDiagnostics.size(); i++) {
                if (itemDiagnostics.get(i).isError()) {
                    hasError = true;
                    break;
                }
            }
            if (!hasError && spec != null) {
                compiled.put(spec.id(), new SkillSpecEntry(spec.id(), spec));
            }
        }

        return new CompileResult(compiled, diagnostics);
    }

    public static CompileBundleResult compileBundle(
            Map<String, String> rawSkillJsons,
            Map<String, String> rawReactionJsons,
            Map<String, String> rawPassiveJsons,
            dev.runrender.engine.model.SkillSpec.EngineResourceConfig engineConfig
    ) {
        CompileResult skillRes = compileCatalog(rawSkillJsons);
        List<Diagnostic> diagnostics = new ArrayList<>(skillRes.diagnostics());

        Map<String, dev.runrender.engine.model.StatusReactionSpec> reactions = new LinkedHashMap<>();
        if (rawReactionJsons != null && !rawReactionJsons.isEmpty()) {
            List<String> keys = new ArrayList<>(rawReactionJsons.keySet());
            keys.sort(String::compareTo);
            for (String key : keys) {
                List<Diagnostic> itemDiags = new ArrayList<>();
                dev.runrender.engine.model.StatusReactionSpec spec =
                        SkillJsonReader.parseReactionCollecting(rawReactionJsons.get(key), key, itemDiags);
                diagnostics.addAll(itemDiags);
                if (!hasErrors(itemDiags) && spec != null) {
                    reactions.put(spec.id(), spec);
                }
            }
        }

        Map<String, dev.runrender.engine.model.PassiveSpec> passives = new LinkedHashMap<>();
        if (rawPassiveJsons != null && !rawPassiveJsons.isEmpty()) {
            List<String> keys = new ArrayList<>(rawPassiveJsons.keySet());
            keys.sort(String::compareTo);
            for (String key : keys) {
                List<Diagnostic> itemDiags = new ArrayList<>();
                dev.runrender.engine.model.PassiveSpec spec =
                        SkillJsonReader.parsePassiveCollecting(rawPassiveJsons.get(key), key, itemDiags);
                diagnostics.addAll(itemDiags);
                if (!hasErrors(itemDiags) && spec != null) {
                    passives.put(spec.id(), spec);
                }
            }
        }

        Map<String, dev.runrender.engine.model.SkillSpec> skillMap = new LinkedHashMap<>(skillRes.compiledSkills().size());
        for (SkillSpecEntry entry : skillRes.compiledSkills().values()) {
            skillMap.put(entry.skillId(), entry.spec());
        }
        SkillValidator.validateBundle(skillMap, reactions, passives, engineConfig, diagnostics);
        return new CompileBundleResult(skillRes.compiledSkills(), reactions, passives, diagnostics);
    }

    private static boolean hasErrors(List<Diagnostic> list) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).isError()) return true;
        }
        return false;
    }

    /**
     * Resolves standalone {@code variables} substitution on a single JSON object (rejects unresolved {@code extends}).
     */
    static JsonObject preprocessSingle(JsonObject root, String skillId) {
        if (root.has("extends")) {
            throw new IllegalArgumentException(
                    "Skill '" + skillId + "' uses 'extends' which requires catalog loading via SkillCatalog / SkillPreprocessor");
        }
        List<Diagnostic> diagnostics = new ArrayList<>();
        JsonObject out = substituteVariables(root, skillId, diagnostics);
        for (int i = 0; i < diagnostics.size(); i++) {
            Diagnostic d = diagnostics.get(i);
            if (d.isError()) {
                throw new IllegalArgumentException(d.jsonPath() + ": " + d.message());
            }
        }
        return out;
    }

    private static void resolveExtends(
            RawEntry entry,
            Map<String, RawEntry> byId,
            List<Diagnostic> diagnostics,
            List<String> chain
    ) {
        if (entry.state == VisitState.RESOLVED || entry.state == VisitState.FAILED) {
            return;
        }
        if (entry.state == VisitState.VISITING) {
            chain.add(entry.effectiveId);
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.extends",
                    "Circular extends inheritance detected: " + String.join(" -> ", chain)));
            entry.state = VisitState.FAILED;
            return;
        }

        JsonObject raw = entry.rawObject;
        if (!raw.has("extends") || raw.get("extends").isJsonNull()) {
            entry.mergedObject = raw.deepCopy();
            entry.state = VisitState.RESOLVED;
            return;
        }

        JsonElement extEl = raw.get("extends");
        if (!extEl.isJsonPrimitive() || !extEl.getAsJsonPrimitive().isString() || extEl.getAsString().isBlank()) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.extends",
                    "Field 'extends' must be a non-empty skill ID string"));
            entry.state = VisitState.FAILED;
            return;
        }

        String parentRef = normalizeId(extEl.getAsString().trim(), entry.effectiveId);
        RawEntry parent = byId.get(parentRef);
        if (parent == null) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.extends",
                    "Parent skill '" + parentRef + "' not found"));
            entry.state = VisitState.FAILED;
            return;
        }

        entry.state = VisitState.VISITING;
        chain.add(entry.effectiveId);
        if (parent.state == VisitState.VISITING) {
            chain.add(parent.effectiveId);
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.extends",
                    "Circular extends inheritance detected: " + String.join(" -> ", chain)));
            entry.state = VisitState.FAILED;
            return;
        }
        if (parent.state == VisitState.UNVISITED) {
            resolveExtends(parent, byId, diagnostics, chain);
        }
        chain.remove(chain.size() - 1);

        if (parent.state != VisitState.RESOLVED || parent.mergedObject == null) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, entry.effectiveId, "$.extends",
                    "Cannot inherit from failed parent skill '" + parentRef + "'"));
            entry.state = VisitState.FAILED;
            return;
        }

        JsonObject merged = mergeSkillObjects(parent.mergedObject, raw);
        // Never inherit parent's abstract flag or parent's id when child omitted it.
        if (!raw.has("abstract")) {
            merged.remove("abstract");
        }
        if (!raw.has("id")) {
            merged.addProperty("id", entry.effectiveId);
        }
        entry.mergedObject = merged;
        entry.state = VisitState.RESOLVED;
    }

    private static JsonObject mergeSkillObjects(JsonObject parent, JsonObject child) {
        JsonObject out = parent.deepCopy();
        for (Map.Entry<String, JsonElement> e : child.entrySet()) {
            String key = e.getKey();
            JsonElement childVal = e.getValue();
            if ("extends".equals(key)) {
                continue;
            }
            if (!out.has(key) || childVal == null || childVal.isJsonNull()) {
                out.add(key, childVal == null ? null : childVal.deepCopy());
                continue;
            }
            JsonElement parentVal = out.get(key);
            if (parentVal.isJsonObject() && childVal.isJsonObject()) {
                out.add(key, mergeGenericObjects(parentVal.getAsJsonObject(), childVal.getAsJsonObject()));
            } else if ("stages".equals(key) && parentVal.isJsonArray() && childVal.isJsonArray()) {
                out.add("stages", mergeStagesArrays(parentVal.getAsJsonArray(), childVal.getAsJsonArray()));
            } else {
                out.add(key, childVal.deepCopy());
            }
        }
        return out;
    }

    private static JsonObject mergeGenericObjects(JsonObject parent, JsonObject child) {
        JsonObject out = parent.deepCopy();
        for (Map.Entry<String, JsonElement> e : child.entrySet()) {
            String key = e.getKey();
            JsonElement childVal = e.getValue();
            if (out.has(key) && out.get(key).isJsonObject() && childVal != null && childVal.isJsonObject()) {
                out.add(key, mergeGenericObjects(out.get(key).getAsJsonObject(), childVal.getAsJsonObject()));
            } else {
                out.add(key, childVal == null ? null : childVal.deepCopy());
            }
        }
        return out;
    }

    private static JsonArray mergeStagesArrays(JsonArray parentStages, JsonArray childStages) {
        JsonArray out = new JsonArray();
        Map<String, Integer> idToIndex = new LinkedHashMap<>();
        for (int i = 0; i < parentStages.size(); i++) {
            JsonElement el = parentStages.get(i).deepCopy();
            int idx = out.size();
            out.add(el);
            if (el.isJsonObject()) {
                JsonObject so = el.getAsJsonObject();
                if (so.has("id") && so.get("id").isJsonPrimitive() && so.get("id").getAsJsonPrimitive().isString()) {
                    idToIndex.put(so.get("id").getAsString(), idx);
                }
            }
        }
        for (int i = 0; i < childStages.size(); i++) {
            JsonElement el = childStages.get(i);
            if (el.isJsonObject()) {
                JsonObject childStage = el.getAsJsonObject();
                String sid = childStage.has("id") && childStage.get("id").isJsonPrimitive()
                        && childStage.get("id").getAsJsonPrimitive().isString()
                        ? childStage.get("id").getAsString()
                        : null;
                if (sid != null && idToIndex.containsKey(sid)) {
                    int idx = idToIndex.get(sid);
                    JsonElement existing = out.get(idx);
                    if (existing.isJsonObject()) {
                        out.set(idx, mergeGenericObjects(existing.getAsJsonObject(), childStage));
                        continue;
                    }
                }
                int idx = out.size();
                out.add(childStage.deepCopy());
                if (sid != null) {
                    idToIndex.put(sid, idx);
                }
            } else {
                out.add(el.deepCopy());
            }
        }
        return out;
    }

    static JsonObject substituteVariables(JsonObject root, String skillId, List<Diagnostic> diagnostics) {
        if (!root.has("variables")) {
            return root.deepCopy();
        }
        JsonElement varsEl = root.get("variables");
        if (!varsEl.isJsonObject()) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, "$.variables",
                    "Field 'variables' must be an object"));
            return root.deepCopy();
        }
        Map<String, JsonElement> rawVars = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : varsEl.getAsJsonObject().entrySet()) {
            String name = e.getKey();
            if (!VAR_NAME.matcher(name).matches()) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, "$.variables." + name,
                        "Invalid variable name '" + name + "'"));
                continue;
            }
            rawVars.put(name, e.getValue());
        }

        Map<String, JsonElement> resolvedVars = new HashMap<>();
        Set<String> visiting = new HashSet<>();
        for (String name : rawVars.keySet()) {
            resolveVar(name, rawVars, resolvedVars, visiting, skillId, diagnostics);
        }

        JsonObject copy = root.deepCopy();
        copy.remove("variables");
        copy.remove("extends");
        copy.remove("abstract");
        return resolveElement(copy, resolvedVars, skillId, "$", diagnostics).getAsJsonObject();
    }

    private static JsonElement resolveVar(
            String name,
            Map<String, JsonElement> rawVars,
            Map<String, JsonElement> resolvedVars,
            Set<String> visiting,
            String skillId,
            List<Diagnostic> diagnostics
    ) {
        if (resolvedVars.containsKey(name)) {
            return resolvedVars.get(name);
        }
        if (visiting.contains(name)) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, "$.variables." + name,
                    "Circular variable reference involving '${" + name + "}'"));
            return null;
        }
        JsonElement raw = rawVars.get(name);
        if (raw == null) {
            return null;
        }
        visiting.add(name);
        JsonElement resolved = resolveVarElement(raw, rawVars, resolvedVars, visiting, skillId, "$.variables." + name, diagnostics);
        visiting.remove(name);
        if (resolved != null) {
            resolvedVars.put(name, resolved);
        }
        return resolved;
    }

    private static JsonElement resolveVarElement(
            JsonElement el,
            Map<String, JsonElement> rawVars,
            Map<String, JsonElement> resolvedVars,
            Set<String> visiting,
            String skillId,
            String path,
            List<Diagnostic> diagnostics
    ) {
        if (el == null || el.isJsonNull()) return el;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString();
            if (isSingleWholePlaceholder(s)) {
                String varName = s.substring(2, s.length() - 1).trim();
                if (!rawVars.containsKey(varName)) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Undefined variable '${" + varName + "}'"));
                    return el;
                }
                JsonElement target = resolveVar(varName, rawVars, resolvedVars, visiting, skillId, diagnostics);
                return target != null ? target.deepCopy() : el;
            }
            Matcher m = PLACEHOLDER.matcher(s);
            if (!m.find()) return el;
            StringBuilder sb = new StringBuilder();
            m.reset();
            while (m.find()) {
                String varName = m.group(1).trim();
                if (!rawVars.containsKey(varName)) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Undefined variable '${" + varName + "}'"));
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                    continue;
                }
                JsonElement target = resolveVar(varName, rawVars, resolvedVars, visiting, skillId, diagnostics);
                if (target == null || !target.isJsonPrimitive()) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Variable '${" + varName + "}' must resolve to a primitive value when interpolated inside a string"));
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(target.getAsString()));
                }
            }
            m.appendTail(sb);
            return new JsonPrimitive(sb.toString());
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            JsonArray out = new JsonArray(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                out.add(resolveVarElement(arr.get(i), rawVars, resolvedVars, visiting, skillId, path + "[" + i + "]", diagnostics));
            }
            return out;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                out.add(e.getKey(), resolveVarElement(
                        e.getValue(), rawVars, resolvedVars, visiting, skillId, path + "." + e.getKey(), diagnostics));
            }
            return out;
        }
        return el;
    }

    private static JsonElement resolveElement(
            JsonElement el,
            Map<String, JsonElement> resolvedVars,
            String skillId,
            String path,
            List<Diagnostic> diagnostics
    ) {
        if (el == null || el.isJsonNull()) return el;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString();
            if (isSingleWholePlaceholder(s)) {
                String varName = s.substring(2, s.length() - 1).trim();
                JsonElement target = resolvedVars.get(varName);
                if (target == null) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Undefined variable '${" + varName + "}'"));
                    return el;
                }
                return target.deepCopy();
            }
            Matcher m = PLACEHOLDER.matcher(s);
            if (!m.find()) return el;
            StringBuilder sb = new StringBuilder();
            m.reset();
            while (m.find()) {
                String varName = m.group(1).trim();
                JsonElement target = resolvedVars.get(varName);
                if (target == null) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Undefined variable '${" + varName + "}'"));
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                } else if (!target.isJsonPrimitive()) {
                    diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                            "Variable '${" + varName + "}' cannot be interpolated inside a string because it is not a primitive"));
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(target.getAsString()));
                }
            }
            m.appendTail(sb);
            return new JsonPrimitive(sb.toString());
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            JsonArray out = new JsonArray(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                out.add(resolveElement(arr.get(i), resolvedVars, skillId, path + "[" + i + "]", diagnostics));
            }
            return out;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                out.add(e.getKey(), resolveElement(e.getValue(), resolvedVars, skillId, path + "." + e.getKey(), diagnostics));
            }
            return out;
        }
        return el;
    }

    private static boolean isSingleWholePlaceholder(String s) {
        if (!s.startsWith("${") || !s.endsWith("}")) return false;
        int close = s.indexOf('}', 2);
        return close == s.length() - 1;
    }

    private static String normalizeId(String raw, String contextKey) {
        if (raw.indexOf(':') >= 0) return raw;
        int colon = contextKey.indexOf(':');
        String ns = colon > 0 ? contextKey.substring(0, colon) : "runrender";
        return ns + ":" + raw;
    }
}
