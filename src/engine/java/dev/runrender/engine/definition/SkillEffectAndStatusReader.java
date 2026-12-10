package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dev.runrender.engine.definition.SkillJsonPrimitives.*;

/** Parses statuses, detonations, hit triggers, displacements, declarative effects, and condition trees. */
final class SkillEffectAndStatusReader {
    private SkillEffectAndStatusReader() {}

    static StatusSpec.SkillStatuses parseStatusesCollecting(ParseSink sink, JsonObject root) {
        if (!root.has("on_cast_statuses") && !root.has("on_hit_statuses") && !root.has("detonate_marks")) {
            return StatusSpec.SkillStatuses.NONE;
        }
        List<StatusSpec.Entry> onCast = parseStatusEntryListCollecting(sink, root, "on_cast_statuses", "$.on_cast_statuses");
        List<StatusSpec.Entry> onHit = parseStatusEntryListCollecting(sink, root, "on_hit_statuses", "$.on_hit_statuses");
        List<StatusSpec.DetonateRule> detonates = List.of();
        try {
            detonates = parseDetonateList(root, "detonate_marks");
        } catch (RuntimeException ex) {
            sink.error("$.detonate_marks", ex.getMessage());
        }
        return new StatusSpec.SkillStatuses(onCast, onHit, detonates);
    }

    static List<StatusSpec.Entry> parseStatusEntryListCollecting(
            ParseSink sink, JsonObject root, String member, String basePath
    ) {
        if (!root.has(member)) return List.of();
        JsonArray arr;
        try {
            arr = arr(root, member);
        } catch (RuntimeException ex) {
            sink.error(basePath, ex.getMessage());
            return List.of();
        }
        List<StatusSpec.Entry> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String itemPath = basePath + "[" + i + "]";
            JsonObject o;
            try {
                o = objItem(arr.get(i), member);
            } catch (RuntimeException ex) {
                sink.error(itemPath, ex.getMessage());
                continue;
            }
            StatusSpec.Entry parsed = parseSingleStatusEntryCollecting(sink, o, itemPath, member);
            if (parsed != null) list.add(parsed);
        }
        return list;
    }

    static StatusSpec.Entry parseSingleStatusEntryCollecting(
            ParseSink sink, JsonObject o, String itemPath, String member
    ) {
        sink.checkOnlyKeys(o, Set.of("id", "kind", "duration_ticks", "tick_interval_ticks",
                "potency", "max_stacks", "stack_rule", "vfx_asset", "trigger", "icd_ticks", "tags", "stat_modifiers"),
                itemPath, member);
        try {
            StatusSpec.EffectKind kind = StatusSpec.EffectKind.valueOf(str(o, "kind").toUpperCase(Locale.ROOT));
            StatusSpec.StackRule stackRule = o.has("stack_rule")
                    ? StatusSpec.StackRule.valueOf(str(o, "stack_rule").toUpperCase(Locale.ROOT))
                    : null;
            double maxPotency = kind == StatusSpec.EffectKind.SLOW ? 0.99
                    : (kind == StatusSpec.EffectKind.HASTE ? 3.0 : Double.POSITIVE_INFINITY);
            ExprValue potencyExpr = optExpr(sink, o, "potency", itemPath + ".potency", ExprValue.ZERO, 0.0, maxPotency, false);
            StatModifiersSpec statMods = parseStatModifiers(optObj(o, "stat_modifiers"));
            return new StatusSpec.Entry(
                    str(o, "id"),
                    kind,
                    ticks(o, "duration_ticks"),
                    optNonNegativeInt(o, "tick_interval_ticks", 20),
                    potencyExpr.fallbackDouble(),
                    optInt(o, "max_stacks", 1),
                    stackRule,
                    optStr(o, "vfx_asset", ""),
                    parseHitCondition(o),
                    optNonNegativeInt(o, "icd_ticks", 0),
                    parseTagSet(o, "tags"),
                    potencyExpr,
                    statMods
            );
        } catch (RuntimeException ex) {
            sink.error(itemPath, ex.getMessage());
            return null;
        }
    }

    private static List<StatusSpec.Entry> parseStatusEntryList(JsonObject root, String member) {
        if (!root.has(member)) return List.of();
        List<Diagnostic> errors = new ArrayList<>();
        List<StatusSpec.Entry> list = parseStatusEntryListCollecting(
                new ParseSink("", errors), root, member, "$." + member);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(errors.getFirst().message());
        }
        return list;
    }

    private static StatModifiersSpec parseStatModifiers(JsonObject o) {
        if (o == null) return StatModifiersSpec.NONE;
        onlyKeysIn(o, Set.of("damage_dealt_delta", "damage_taken_delta", "heal_received_delta",
                "cooldown_haste_delta", "cc_resist_delta"), "stat_modifiers");
        return new StatModifiersSpec(
                optDouble(o, "damage_dealt_delta", 0.0),
                optDouble(o, "damage_taken_delta", 0.0),
                optDouble(o, "heal_received_delta", 0.0),
                optDouble(o, "cooldown_haste_delta", 0.0),
                optDouble(o, "cc_resist_delta", 0.0)
        );
    }

    private static List<StatusSpec.DetonateRule> parseDetonateList(JsonObject root, String member) {
        if (!root.has(member)) return List.of();
        JsonArray arr = arr(root, member);
        List<StatusSpec.DetonateRule> list = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            JsonObject o = objItem(el, member);
            onlyKeysIn(o, Set.of("mark_id", "min_stacks", "consume", "bonus_damage",
                    "bonus_damage_per_stack", "chain_radius", "chain_damage", "vfx_asset",
                    "apply_statuses", "trigger", "icd_ticks"), member);
            HitOutcome.Condition trigger = parseHitCondition(o);
            list.add(new StatusSpec.DetonateRule(
                    str(o, "mark_id"),
                    optInt(o, "min_stacks", 1),
                    optBool(o, "consume", true),
                    optDouble(o, "bonus_damage", 0.0),
                    optDouble(o, "bonus_damage_per_stack", 0.0),
                    optDouble(o, "chain_radius", 0.0),
                    optDouble(o, "chain_damage", 0.0),
                    optStr(o, "vfx_asset", ""),
                    parseStatusEntryList(o, "apply_statuses"),
                    trigger,
                    optNonNegativeInt(o, "icd_ticks", 0)
            ));
        }
        return list;
    }

    private static HitOutcome.Condition parseHitCondition(JsonObject o) {
        if (!o.has("trigger")) return HitOutcome.Condition.ON_TOUCH;
        return HitOutcome.Condition.valueOf(str(o, "trigger").toUpperCase(Locale.ROOT));
    }

    static List<HitTriggerSpec> parseHitTriggersCollecting(ParseSink sink, JsonObject root) {
        if (!root.has("hit_triggers")) return List.of();
        JsonArray arr;
        try {
            arr = arr(root, "hit_triggers");
        } catch (RuntimeException ex) {
            sink.error("$.hit_triggers", ex.getMessage());
            return List.of();
        }
        List<HitTriggerSpec> triggers = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String path = "$.hit_triggers[" + i + "]";
            JsonObject o;
            try {
                o = objItem(arr.get(i), "hit_triggers");
            } catch (RuntimeException ex) {
                sink.error(path, ex.getMessage());
                continue;
            }
            sink.checkOnlyKeys(o, Set.of("id", "action", "condition", "icd_ticks", "value",
                    "scale_by_damage", "target_skill_id", "status"), path, "hit_triggers");
            try {
                HitTriggerSpec.Action action = HitTriggerSpec.Action.valueOf(str(o, "action").toUpperCase(Locale.ROOT));
                HitOutcome.Condition condition = o.has("condition")
                        ? HitOutcome.Condition.valueOf(str(o, "condition").toUpperCase(Locale.ROOT))
                        : HitOutcome.Condition.ON_DAMAGE;
                StatusSpec.Entry selfStatus = o.has("status")
                        ? parseSingleStatusEntryCollecting(sink, obj(o, "status"), path + ".status", "status")
                        : null;
                ExprValue valExpr = optExpr(sink, o, "value", path + ".value",
                        ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
                triggers.add(new HitTriggerSpec(
                        str(o, "id"),
                        action,
                        condition,
                        optNonNegativeInt(o, "icd_ticks", 0),
                        valExpr.fallbackDouble(),
                        optDouble(o, "scale_by_damage", 0.0),
                        optStr(o, "target_skill_id", ""),
                        selfStatus,
                        valExpr
                ));
            } catch (RuntimeException ex) {
                sink.error(path, ex.getMessage());
            }
        }
        return triggers;
    }

    static List<DisplacementSpec> parseDisplacements(JsonObject root) {
        if (!root.has("displacements")) return List.of();
        JsonArray arr = arr(root, "displacements");
        if (arr.isEmpty()) return List.of();
        List<DisplacementSpec> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject o = objItem(arr.get(i), "displacements");
            list.add(parseSingleDisplacement(o, "disp_" + i));
        }
        return list;
    }

    private static DisplacementSpec parseSingleDisplacement(JsonObject o, String defaultId) {
        onlyKeysIn(o, Set.of("id", "trigger", "target_role", "mode", "direction_source",
                "strength", "lift", "vertical_scale", "behind_distance", "radius",
                "respect_knockback_resistance", "resistance_scale", "icd_ticks", "on_wall_slam"), "displacements");
        DisplacementSpec.Mode mode = DisplacementSpec.Mode.valueOf(
                str(o, "mode").toUpperCase(Locale.ROOT));
        DisplacementSpec.TriggerEvent trigger = o.has("trigger")
                ? DisplacementSpec.TriggerEvent.valueOf(str(o, "trigger").toUpperCase(Locale.ROOT))
                : DisplacementSpec.TriggerEvent.ON_ENTITY_HIT;
        DisplacementSpec.TargetRole role = o.has("target_role")
                ? DisplacementSpec.TargetRole.valueOf(str(o, "target_role").toUpperCase(Locale.ROOT))
                : DisplacementSpec.TargetRole.TARGET;
        DisplacementSpec.DirectionSource dirSrc = o.has("direction_source")
                ? DisplacementSpec.DirectionSource.valueOf(str(o, "direction_source").toUpperCase(Locale.ROOT))
                : DisplacementSpec.DirectionSource.AUTO;
        return new DisplacementSpec(
                optStr(o, "id", defaultId),
                trigger,
                role,
                mode,
                dirSrc,
                optDouble(o, "strength", mode == DisplacementSpec.Mode.LAUNCH ? 0.6 : 0.8),
                optDouble(o, "lift", mode == DisplacementSpec.Mode.LAUNCH ? 0.75 : 0.12),
                optDouble(o, "vertical_scale", 1.0),
                optDouble(o, "behind_distance", 1.5),
                optDouble(o, "radius", 0.0),
                optBool(o, "respect_knockback_resistance", true),
                optDouble(o, "resistance_scale", 1.0),
                optNonNegativeInt(o, "icd_ticks", 0),
                parseWallSlam(optObj(o, "on_wall_slam"))
        );
    }

    private static DisplacementSpec.SlamSpec parseWallSlam(JsonObject s) {
        if (s == null) return DisplacementSpec.SlamSpec.NONE;
        onlyKeysIn(s, Set.of("enabled", "min_horizontal_speed", "damage", "statuses",
                "vfx_asset", "follow_up_stage", "track_ticks"), "on_wall_slam");
        boolean enabled = optBool(s, "enabled", true);
        if (!enabled) return DisplacementSpec.SlamSpec.NONE;
        return new DisplacementSpec.SlamSpec(
                true,
                optDouble(s, "min_horizontal_speed", 0.35),
                optDouble(s, "damage", 0.0),
                parseStatusEntryList(s, "statuses"),
                optStr(s, "vfx_asset", ""),
                optStr(s, "follow_up_stage", ""),
                optInt(s, "track_ticks", 20)
        );
    }

    static List<EffectSpec> parseEffectListCollecting(
            ParseSink sink, JsonObject parent, String member, String basePath
    ) {
        if (!parent.has(member)) return List.of();
        JsonArray arr;
        try {
            arr = arr(parent, member);
        } catch (RuntimeException ex) {
            sink.error(basePath, ex.getMessage());
            return List.of();
        }
        List<EffectSpec> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String ePath = basePath + "[" + i + "]";
            JsonObject o;
            try {
                o = objItem(arr.get(i), member);
            } catch (RuntimeException ex) {
                sink.error(ePath, ex.getMessage());
                continue;
            }
            EffectSpec parsed = parseSingleEffectCollecting(sink, o, ePath);
            if (parsed != null) list.add(parsed);
        }
        return list;
    }

    private static EffectSpec parseSingleEffectCollecting(ParseSink sink, JsonObject o, String path) {
        sink.checkOnlyKeys(o, Set.of("kind", "target", "when", "amount", "bypass_vanilla_iframes",
                "status", "cleanse", "cooldown_skill_id", "displacement", "skill_id", "stage_id"),
                path, "effect");
        try {
            EffectSpec.Kind kind = EffectSpec.Kind.valueOf(str(o, "kind").toUpperCase(Locale.ROOT));
            EffectSpec.TargetRole target = o.has("target")
                    ? EffectSpec.TargetRole.valueOf(str(o, "target").toUpperCase(Locale.ROOT))
                    : EffectSpec.defaultTargetFor(kind);
            ConditionSpec when = o.has("when")
                    ? parseConditionCollecting(sink, o.get("when"), path + ".when")
                    : ConditionSpec.TRUE;
            double minAmount = (kind == EffectSpec.Kind.MODIFY_ENERGY || kind == EffectSpec.Kind.MODIFY_COOLDOWN)
                    ? -1.0e6 : 0.0;
            ExprValue amount = optExpr(sink, o, "amount", path + ".amount", ExprValue.ZERO, minAmount, 1.0e6, false);
            boolean bypassIframes = optBool(o, "bypass_vanilla_iframes", false);
            StatusSpec.Entry status = null;
            if (o.has("status")) {
                JsonObject so = safeOptObj(sink, o, "status", path + ".status");
                if (so != null) {
                    status = parseSingleStatusEntryCollecting(sink, so, path + ".status", "effect.status");
                }
            }
            EffectSpec.CleanseRule cleanse = EffectSpec.CleanseRule.NONE;
            if (o.has("cleanse")) {
                JsonObject co = safeOptObj(sink, o, "cleanse", path + ".cleanse");
                if (co != null) {
                    sink.checkOnlyKeys(co, Set.of("status_id", "tag", "status_kind", "max_remove"),
                            path + ".cleanse", "effect.cleanse");
                    StatusSpec.EffectKind ck = co.has("status_kind")
                            ? StatusSpec.EffectKind.valueOf(str(co, "status_kind").toUpperCase(Locale.ROOT))
                            : null;
                    cleanse = new EffectSpec.CleanseRule(
                            optStr(co, "status_id", ""),
                            optStr(co, "tag", ""),
                            ck,
                            optNonNegativeInt(co, "max_remove", 1)
                    );
                }
            }
            String cooldownSkillId = optStr(o, "cooldown_skill_id", "");
            DisplacementSpec displacement = null;
            if (o.has("displacement")) {
                JsonObject dispObj = safeOptObj(sink, o, "displacement", path + ".displacement");
                if (dispObj != null) {
                    displacement = parseSingleDisplacement(dispObj, "effect_disp");
                }
            }
            String skillId = optStr(o, "skill_id", "");
            String stageId = optStr(o, "stage_id", "");
            return new EffectSpec(kind, target, when, amount, bypassIframes, status, cleanse,
                    cooldownSkillId, displacement, skillId, stageId);
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return null;
        }
    }

    static ConditionSpec parseConditionCollecting(ParseSink sink, JsonElement el, String path) {
        if (el == null || !el.isJsonObject()) {
            sink.error(path, "Condition must be a JSON object");
            return ConditionSpec.TRUE;
        }
        JsonObject o = el.getAsJsonObject();
        try {
            if (o.has("all_of")) {
                sink.checkOnlyKeys(o, Set.of("all_of"), path, "condition.all_of");
                JsonArray arr = arr(o, "all_of");
                List<ConditionSpec> children = new ArrayList<>(arr.size());
                for (int i = 0; i < arr.size(); i++) {
                    children.add(parseConditionCollecting(sink, arr.get(i), path + ".all_of[" + i + "]"));
                }
                return new ConditionSpec.AllOf(children);
            }
            if (o.has("any_of")) {
                sink.checkOnlyKeys(o, Set.of("any_of"), path, "condition.any_of");
                JsonArray arr = arr(o, "any_of");
                List<ConditionSpec> children = new ArrayList<>(arr.size());
                for (int i = 0; i < arr.size(); i++) {
                    children.add(parseConditionCollecting(sink, arr.get(i), path + ".any_of[" + i + "]"));
                }
                return new ConditionSpec.AnyOf(children);
            }
            if (o.has("not")) {
                sink.checkOnlyKeys(o, Set.of("not"), path, "condition.not");
                return new ConditionSpec.Not(parseConditionCollecting(sink, o.get("not"), path + ".not"));
            }
            if (o.has("op") || o.has("left") || o.has("right")) {
                sink.checkOnlyKeys(o, Set.of("left", "op", "right"), path, "condition.expr_compare");
                ExprValue left = optExpr(sink, o, "left", path + ".left", ExprValue.ZERO,
                        -Double.MAX_VALUE, Double.MAX_VALUE, false);
                ExprValue right = optExpr(sink, o, "right", path + ".right", ExprValue.ZERO,
                        -Double.MAX_VALUE, Double.MAX_VALUE, false);
                ConditionSpec.CompareOp op = ConditionSpec.CompareOp.parse(str(o, "op"));
                return new ConditionSpec.ExprCompare(left, op, right);
            }
            if (o.has("has_status") || o.has("status_id")) {
                sink.checkOnlyKeys(o, Set.of("has_status", "status_id", "role", "min_stacks"), path, "condition.has_status");
                String sid = o.has("has_status") ? str(o, "has_status") : str(o, "status_id");
                ConditionSpec.Role role = parseConditionRole(o, ConditionSpec.Role.TARGET);
                int minStacks = optInt(o, "min_stacks", 1);
                return new ConditionSpec.HasStatus(role, sid, minStacks);
            }
            if (o.has("has_status_tag") || o.has("tag")) {
                sink.checkOnlyKeys(o, Set.of("has_status_tag", "tag", "role", "min_stacks"), path, "condition.has_status_tag");
                String tag = o.has("has_status_tag") ? str(o, "has_status_tag") : str(o, "tag");
                ConditionSpec.Role role = parseConditionRole(o, ConditionSpec.Role.TARGET);
                int minStacks = optInt(o, "min_stacks", 1);
                return new ConditionSpec.HasStatusTag(role, tag, minStacks);
            }
            if (o.has("flag") || o.has("env")) {
                sink.checkOnlyKeys(o, Set.of("flag", "env", "role", "expected"), path, "condition.env");
                String rawFlag = o.has("flag") ? str(o, "flag") : str(o, "env");
                ConditionSpec.EnvFlag flag = ConditionSpec.EnvFlag.valueOf(rawFlag.toUpperCase(Locale.ROOT));
                ConditionSpec.Role role = parseConditionRole(o, ConditionSpec.Role.SELF);
                boolean expected = optBool(o, "expected", true);
                return new ConditionSpec.Environment(flag, role, expected);
            }
            for (ConditionSpec.EnvFlag f : ConditionSpec.EnvFlag.values()) {
                String key = f.name().toLowerCase(Locale.ROOT);
                if (o.has(key)) {
                    sink.checkOnlyKeys(o, Set.of(key, "role"), path, "condition." + key);
                    ConditionSpec.Role role = parseConditionRole(o,
                            f == ConditionSpec.EnvFlag.BACKSTAB ? ConditionSpec.Role.TARGET : ConditionSpec.Role.SELF);
                    return new ConditionSpec.Environment(f, role, optBool(o, key, true));
                }
            }
            sink.error(path, "Unknown condition object format");
            return ConditionSpec.TRUE;
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return ConditionSpec.TRUE;
        }
    }

    private static ConditionSpec.Role parseConditionRole(JsonObject o, ConditionSpec.Role def) {
        if (!o.has("role")) return def;
        return ConditionSpec.Role.valueOf(str(o, "role").toUpperCase(Locale.ROOT));
    }
}
