package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.CloneSelfSpec;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.GroundAlignmentSpec;
import dev.runrender.engine.model.HomingSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SoundCueSpec;
import dev.runrender.engine.model.SpawnPatternSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.model.TargetConditionSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dev.runrender.engine.definition.SkillJsonPrimitives.*;

/** Parses stage definitions (motion, detector, cadence, effects, transitions, patterns, and interactions). */
final class SkillStageReader {
    private static final Set<String> STAGE_KEYS = Set.of(
            "id", "max_active_per_server", "max_active_per_caster", "on_enter_vfx_signal",
            "motion", "detector", "cadence", "effects", "transitions",
            "spawn_pattern", "stage_tags", "include_default_tags", "interactions", "on_hit_effects", "clone_self"
    );

    private static final Set<String> GROUND_KEYS = Set.of(
            "hover_height", "step_up", "max_drop", "stop_at_hover", "anchor_to_surface", "snap_down_range"
    );

    private static final Set<String> HOMING_KEYS = Set.of(
            "enabled", "seek_radius", "turn_rate_deg_per_tick", "max_cone_deg", "prefer_locked_target", "selector"
    );

    private static final Set<String> SELECTOR_KEYS = Set.of(
            "require_los", "require_status_id", "prioritize_status_id", "health_ratio_below", "priority"
    );

    private static final Set<String> DETECTOR_KEYS = Set.of(
            "shape", "radius", "half_angle_deg", "vertical_tolerance", "max_targets",
            "radial_falloff", "selector", "chain"
    );

    private static final Set<String> CHAIN_KEYS = Set.of(
            "range", "damage_multiplier", "max_hops", "arc_vfx_asset", "chain_arc_vfx_asset",
            "chain_stage_tags", "chain_stage_relation"
    );

    private static final Set<String> SPAWN_PATTERN_KEYS = Set.of(
            "mode", "count", "spread_angle_deg", "radius", "spacing", "stagger_interval_ticks", "seed", "nearby_radius"
    );

    private static final Set<String> INTERACTION_KEYS = Set.of(
            "id", "relation", "target_tags", "action", "priority", "target_side",
            "retrigger_ticks", "max_reflections", "transfer_ownership",
            "redirect_cone_offset_deg", "damage_multiplier", "speed_multiplier",
            "radius_multiplier", "next_stage", "vfx_asset"
    );

    private static final Set<String> CADENCE_KEYS = Set.of(
            "mode", "delay_ticks", "initial_pulse_delay_ticks", "duration_ticks",
            "interval_ticks", "rise_ticks", "hold_ticks", "fall_ticks"
    );

    private static final Set<String> EFFECTS_KEYS = Set.of(
            "damage", "min_damage", "max_damage", "direct_hit_bonus", "heal", "knockback_strength",
            "knockback_lift", "pull_strength", "lift_strength", "end_pop_damage",
            "end_pop_knockback", "recast_damage", "recast_force_strength", "break_damage",
            "explode_on_expire", "block_projectiles", "repel_enemies", "break_blocks",
            "melee_damage_source", "pulse_vfx_asset", "recast_vfx_asset", "secondary_vfx_asset",
            "length_param", "sounds", "bypass_vanilla_iframes", "hit_icd_ticks"
    );

    private static final Set<String> TRANSITIONS_KEYS = Set.of(
            "on_ground_hover", "on_block_hit", "on_entity_hit", "on_expire", "on_recast", "on_kill"
    );

    private SkillStageReader() {}

    static List<SkillStageSpec> parseStagesCollecting(ParseSink sink, JsonObject root) {
        boolean hasSingle = root.has("stage");
        boolean hasList = root.has("stages");
        if (hasSingle == hasList) {
            sink.error("$", "Skill must declare exactly one of 'stage' or 'stages'");
            return List.of();
        }
        if (hasSingle) {
            JsonObject single = null;
            try {
                single = obj(root, "stage");
            } catch (RuntimeException ex) {
                sink.error("$.stage", ex.getMessage());
                return List.of();
            }
            return List.of(parseStageCollecting(sink, single, "main", "$.stage"));
        }
        JsonArray arr;
        try {
            arr = arr(root, "stages");
        } catch (RuntimeException ex) {
            sink.error("$.stages", ex.getMessage());
            return List.of();
        }
        if (arr.isEmpty()) {
            sink.error("$.stages", "stages must contain at least one stage");
            return List.of();
        }
        List<SkillStageSpec> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String path = "$.stages[" + i + "]";
            JsonObject so;
            try {
                so = objItem(arr.get(i), "stages");
            } catch (RuntimeException ex) {
                sink.error(path, ex.getMessage());
                continue;
            }
            list.add(parseStageCollecting(sink, so, null, path));
        }
        return list;
    }

    private static SkillStageSpec parseStageCollecting(ParseSink sink, JsonObject o, String defaultId, String path) {
        sink.checkOnlyKeys(o, STAGE_KEYS, path, "stage");
        String id;
        if (defaultId != null) {
            id = safeOptStr(sink, o, "id", defaultId, path + ".id");
        } else {
            id = safeOptStr(sink, o, "id", "", path + ".id");
            if (id.isBlank()) {
                sink.error(path + ".id", "Missing string 'id'");
                id = "__invalid_" + path;
            }
        }
        SkillMotionSpec motion = new SkillMotionSpec.Stationary(0.0, GroundAlignmentSpec.NONE);
        try {
            motion = parseMotion(obj(o, "motion"));
        } catch (RuntimeException ex) {
            sink.error(path + ".motion", ex.getMessage());
        }
        DetectorSpec detector = parseDetectorCollecting(sink, safeOptObj(sink, o, "detector", path + ".detector"), path + ".detector");
        CadenceSpec cadence = CadenceSpec.CONTACT;
        try {
            cadence = parseCadence(optObj(o, "cadence"));
        } catch (RuntimeException ex) {
            sink.error(path + ".cadence", ex.getMessage());
        }
        StageEffectSpec effects = parseEffectsCollecting(sink, safeOptObj(sink, o, "effects", path + ".effects"), path + ".effects");
        StageTransitions transitions = StageTransitions.NONE;
        try {
            transitions = parseTransitions(sink, optObj(o, "transitions"), path + ".transitions");
        } catch (RuntimeException ex) {
            sink.error(path + ".transitions", ex.getMessage());
        }
        SpawnPatternSpec pattern = SpawnPatternSpec.SINGLE;
        try {
            pattern = parseSpawnPattern(sink, optObj(o, "spawn_pattern"), path + ".spawn_pattern");
        } catch (RuntimeException ex) {
            sink.error(path + ".spawn_pattern", ex.getMessage());
        }
        Set<String> tags = Set.of();
        try {
            tags = parseTagSet(o, "stage_tags");
        } catch (RuntimeException ex) {
            sink.error(path + ".stage_tags", ex.getMessage());
        }
        boolean includeDefaultTags = true;
        try {
            includeDefaultTags = optBool(o, "include_default_tags", true);
        } catch (RuntimeException ex) {
            sink.error(path + ".include_default_tags", ex.getMessage());
        }
        List<StageInteractionSpec> interactions = List.of();
        try {
            interactions = parseInteractions(o);
        } catch (RuntimeException ex) {
            sink.error(path + ".interactions", ex.getMessage());
        }
        int maxServer = motion instanceof SkillMotionSpec.Straight ? 64 : 32;
        try {
            maxServer = optInt(o, "max_active_per_server", maxServer);
        } catch (RuntimeException ex) {
            sink.error(path + ".max_active_per_server", ex.getMessage());
        }
        int maxCaster = 0;
        try {
            maxCaster = optNonNegativeInt(o, "max_active_per_caster", 0);
        } catch (RuntimeException ex) {
            sink.error(path + ".max_active_per_caster", ex.getMessage());
        }
        CloneSelfSpec cloneSelf = CloneSelfSpec.NONE;
        try {
            JsonObject rule = optObj(o, "clone_self");
            if (rule != null) {
                onlyKeysIn(rule, Set.of("every_distance", "every_ticks", "max_clones", "split_vfx_asset"), "stage.clone_self");
                double distance = optDouble(rule, "every_distance", 0.0);
                int ticks = optInt(rule, "every_ticks", 0);
                int maxClones = optInt(rule, "max_clones", 1);
                if ((rule.has("every_distance") && distance <= 0) || (rule.has("every_ticks") && ticks <= 0)
                        || maxClones < 1 || (!rule.has("every_distance") && !rule.has("every_ticks"))) {
                    throw new IllegalArgumentException("Expected a positive trigger and max_clones in [1, 8]");
                }
                if (!CloneSelfSpec.supports(motion)) throw new IllegalArgumentException("Expected a moving flight stage");
                cloneSelf = new CloneSelfSpec(distance, ticks, maxClones, optStr(rule, "split_vfx_asset", ""));
            }
        } catch (RuntimeException ex) {
            sink.error(path + ".clone_self", ex.getMessage());
        }
        String onEnterSig = safeOptStr(sink, o, "on_enter_vfx_signal", "", path + ".on_enter_vfx_signal");
        List<EffectSpec> onHitEffects = SkillEffectAndStatusReader.parseEffectListCollecting(
                sink, o, "on_hit_effects", path + ".on_hit_effects");
        try {
            return new SkillStageSpec(
                    id, maxServer, maxCaster, onEnterSig,
                    motion, detector, cadence, effects, transitions,
                    pattern, tags, includeDefaultTags, interactions, onHitEffects, cloneSelf
            );
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return new SkillStageSpec(
                    id, 32, 0, "",
                    new SkillMotionSpec.Stationary(0.0, GroundAlignmentSpec.NONE),
                    DetectorSpec.NONE, CadenceSpec.CONTACT, StageEffectSpec.NONE, StageTransitions.NONE,
                    SpawnPatternSpec.SINGLE, Set.of(), true, List.of(), List.of(), CloneSelfSpec.NONE
            );
        }
    }

    private static SkillMotionSpec parseMotion(JsonObject o) {
        String mode = str(o, "mode").toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "STRAIGHT" -> {
                onlyKeysIn(o, Set.of("mode", "speed_per_tick", "max_range", "hit_radius",
                        "launch_forward_offset", "pierce_entities", "rehit_on_reentry",
                        "max_bounces", "homing"), "motion");
                yield new SkillMotionSpec.Straight(
                        optDouble(o, "speed_per_tick", 1.0),
                        optDouble(o, "max_range", 24.0),
                        optDouble(o, "hit_radius", 0.6),
                        optDouble(o, "launch_forward_offset", 1.35),
                        optBool(o, "pierce_entities", false),
                        optBool(o, "rehit_on_reentry", false),
                        optNonNegativeInt(o, "max_bounces", 0),
                        parseHoming(optObj(o, "homing"))
                );
            }
            case "GRAVITY" -> {
                onlyKeysIn(o, Set.of("mode", "speed_per_tick", "gravity_per_tick", "max_range",
                        "hit_radius", "launch_forward_offset", "max_bounces", "ground", "homing"), "motion");
                yield new SkillMotionSpec.GravityBallistic(
                        optDouble(o, "speed_per_tick", 0.75),
                        optDouble(o, "gravity_per_tick", 0.04),
                        optDouble(o, "max_range", 24.0),
                        optDouble(o, "hit_radius", 0.5),
                        optDouble(o, "launch_forward_offset", 1.0),
                        optNonNegativeInt(o, "max_bounces", 0),
                        parseGround(optObj(o, "ground"), GroundAlignmentSpec.NONE),
                        parseHoming(optObj(o, "homing"))
                );
            }
            case "ARC" -> {
                onlyKeysIn(o, Set.of("mode", "speed_per_tick", "arc_height", "max_range",
                        "hit_radius", "launch_forward_offset", "ground"), "motion");
                yield new SkillMotionSpec.ArcBezier(
                        optDouble(o, "speed_per_tick", 0.75),
                        optDouble(o, "arc_height", 3.0),
                        optDouble(o, "max_range", 18.0),
                        optDouble(o, "hit_radius", 0.5),
                        optDouble(o, "launch_forward_offset", 1.0),
                        parseGround(optObj(o, "ground"), GroundAlignmentSpec.NONE)
                );
            }
            case "TERRAIN_FOLLOW" -> {
                onlyKeysIn(o, Set.of("mode", "speed_per_tick", "max_range", "hit_radius",
                        "launch_forward_offset", "ground", "homing"), "motion");
                yield new SkillMotionSpec.TerrainFollow(
                        optDouble(o, "speed_per_tick", 0.25),
                        optDouble(o, "max_range", 25.0),
                        optDouble(o, "hit_radius", 0.5),
                        optDouble(o, "launch_forward_offset", 1.25),
                        parseGround(optObj(o, "ground"), GroundAlignmentSpec.terrainFollow(1.0, 0.25, 6.0)),
                        parseHoming(optObj(o, "homing"))
                );
            }
            case "STATIONARY" -> {
                onlyKeysIn(o, Set.of("mode", "cast_range", "ground"), "motion");
                yield new SkillMotionSpec.Stationary(
                        optDouble(o, "cast_range", 12.0),
                        parseGround(optObj(o, "ground"),
                                GroundAlignmentSpec.surfaceSnap(GroundAlignmentSpec.DEFAULT_SNAP_DOWN_RANGE, 0.0))
                );
            }
            case "CASTER_ATTACHED" -> {
                onlyKeysIn(o, Set.of("mode", "range", "hit_radius", "launch_forward_offset", "horizontal_only"), "motion");
                yield new SkillMotionSpec.CasterAttached(
                        optDouble(o, "range", 24.0),
                        optDouble(o, "hit_radius", 0.75),
                        optDouble(o, "launch_forward_offset", 0.0),
                        optBool(o, "horizontal_only", false)
                );
            }
            case "WALL_FRAME" -> {
                onlyKeysIn(o, Set.of("mode", "cast_distance", "wall_width", "wall_height",
                        "half_thickness", "ground"), "motion");
                yield new SkillMotionSpec.WallFrame(
                        optDouble(o, "cast_distance", 4.0),
                        optDouble(o, "wall_width", 6.0),
                        optDouble(o, "wall_height", 3.2),
                        optDouble(o, "half_thickness", 0.65),
                        parseGround(optObj(o, "ground"),
                                GroundAlignmentSpec.surfaceSnap(GroundAlignmentSpec.DEFAULT_SNAP_DOWN_RANGE, 0.0))
                );
            }
            case "LINKED_TETHER" -> {
                onlyKeysIn(o, Set.of("mode", "cast_range", "hit_radius", "break_range"), "motion");
                yield new SkillMotionSpec.LinkedTether(
                        optDouble(o, "cast_range", 14.0),
                        optDouble(o, "hit_radius", 1.0),
                        optDouble(o, "break_range", 18.0)
                );
            }
            case "ORBIT" -> {
                onlyKeysIn(o, Set.of("mode", "anchor", "start_radius", "end_radius",
                        "angular_speed_deg_per_sec", "initial_angle_deg", "height_offset",
                        "hit_radius", "on_anchor_lost"), "motion");
                SkillMotionSpec.Orbit.AnchorMode anchor = o.has("anchor")
                        ? SkillMotionSpec.Orbit.AnchorMode.valueOf(str(o, "anchor").toUpperCase(Locale.ROOT))
                        : SkillMotionSpec.Orbit.AnchorMode.CASTER;
                SkillMotionSpec.Orbit.OnAnchorLost onLost = o.has("on_anchor_lost")
                        ? SkillMotionSpec.Orbit.OnAnchorLost.valueOf(str(o, "on_anchor_lost").toUpperCase(Locale.ROOT))
                        : SkillMotionSpec.Orbit.OnAnchorLost.EXPIRE;
                double startR = optDouble(o, "start_radius", 2.5);
                yield new SkillMotionSpec.Orbit(
                        anchor,
                        startR,
                        optDouble(o, "end_radius", startR),
                        optDouble(o, "angular_speed_deg_per_sec", 180.0),
                        optDouble(o, "initial_angle_deg", 0.0),
                        optDouble(o, "height_offset", 1.0),
                        optDouble(o, "hit_radius", 0.75),
                        onLost
                );
            }
            default -> throw new IllegalArgumentException("Unknown motion.mode: " + mode);
        };
    }

    private static GroundAlignmentSpec parseGround(JsonObject g, GroundAlignmentSpec def) {
        if (g == null) return def;
        onlyKeysIn(g, GROUND_KEYS, "motion.ground");
        return new GroundAlignmentSpec(
                optDouble(g, "hover_height", def.hoverHeight()),
                optDouble(g, "step_up", def.stepUp()),
                optDouble(g, "max_drop", def.maxDrop()),
                optBool(g, "stop_at_hover", def.stopAtHover()),
                optBool(g, "anchor_to_surface", def.anchorToSurface()),
                optDouble(g, "snap_down_range", def.snapDownRange())
        );
    }

    private static HomingSpec parseHoming(JsonObject h) {
        if (h == null) return HomingSpec.NONE;
        onlyKeysIn(h, HOMING_KEYS, "motion.homing");
        boolean enabled = optBool(h, "enabled", true);
        if (!enabled) return HomingSpec.NONE;
        return new HomingSpec(
                true,
                optDouble(h, "seek_radius", 8.0),
                optDouble(h, "turn_rate_deg_per_tick", 10.0),
                optDouble(h, "max_cone_deg", 120.0),
                parseSelector(optObj(h, "selector"), TargetConditionSpec.DEFAULT),
                optBool(h, "prefer_locked_target", true)
        );
    }

    private static TargetConditionSpec parseSelector(JsonObject s, TargetConditionSpec def) {
        if (s == null) return def;
        onlyKeysIn(s, SELECTOR_KEYS, "selector");
        TargetConditionSpec.Priority prio = s.has("priority")
                ? TargetConditionSpec.Priority.valueOf(str(s, "priority").toUpperCase(Locale.ROOT))
                : def.priority();
        return new TargetConditionSpec(
                optBool(s, "require_los", def.requireLos()),
                optStr(s, "require_status_id", def.requireStatusId()),
                optStr(s, "prioritize_status_id", def.prioritizeStatusId()),
                optDouble(s, "health_ratio_below", def.healthRatioBelow()),
                prio
        );
    }

    private static DetectorSpec parseDetectorCollecting(ParseSink sink, JsonObject d, String path) {
        if (d == null) return DetectorSpec.NONE;
        sink.checkOnlyKeys(d, DETECTOR_KEYS, path, "detector");
        DetectorSpec.Shape shape = DetectorSpec.Shape.POINT_SPHERE;
        try {
            shape = DetectorSpec.Shape.valueOf(str(d, "shape").toUpperCase(Locale.ROOT));
        } catch (RuntimeException ex) {
            sink.error(path + ".shape", ex.getMessage());
        }
        TargetConditionSpec defaultSel = shape == DetectorSpec.Shape.CYLINDER
                ? TargetConditionSpec.AREA_NO_LOS : TargetConditionSpec.DEFAULT;
        ExprValue radiusExpr = optExpr(sink, d, "radius", path + ".radius", ExprValue.ZERO, 0.0, 48.0, false);
        double halfAngle = 0.0;
        double vertTol = 2.4;
        int maxTargets = 0;
        boolean radialFalloff = true;
        TargetConditionSpec sel = defaultSel;
        DetectorSpec.ChainSpec chain = DetectorSpec.ChainSpec.NONE;
        try {
            halfAngle = optDouble(d, "half_angle_deg", 0.0);
        } catch (RuntimeException ex) {
            sink.error(path + ".half_angle_deg", ex.getMessage());
        }
        try {
            vertTol = optDouble(d, "vertical_tolerance", 2.4);
        } catch (RuntimeException ex) {
            sink.error(path + ".vertical_tolerance", ex.getMessage());
        }
        try {
            maxTargets = optNonNegativeInt(d, "max_targets", 0);
        } catch (RuntimeException ex) {
            sink.error(path + ".max_targets", ex.getMessage());
        }
        try {
            radialFalloff = optBool(d, "radial_falloff", true);
        } catch (RuntimeException ex) {
            sink.error(path + ".radial_falloff", ex.getMessage());
        }
        try {
            sel = parseSelector(optObj(d, "selector"), defaultSel);
        } catch (RuntimeException ex) {
            sink.error(path + ".selector", ex.getMessage());
        }
        try {
            chain = parseChain(optObj(d, "chain"));
        } catch (RuntimeException ex) {
            sink.error(path + ".chain", ex.getMessage());
        }
        try {
            return new DetectorSpec(
                    shape, radiusExpr.fallbackDouble(), halfAngle, vertTol, maxTargets, radialFalloff, sel, chain, radiusExpr);
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return DetectorSpec.NONE;
        }
    }

    private static DetectorSpec.ChainSpec parseChain(JsonObject c) {
        if (c == null) return DetectorSpec.ChainSpec.NONE;
        onlyKeysIn(c, CHAIN_KEYS, "detector.chain");
        StageInteractionSpec.Relation stageRel = c.has("chain_stage_relation")
                ? StageInteractionSpec.Relation.valueOf(str(c, "chain_stage_relation").toUpperCase(Locale.ROOT))
                : StageInteractionSpec.Relation.ALLY;
        return new DetectorSpec.ChainSpec(
                optDouble(c, "range", 0.0),
                optDouble(c, "damage_multiplier", 0.5),
                optNonNegativeInt(c, "max_hops", 0),
                optStr(c, "arc_vfx_asset", ""),
                optStr(c, "chain_arc_vfx_asset", ""),
                parseTagSet(c, "chain_stage_tags"),
                stageRel
        );
    }

    private static SpawnPatternSpec parseSpawnPattern(ParseSink sink, JsonObject o, String path) {
        if (o == null) return SpawnPatternSpec.SINGLE;
        onlyKeysIn(o, SPAWN_PATTERN_KEYS, "stage.spawn_pattern");
        SpawnPatternSpec.Mode mode = SpawnPatternSpec.Mode.valueOf(
                optStr(o, "mode", "SINGLE").toUpperCase(Locale.ROOT));
        int fallback = mode == SpawnPatternSpec.Mode.SINGLE ? 1 : 3;
        ExprValue count;
        if (o.has("count") && o.get("count").isJsonPrimitive() && o.getAsJsonPrimitive("count").isString()) {
            try {
                count = ExprValue.parseSpawnCount(o.get("count").getAsString());
            } catch (IllegalArgumentException ex) {
                sink.error(path + ".count", ex.getMessage());
                count = ExprValue.ONE;
            }
        } else {
            count = optExpr(sink, o, "count", path + ".count", ExprValue.constant(fallback), 1, SpawnPatternSpec.MAX_COUNT, true);
        }
        return new SpawnPatternSpec(
                mode,
                count.isConstant() ? (int) count.constantValue() : 1,
                optDouble(o, "spread_angle_deg", mode == SpawnPatternSpec.Mode.RING ? 360.0 : 45.0),
                optDouble(o, "radius", mode == SpawnPatternSpec.Mode.RING ? 2.5 : 0.0),
                optDouble(o, "spacing", 1.0),
                optNonNegativeInt(o, "stagger_interval_ticks", mode == SpawnPatternSpec.Mode.STAGGERED_SALVO ? 3 : 0),
                optLong(o, "seed", 0L),
                count,
                optDouble(o, "nearby_radius", SpawnPatternSpec.DEFAULT_NEARBY_RADIUS)
        );
    }

    private static List<StageInteractionSpec> parseInteractions(JsonObject stageObj) {
        if (!stageObj.has("interactions")) return List.of();
        JsonArray arr = arr(stageObj, "interactions");
        if (arr.isEmpty()) return List.of();
        List<StageInteractionSpec> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject o = objItem(arr.get(i), "stage.interactions");
            onlyKeysIn(o, INTERACTION_KEYS, "stage.interactions");
            StageInteractionSpec.Action action = StageInteractionSpec.Action.valueOf(
                    str(o, "action").toUpperCase(Locale.ROOT));
            StageInteractionSpec.Relation relation = o.has("relation")
                    ? StageInteractionSpec.Relation.valueOf(str(o, "relation").toUpperCase(Locale.ROOT))
                    : StageInteractionSpec.Relation.HOSTILE;
            StageInteractionSpec.TargetSide targetSide = o.has("target_side")
                    ? StageInteractionSpec.TargetSide.valueOf(str(o, "target_side").toUpperCase(Locale.ROOT))
                    : (action == StageInteractionSpec.Action.TRIGGER_TRANSITION
                    ? StageInteractionSpec.TargetSide.SELF_STAGE
                    : StageInteractionSpec.TargetSide.OTHER_STAGE);
            int priority = optInt(o, "priority", action.defaultPriority());
            boolean transferOwn = optBool(o, "transfer_ownership", action == StageInteractionSpec.Action.REFLECT);
            list.add(new StageInteractionSpec(
                    optStr(o, "id", "rule_" + i),
                    relation,
                    parseTagSet(o, "target_tags"),
                    action,
                    priority,
                    targetSide,
                    optNonNegativeInt(o, "retrigger_ticks", 0),
                    optInt(o, "max_reflections", StageInteractionSpec.DEFAULT_MAX_REFLECTIONS),
                    transferOwn,
                    optDouble(o, "redirect_cone_offset_deg", 0.0),
                    optDouble(o, "damage_multiplier", 1.0),
                    optDouble(o, "speed_multiplier", 1.0),
                    optDouble(o, "radius_multiplier", 1.0),
                    optStr(o, "next_stage", ""),
                    optStr(o, "vfx_asset", "")
            ));
        }
        return list;
    }

    private static CadenceSpec parseCadence(JsonObject c) {
        if (c == null) return CadenceSpec.CONTACT;
        onlyKeysIn(c, CADENCE_KEYS, "cadence");
        CadenceSpec.Mode mode = CadenceSpec.Mode.valueOf(
                optStr(c, "mode", "INSTANT_CONTACT").toUpperCase(Locale.ROOT));
        return new CadenceSpec(
                mode,
                optNonNegativeInt(c, "delay_ticks", 0),
                optNonNegativeInt(c, "initial_pulse_delay_ticks", 0),
                optNonNegativeInt(c, "duration_ticks", mode == CadenceSpec.Mode.PERIODIC ? 40 : 0),
                c.has("interval_ticks") ? ticks(c, "interval_ticks") : 1,
                optNonNegativeInt(c, "rise_ticks", 0),
                optNonNegativeInt(c, "hold_ticks", mode == CadenceSpec.Mode.THREE_BEAT ? 40 : 0),
                optNonNegativeInt(c, "fall_ticks", 0)
        );
    }

    private static StageEffectSpec parseEffectsCollecting(ParseSink sink, JsonObject e, String path) {
        if (e == null) return StageEffectSpec.NONE;
        sink.checkOnlyKeys(e, EFFECTS_KEYS, path, "effects");
        boolean hasFlat = e.has("damage");
        if (hasFlat && (e.has("min_damage") || e.has("max_damage"))) {
            sink.error(path, "effects cannot declare both 'damage' and 'min_damage'/'max_damage'");
        }
        ExprValue minDmgExpr;
        ExprValue maxDmgExpr;
        if (hasFlat) {
            ExprValue flat = optExpr(sink, e, "damage", path + ".damage", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
            minDmgExpr = flat;
            maxDmgExpr = flat;
        } else {
            minDmgExpr = optExpr(sink, e, "min_damage", path + ".min_damage", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
            maxDmgExpr = e.has("max_damage")
                    ? optExpr(sink, e, "max_damage", path + ".max_damage", minDmgExpr, 0.0, Double.POSITIVE_INFINITY, false)
                    : minDmgExpr;
        }
        if (minDmgExpr.isConstant() && maxDmgExpr.isConstant()
                && maxDmgExpr.constantValue() < minDmgExpr.constantValue()) {
            sink.error(path + ".max_damage", "effects.max_damage must be >= min_damage");
            maxDmgExpr = minDmgExpr;
        }
        ExprValue directBonusExpr = optExpr(sink, e, "direct_hit_bonus", path + ".direct_hit_bonus", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
        ExprValue healExpr = optExpr(sink, e, "heal", path + ".heal", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
        ExprValue endPopDmgExpr = optExpr(sink, e, "end_pop_damage", path + ".end_pop_damage", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
        ExprValue recastDmgExpr = optExpr(sink, e, "recast_damage", path + ".recast_damage", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);

        try {
            return new StageEffectSpec(
                    minDmgExpr.fallbackDouble(),
                    maxDmgExpr.fallbackDouble(),
                    directBonusExpr.fallbackDouble(),
                    optDouble(e, "knockback_strength", 0.0),
                    optDouble(e, "knockback_lift", 0.0),
                    optDouble(e, "pull_strength", 0.0),
                    optDouble(e, "lift_strength", 0.0),
                    endPopDmgExpr.fallbackDouble(),
                    optDouble(e, "end_pop_knockback", 0.0),
                    recastDmgExpr.fallbackDouble(),
                    optDouble(e, "recast_force_strength", 0.0),
                    optDouble(e, "break_damage", 0.0),
                    optBool(e, "explode_on_expire", false),
                    optBool(e, "block_projectiles", false),
                    optBool(e, "repel_enemies", false),
                    optBool(e, "break_blocks", false),
                    optBool(e, "melee_damage_source", false),
                    optStr(e, "pulse_vfx_asset", ""),
                    optStr(e, "recast_vfx_asset", ""),
                    optStr(e, "secondary_vfx_asset", ""),
                    optStr(e, "length_param", ""),
                    parseSounds(optObj(e, "sounds")),
                    optBool(e, "bypass_vanilla_iframes", false),
                    optNonNegativeInt(e, "hit_icd_ticks", 0),
                    minDmgExpr,
                    maxDmgExpr,
                    directBonusExpr,
                    endPopDmgExpr,
                    recastDmgExpr,
                    healExpr
            );
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return StageEffectSpec.NONE;
        }
    }

    private static SoundCueSpec parseSounds(JsonObject s) {
        if (s == null) return SoundCueSpec.DEFAULT;
        onlyKeysIn(s, Set.of("cast", "pulse", "impact", "end"), "effects.sounds");
        return new SoundCueSpec(
                optStr(s, "cast", ""),
                optStr(s, "pulse", ""),
                optStr(s, "impact", ""),
                optStr(s, "end", "")
        );
    }

    private static StageTransitions parseTransitions(ParseSink sink, JsonObject t, String path) {
        if (t == null) return StageTransitions.NONE;
        onlyKeysIn(t, TRANSITIONS_KEYS, "transitions");
        return new StageTransitions(
                parseTransitionTarget(t, "on_ground_hover"),
                parseTransitionRoutes(sink, t, "on_block_hit", path),
                parseTransitionRoutes(sink, t, "on_entity_hit", path),
                parseTransitionRoutes(sink, t, "on_expire", path),
                parseTransitionTarget(t, "on_recast"),
                parseTransitionTarget(t, "on_kill")
        );
    }

    private static StageTransitions.Routes parseTransitionRoutes(ParseSink sink, JsonObject root, String field, String parent) {
        if (!root.has(field)) return StageTransitions.Routes.NONE;
        String path = parent + "." + field;
        JsonElement el = root.get(field);
        boolean indexed = el.isJsonArray();
        if (!indexed && (!el.isJsonObject() || !el.getAsJsonObject().has("when"))) {
            try {
                return StageTransitions.Routes.direct(parseTransitionTarget(root, field));
            } catch (RuntimeException ex) {
                sink.error(path, ex.getMessage());
                return StageTransitions.Routes.NONE;
            }
        }
        int count = indexed ? el.getAsJsonArray().size() : 1;
        if (count < 1 || count > StageTransitions.Routes.MAX_BRANCHES) {
            sink.error(path, "Expected 1 to " + StageTransitions.Routes.MAX_BRANCHES + " transition branches");
            return StageTransitions.Routes.NONE;
        }
        List<StageTransitions.Branch> branches = new ArrayList<>(count);
        TransitionConditionBudget budget = new TransitionConditionBudget();
        for (int i = 0; i < count; i++) {
            String branchPath = indexed ? path + "[" + i + "]" : path;
            JsonElement entry = indexed ? el.getAsJsonArray().get(i) : el;
            if (!entry.isJsonObject()) {
                sink.error(branchPath, "Transition branch must be an object with a destination 'to'");
                continue;
            }
            JsonObject obj = entry.getAsJsonObject();
            sink.checkOnlyKeys(obj, Set.of("to", "signal", "exclude_trigger_target", "when"), branchPath, "transition branch");
            if (obj.has("when") && !budget.accept(obj.get("when"), 1)) {
                sink.error(branchPath + ".when", "Transition conditions exceed 16 levels or 256 nodes per event");
                return StageTransitions.Routes.NONE;
            }
            ConditionSpec when = obj.has("when")
                    ? SkillEffectAndStatusReader.parseConditionCollecting(sink, obj.get("when"), branchPath + ".when")
                    : null;
            if (when == null && i < count - 1) {
                sink.error(branchPath, "Unconditional fallback must be the final transition branch");
                continue;
            }
            if (!obj.has("to") || !obj.get("to").isJsonPrimitive() || !obj.getAsJsonPrimitive("to").isString()
                    || obj.get("to").getAsString().isBlank()) {
                sink.error(branchPath + ".to", "Branch requires a nonblank stage id");
                continue;
            }
            try {
                branches.add(new StageTransitions.Branch(when, new StageTransitions.Target(str(obj, "to"),
                        optStr(obj, "signal", ""), optBool(obj, "exclude_trigger_target", false))));
            } catch (RuntimeException ex) {
                sink.error(branchPath, ex.getMessage());
            }
        }
        return new StageTransitions.Routes(branches, indexed);
    }

    private static final class TransitionConditionBudget {
        private int remaining = 256;

        boolean accept(JsonElement el, int depth) {
            if (--remaining < 0 || depth > 16) return false;
            if (!el.isJsonObject()) return true;
            JsonObject obj = el.getAsJsonObject();
            for (String op : List.of("all_of", "any_of")) {
                JsonElement value = obj.get(op);
                if (value != null && value.isJsonArray()) {
                    for (JsonElement child : value.getAsJsonArray()) {
                        if (!accept(child, depth + 1)) return false;
                    }
                }
            }
            return !obj.has("not") || accept(obj.get("not"), depth + 1);
        }
    }

    private static StageTransitions.Target parseTransitionTarget(JsonObject root, String field) {
        if (!root.has(field)) return StageTransitions.Target.NONE;
        JsonElement el = root.get(field);
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return new StageTransitions.Target(el.getAsString(), "");
        }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            onlyKeysIn(o, Set.of("to", "signal", "exclude_trigger_target"), "transitions." + field);
            return new StageTransitions.Target(
                    str(o, "to"),
                    optStr(o, "signal", ""),
                    optBool(o, "exclude_trigger_target", false));
        }
        throw new IllegalArgumentException("transitions." + field + " must be a stage id string or {to, signal}");
    }
}
