package dev.runrender.definition;

import com.google.gson.*;
import dev.runrender.model.Curve;
import dev.runrender.model.ScalarExpr;
import dev.runrender.model.ScalarExpr.*;
import dev.runrender.model.VectorExpr;

import java.util.Locale;
import java.util.Set;

import static dev.runrender.definition.VdfValidator.*;

/** Parses compact scalar/vector expressions and keyframe curves from VDF JSON. */
final class VdfExprParser {
    private static final Set<String> CUBIC_FIELDS = Set.of("interpolation", "keys");

    private VdfExprParser() {}

    static ScalarExpr parseScalar(JsonElement el, String path) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return ScalarExpr.constant(num(el, path));
        }
        require(el.isJsonObject(), path, "Expected number or expression object");
        JsonObject o = el.getAsJsonObject();
        require(o.size() >= 1, path, "Expression object must not be empty");
        if (o.has("time")) {
            requireOnlyKey(o, "time", path);
            String kind = str(o, "time", path + ".time").toUpperCase(Locale.ROOT);
            TimeClock clock = switch (kind) {
                case "EFFECT", "EFFECT_TIME" -> TimeClock.EFFECT;
                case "PHASE", "PHASE_TIME" -> TimeClock.PHASE;
                case "ELEMENT", "AGE", "ELEMENT_AGE" -> TimeClock.ELEMENT;
                case "LIFE", "PROGRESS", "LIFE_PROGRESS" -> TimeClock.LIFE_PROGRESS;
                default -> throw new dev.runrender.model.VdfException("DEF_EXPR", path + ".time", "Unknown time clock: " + kind);
            };
            return new Time(clock);
        }
        if (o.has("param")) {
            requireOnlyKey(o, "param", path);
            return new Param(str(o, "param", path + ".param"));
        }
        if (o.has("neg")) {
            requireOnlyKey(o, "neg", path);
            return new Unary(UnaryOp.NEG, parseScalar(o.get("neg"), path + ".neg"));
        }
        if (o.has("abs")) {
            requireOnlyKey(o, "abs", path);
            return new Unary(UnaryOp.ABS, parseScalar(o.get("abs"), path + ".abs"));
        }
        if (o.has("sin")) {
            requireOnlyKey(o, "sin", path);
            return new Unary(UnaryOp.SIN, parseScalar(o.get("sin"), path + ".sin"));
        }
        if (o.has("cos")) {
            requireOnlyKey(o, "cos", path);
            return new Unary(UnaryOp.COS, parseScalar(o.get("cos"), path + ".cos"));
        }
        if (o.has("sqrt")) {
            requireOnlyKey(o, "sqrt", path);
            return new Unary(UnaryOp.SQRT, parseScalar(o.get("sqrt"), path + ".sqrt"));
        }
        if (o.has("add")) { requireOnlyKey(o, "add", path); return binary(BinaryOp.ADD, o.get("add"), path + ".add"); }
        if (o.has("sub")) { requireOnlyKey(o, "sub", path); return binary(BinaryOp.SUB, o.get("sub"), path + ".sub"); }
        if (o.has("mul")) { requireOnlyKey(o, "mul", path); return binary(BinaryOp.MUL, o.get("mul"), path + ".mul"); }
        if (o.has("div")) { requireOnlyKey(o, "div", path); return binary(BinaryOp.DIV, o.get("div"), path + ".div"); }
        if (o.has("min")) { requireOnlyKey(o, "min", path); return binary(BinaryOp.MIN, o.get("min"), path + ".min"); }
        if (o.has("max")) { requireOnlyKey(o, "max", path); return binary(BinaryOp.MAX, o.get("max"), path + ".max"); }
        if (o.has("pow")) { requireOnlyKey(o, "pow", path); return binary(BinaryOp.POW, o.get("pow"), path + ".pow"); }
        if (o.has("clamp")) {
            requireOnlyKey(o, "clamp", path);
            JsonArray a = arr(o, "clamp", path + ".clamp");
            require(a.size() == 3, path + ".clamp", "clamp requires [value, min, max]");
            return new Clamp(parseScalar(a.get(0), path + "[0]"), parseScalar(a.get(1), path + "[1]"), parseScalar(a.get(2), path + "[2]"));
        }
        if (o.has("curve")) {
            for (String k : o.keySet()) {
                if (!"curve".equals(k) && !"clock".equals(k)) {
                    throw new dev.runrender.model.VdfException("DEF_EXPR", path + "." + k, "Unsupported curve expression key: " + k);
                }
            }
            Curve curve = parseCurve(o.get("curve"), path + ".curve");
            ScalarExpr clk = o.has("clock") ? parseScalar(MapClock(o.get("clock")), path + ".clock") : new Time(TimeClock.LIFE_PROGRESS);
            return new CurveSample(curve, clk);
        }
        throw new dev.runrender.model.VdfException("DEF_EXPR", path, "Unsupported expression keys: " + o.keySet());
    }

    private static void requireOnlyKey(JsonObject o, String expectedKey, String path) {
        if (o.size() != 1) {
            throw new dev.runrender.model.VdfException("DEF_EXPR", path,
                    "Expression '" + expectedKey + "' must not contain extra keys: " + o.keySet());
        }
    }

    private static JsonElement MapClock(JsonElement raw) {
        if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()) {
            JsonObject wrapped = new JsonObject();
            wrapped.addProperty("time", raw.getAsString());
            return wrapped;
        }
        return raw;
    }

    private static ScalarExpr binary(BinaryOp op, JsonElement el, String path) {
        require(el != null && el.isJsonArray() && el.getAsJsonArray().size() == 2, path, op + " requires [left, right]");
        JsonArray a = el.getAsJsonArray();
        return new Binary(op, parseScalar(a.get(0), path + "[0]"), parseScalar(a.get(1), path + "[1]"));
    }

    static VectorExpr parseVector(JsonElement el, VectorExpr fallback, String path) {
        if (el == null || el.isJsonNull()) return fallback;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            double s = num(el, path);
            return VectorExpr.constant(s, s, s);
        }
        require(el.isJsonArray() && el.getAsJsonArray().size() == 3, path, "Expected scalar or [x, y, z]");
        JsonArray a = el.getAsJsonArray();
        return new VectorExpr(parseScalar(a.get(0), path + "[0]"), parseScalar(a.get(1), path + "[1]"), parseScalar(a.get(2), path + "[2]"));
    }

    static Curve parseCurve(JsonElement el, String path) {
        return parseCurve(el, Curve.ONE, path);
    }

    static Curve parseCurve(JsonElement el, Curve fallback, String path) {
        if (el == null || el.isJsonNull()) return fallback;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return Curve.constant(num(el, path));
        }
        boolean cubic = el.isJsonObject();
        JsonArray a;
        if (cubic) {
            JsonObject curve = el.getAsJsonObject();
            onlyKeys(curve, CUBIC_FIELDS, path);
            require("MONOTONE_CUBIC".equals(str(curve, "interpolation", path + ".interpolation")),
                    path + ".interpolation", "Expected MONOTONE_CUBIC");
            path += ".keys";
            a = arr(curve, "keys", path);
            require(a.size() >= 2, path, "MONOTONE_CUBIC requires at least two keys");
        } else {
            require(el.isJsonArray() && !el.getAsJsonArray().isEmpty(), path, "Expected [[t, v], ...] curve array");
            a = el.getAsJsonArray();
        }
        double[] t = new double[a.size()], v = new double[a.size()];
        for (int i = 0; i < a.size(); i++) {
            JsonElement row = a.get(i);
            require(row.isJsonArray() && row.getAsJsonArray().size() == 2, path + "[" + i + "]", "Expected [t, v]");
            JsonArray pair = row.getAsJsonArray();
            t[i] = num(pair.get(0), path + "[" + i + "][0]");
            v[i] = num(pair.get(1), path + "[" + i + "][1]");
            if (cubic) {
                require(t[i] >= 0 && t[i] <= 1 && (i == 0 || t[i] > t[i - 1]), path + "[" + i + "][0]",
                        "MONOTONE_CUBIC times must be strictly increasing in [0, 1]");
            }
        }
        return cubic ? Curve.monotoneCubic(t, v) : new Curve(t, v);
    }

    static Curve.ColorCurve parseColorCurve(JsonElement el, String path) {
        if (el == null || el.isJsonNull()) return Curve.ColorCurve.WHITE;
        require(el.isJsonArray() && !el.getAsJsonArray().isEmpty(), path, "Expected non-empty color keyframes");
        JsonArray a = el.getAsJsonArray();
        double[] times = new double[a.size()];
        double[] flat = new double[a.size() * 4];
        for (int i = 0; i < a.size(); i++) {
            JsonElement item = a.get(i);
            String rowPath = path + "[" + i + "]";
            if (item.isJsonArray()) {
                JsonArray r = item.getAsJsonArray();
                if (r.size() == 2 && r.get(1).isJsonArray()) {
                    times[i] = num(r.get(0), rowPath + "[0]");
                    JsonArray col = r.get(1).getAsJsonArray();
                    require(col.size() == 3 || col.size() == 4, rowPath + "[1]", "Nested color requires [r, g, b] or [r, g, b, a]");
                    flat[i * 4] = num(col.get(0), rowPath + "[1][0]");
                    flat[i * 4 + 1] = num(col.get(1), rowPath + "[1][1]");
                    flat[i * 4 + 2] = num(col.get(2), rowPath + "[1][2]");
                    flat[i * 4 + 3] = col.size() == 4 ? num(col.get(3), rowPath + "[1][3]") : 1.0;
                } else {
                    require(r.size() == 5, rowPath, "Array keyframe requires [time, r, g, b, a] or [time, [r, g, b, a]]");
                    times[i] = num(r.get(0), rowPath + "[0]");
                    for (int c = 0; c < 4; c++) flat[i * 4 + c] = num(r.get(c + 1), rowPath + "[" + (c + 1) + "]");
                }
            } else if (item.isJsonObject()) {
                JsonObject obj = item.getAsJsonObject();
                times[i] = num(obj, "time", rowPath + ".time");
                JsonArray rgba = arr(obj, "color", rowPath + ".color");
                require(rgba.size() == 4, rowPath + ".color", "Color requires [r, g, b, a]");
                for (int c = 0; c < 4; c++) flat[i * 4 + c] = num(rgba.get(c), rowPath + ".color[" + c + "]");
            } else {
                throw new dev.runrender.model.VdfException("DEF_CURVE", rowPath, "Expected [t,r,g,b,a] or {time, color}");
            }
        }
        return new Curve.ColorCurve(times, flat);
    }
}
