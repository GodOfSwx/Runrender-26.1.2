package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.runrender.engine.expr.ExprValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Shared strict JSON primitive accessors and diagnostic sink for {@link SkillJsonReader} helpers. */
final class SkillJsonPrimitives {
    record ParseSink(String skillId, List<Diagnostic> out) {
        void error(String path, String message) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path, message));
        }

        void checkOnlyKeys(JsonObject obj, Set<String> allowed, String path, String blockName) {
            for (String key : obj.keySet()) {
                if (!allowed.contains(key)) {
                    error(path + "." + key, "Unknown " + blockName + " field: " + key);
                }
            }
        }
    }

    private SkillJsonPrimitives() {}

    static void onlyKeysIn(JsonObject obj, Set<String> allowed, String blockName) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown " + blockName + " field: " + key);
            }
        }
    }

    static JsonObject rootObject(String json) {
        JsonElement el = JsonParser.parseString(json);
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("Expected root JSON object");
        }
        return el.getAsJsonObject();
    }

    static JsonArray arr(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonArray()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an array");
        }
        return el.getAsJsonArray();
    }

    static JsonObject objItem(JsonElement el, String member) {
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Elements of '" + member + "' must be objects");
        }
        return el.getAsJsonObject();
    }

    static JsonObject obj(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Missing object '" + member + "'");
        }
        return el.getAsJsonObject();
    }

    static JsonObject optObj(JsonObject root, String member) {
        if (!root.has(member)) return null;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an object");
        }
        return el.getAsJsonObject();
    }

    static String str(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Missing string '" + member + "'");
        }
        return el.getAsString();
    }

    static String optStr(JsonObject root, String member, String def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Field '" + member + "' must be a string");
        }
        return el.getAsString();
    }

    static int optInt(JsonObject root, String member, int def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an integer");
        }
        try {
            return el.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Field '" + member + "' must be a whole integer", ex);
        }
    }

    static int optNonNegativeInt(JsonObject obj, String field, int def) {
        if (!obj.has(field)) return def;
        int n = optInt(obj, field, def);
        if (n < 0) throw new IllegalArgumentException(field + " must be a non-negative whole number");
        return n;
    }

    static long optLong(JsonObject root, String member, long def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an integer");
        }
        try {
            return el.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Field '" + member + "' must be a whole long integer", ex);
        }
    }

    static double optDouble(JsonObject root, String member, double def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Field '" + member + "' must be a number");
        }
        double value = el.getAsDouble();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Field '" + member + "' must be finite");
        }
        return value;
    }

    static boolean optBool(JsonObject root, String member, boolean def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Field '" + member + "' must be a boolean");
        }
        return el.getAsBoolean();
    }

    static JsonElement number(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Missing numeric '" + key + "'");
        }
        return value;
    }

    static int ticks(JsonObject obj, String key) {
        try {
            return number(obj, key).getAsBigDecimal().intValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(key + " must be a whole number of ticks in the integer range", ex);
        }
    }

    static ExprValue optExpr(
            ParseSink sink, JsonObject root, String member, String path,
            ExprValue def, double minConst, double maxConst, boolean requireWholeConst
    ) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive()) {
            sink.error(path, "Field '" + member + "' must be a number or expression string");
            return def;
        }
        var prim = el.getAsJsonPrimitive();
        if (prim.isNumber()) {
            double v;
            try {
                if (requireWholeConst) {
                    el.getAsBigDecimal().intValueExact();
                }
                v = prim.getAsDouble();
            } catch (RuntimeException ex) {
                sink.error(path, "Field '" + member + "' must be a valid " + (requireWholeConst ? "integer" : "number"));
                return def;
            }
            if (!Double.isFinite(v) || v < minConst || v > maxConst) {
                sink.error(path, "Field '" + member + "' out of range: " + v);
                return def;
            }
            return ExprValue.constant(v);
        }
        if (prim.isString()) {
            try {
                return ExprValue.parse(prim.getAsString());
            } catch (RuntimeException ex) {
                sink.error(path, "Invalid expression in '" + member + "': " + ex.getMessage());
                return def;
            }
        }
        sink.error(path, "Field '" + member + "' must be a number or expression string");
        return def;
    }

    static String safeOptStr(ParseSink sink, JsonObject root, String member, String def, String path) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            sink.error(path, "Field '" + member + "' must be a string");
            return def;
        }
        return el.getAsString();
    }

    static JsonObject safeOptObj(ParseSink sink, JsonObject root, String member, String path) {
        if (!root.has(member)) return null;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            sink.error(path, "Field '" + member + "' must be an object");
            return null;
        }
        return el.getAsJsonObject();
    }

    static List<String> safeOptStrList(ParseSink sink, JsonObject root, String member, String path) {
        if (!root.has(member)) return List.of();
        JsonElement raw = root.get(member);
        if (raw == null || !raw.isJsonArray()) {
            sink.error(path, "Field '" + member + "' must be an array");
            return List.of();
        }
        JsonArray arr = raw.getAsJsonArray();
        List<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                sink.error(path + "[" + i + "]", "Elements of '" + member + "' must be strings");
                continue;
            }
            out.add(item.getAsString());
        }
        return out;
    }

    static List<String> optStrList(JsonObject root, String member) {
        if (!root.has(member)) return List.of();
        JsonArray arr = arr(root, member);
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Elements of '" + member + "' must be strings");
            }
            out.add(el.getAsString());
        }
        return out;
    }

    static Set<String> parseTagSet(JsonObject owner, String member) {
        if (!owner.has(member)) return Set.of();
        JsonArray arr = arr(owner, member);
        if (arr.isEmpty()) return Set.of();
        Set<String> tags = new LinkedHashSet<>(arr.size());
        for (JsonElement el : arr) {
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Elements of '" + member + "' must be strings");
            }
            tags.add(el.getAsString());
        }
        return Collections.unmodifiableSet(tags);
    }
}
