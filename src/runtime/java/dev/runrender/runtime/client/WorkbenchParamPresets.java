package dev.runrender.runtime.client;

import dev.runrender.model.SkillDefinition;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/** Session-only, per-asset snapshots of applied authoring parameters, not simulation or camera state. */
final class WorkbenchParamPresets<K> {
    enum Slot { A, B }

    private final Map<K, EnumMap<Slot, Map<String, Double>>> saved = new HashMap<>();

    void save(K asset, Slot slot, SkillDefinition definition, Map<String, Double> overrides) {
        Map<String, Double> values = new HashMap<>();
        definition.params().forEach((name, spec) ->
                values.put(name, spec.clamp(overrides.getOrDefault(name, baseValue(definition, spec)))));
        saved.computeIfAbsent(asset, ignored -> new EnumMap<>(Slot.class)).put(slot, Map.copyOf(values));
    }

    boolean has(K asset, Slot slot) {
        var slots = saved.get(asset);
        return slots != null && slots.containsKey(slot);
    }

    /** Null means absent or incompatible after reload. Empty means a valid preset of all defaults. */
    Map<String, Double> overrides(K asset, Slot slot, SkillDefinition definition) {
        var slots = saved.get(asset);
        var values = slots == null ? null : slots.get(slot);
        if (values == null || !values.keySet().equals(definition.params().keySet())) return null;
        Map<String, Double> result = new HashMap<>();
        for (var entry : values.entrySet()) {
            var spec = definition.params().get(entry.getKey());
            double value = entry.getValue();
            if (!Double.isFinite(value) || value < spec.min() || value > spec.max()) return null;
            if (value != baseValue(definition, spec)) result.put(entry.getKey(), value);
        }
        return Map.copyOf(result);
    }

    static double baseValue(SkillDefinition definition, SkillDefinition.ParamSpec spec) {
        return definition.boundParams().getOrDefault(spec.name(), spec.defaultValue());
    }

    void clear() {
        saved.clear();
    }
}
