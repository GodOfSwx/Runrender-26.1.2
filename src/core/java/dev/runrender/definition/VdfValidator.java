package dev.runrender.definition;

import com.google.gson.*;
import dev.runrender.model.Vec3;
import dev.runrender.model.VdfException;

import java.util.Set;
import java.util.regex.Pattern;

/** Strict Gson validation helpers yielding contextual path errors. */
final class VdfValidator {
    private static final Pattern ASSET_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");

    private VdfValidator() {}

    static void require(boolean condition, String path, String message) {
        if (!condition) throw new VdfException("DEF_INVALID", path, message);
    }

    static JsonObject parseObject(String json) {
        if (json == null || json.isBlank()) throw new VdfException("DEF_JSON", "$", "VDF JSON is blank");
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) throw new VdfException("DEF_JSON", "$", "Root must be a JSON object");
            return root.getAsJsonObject();
        } catch (JsonParseException error) {
            throw new VdfException("DEF_JSON", "$", "Malformed JSON: " + error.getMessage());
        }
    }

    static JsonObject obj(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        require(el != null && el.isJsonObject(), path, "Expected object");
        return el.getAsJsonObject();
    }

    static JsonObject optObj(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return null;
        require(el.isJsonObject(), path, "Expected object");
        return el.getAsJsonObject();
    }

    static JsonArray arr(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        require(el != null && el.isJsonArray(), path, "Expected array");
        return el.getAsJsonArray();
    }

    static JsonArray optArr(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return null;
        require(el.isJsonArray(), path, "Expected array");
        return el.getAsJsonArray();
    }

    static String str(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        require(el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString(), path, "Expected string");
        String value = el.getAsString();
        require(!value.isBlank(), path, "String must not be blank");
        return value;
    }

    static String optStr(JsonObject parent, String key, String fallback, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        require(el.isJsonPrimitive() && el.getAsJsonPrimitive().isString(), path, "Expected string");
        return el.getAsString();
    }

    static double num(JsonElement el, String path) {
        require(el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber(), path, "Expected number");
        double v = el.getAsDouble();
        require(Double.isFinite(v), path, "Number must be finite");
        return v;
    }

    static double num(JsonObject parent, String key, String path) {
        return num(parent.get(key), path);
    }

    static double optNum(JsonObject parent, String key, double fallback, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        return num(el, path);
    }

    static int optInt(JsonObject parent, String key, int fallback, String path) {
        double v = optNum(parent, key, fallback, path);
        require(v == Math.rint(v), path, "Expected integer");
        return (int) v;
    }

    static long optLong(JsonObject parent, String key, long fallback, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        require(el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber(), path, "Expected integer");
        double v = el.getAsDouble();
        require(Double.isFinite(v) && v == Math.rint(v), path, "Expected integer");
        return el.getAsLong();
    }

    static boolean optBool(JsonObject parent, String key, boolean fallback, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        require(el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean(), path, "Expected boolean");
        return el.getAsBoolean();
    }

    static Vec3 optVec3(JsonObject parent, String key, Vec3 fallback, String path) {
        JsonElement el = parent.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        return vec3(el, path);
    }

    static Vec3 requiredVec3(JsonObject parent, String key, String path) {
        JsonElement el = parent.get(key);
        require(el != null && !el.isJsonNull(), path, "Required [x, y, z]");
        return vec3(el, path);
    }

    private static Vec3 vec3(JsonElement el, String path) {
        require(el.isJsonArray() && el.getAsJsonArray().size() == 3, path, "Expected [x, y, z]");
        JsonArray a = el.getAsJsonArray();
        return new Vec3(num(a.get(0), path + "[0]"), num(a.get(1), path + "[1]"), num(a.get(2), path + "[2]"));
    }

    static void requireAssetId(String id, String path) {
        require(id != null && ASSET_ID.matcher(id).matches(), path, "Expected valid namespace:path identifier, got: " + id);
    }

    static void onlyKeys(JsonObject obj, Set<String> allowed, String path) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                throw new VdfException("DEF_SCHEMA", path + "." + key, "Unknown field '" + key + "' in " + path);
            }
        }
    }

    static void onlyKeys(JsonObject obj, Set<String> allowedPrimary, Set<String> allowedSecondary, String path) {
        for (String key : obj.keySet()) {
            if (!allowedPrimary.contains(key) && !allowedSecondary.contains(key)) {
                throw new VdfException("DEF_SCHEMA", path + "." + key, "Unknown field '" + key + "' in " + path);
            }
        }
    }
}
