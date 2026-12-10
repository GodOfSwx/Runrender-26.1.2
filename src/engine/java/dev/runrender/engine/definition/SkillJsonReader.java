package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.CasterEchoSpec;
import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.DamageImmunity;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.GroundAlignmentSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.HomingSpec;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.CloneSelfSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SoundCueSpec;
import dev.runrender.engine.model.SpawnPatternSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.model.SustainSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.model.TargetFilter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Parses datapack skill specifications ({@code schema_version: 2}) and global engine config JSON cleanly. */
public final class SkillJsonReader {
    private static final Set<String> ROOT_KEYS = Set.of(
            "$schema", "schema_version", "id", "display_name", "abstract", "extends", "variables",
            "cooldown_ticks", "energy_cost",
            "interrupt_damage", "max_charges", "charge", "stage", "stages", "mobility", "vfx",
            "allow_lock_on", "damage_immunity", "target_filter", "on_cast_statuses",
            "on_hit_statuses", "detonate_marks", "recast", "hit_triggers", "cast_origin",
            "displacements", "combo_chain", "sustain", "cast_phase", "passive_ids", "caster_echo"
    );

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

    private record ParseSink(String skillId, List<Diagnostic> out) {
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

    private SkillJsonReader() {}

    public static SkillSpec parseSkill(String json) {
        return parseSkill(json, null);
    }

    public static SkillSpec parseSkill(String json, String fallbackId) {
        JsonObject root = rootObject(json);
        String rawId = fallbackId;
        if (root.has("id") && root.get("id").isJsonPrimitive() && root.get("id").getAsJsonPrimitive().isString()) {
            String candidate = root.get("id").getAsString().trim();
            if (!candidate.isEmpty()) rawId = candidate;
        }
        String effectiveId = (rawId == null || rawId.isBlank()) ? "<inline>" : rawId;
        JsonObject preprocessed = SkillPreprocessor.preprocessSingle(root, effectiveId);
        List<Diagnostic> diags = new ArrayList<>();
        SkillSpec spec = parseSkillCollecting(preprocessed, fallbackId, diags);
        for (int i = 0; i < diags.size(); i++) {
            Diagnostic d = diags.get(i);
            if (d.isError()) {
                throw new IllegalArgumentException(d.jsonPath() + ": " + d.message());
            }
        }
        if (spec == null) {
            throw new IllegalArgumentException("Failed to parse skill '" + effectiveId + "'");
        }
        return spec;
    }

    public static SkillSpec parseSkillCollecting(JsonObject root, String fallbackId, List<Diagnostic> out) {
        String id = fallbackId;
        if (root.has("id")) {
            JsonElement idEl = root.get("id");
            if (idEl.isJsonPrimitive() && idEl.getAsJsonPrimitive().isString()) {
                String candidate = idEl.getAsString();
                if (!candidate.isBlank()) id = candidate;
            }
        }
        String skillLabel = (id == null || id.isBlank()) ? "<unknown>" : id;
        ParseSink sink = new ParseSink(skillLabel, out);

        try {
            int schema = optInt(root, "schema_version", 2);
            if (schema != 2) {
                sink.error("$.schema_version", "Unsupported skill schema_version: " + schema + " (expected 2)");
            }
        } catch (RuntimeException ex) {
            sink.error("$.schema_version", ex.getMessage());
        }
        sink.checkOnlyKeys(root, ROOT_KEYS, "$", "skill");

        if (root.has("id")) {
            JsonElement idEl = root.get("id");
            if (!idEl.isJsonPrimitive() || !idEl.getAsJsonPrimitive().isString() || idEl.getAsString().isBlank()) {
                sink.error("$.id", "Skill id must be a non-blank string");
            }
        } else if (id == null || id.isBlank()) {
            sink.error("$.id", "Skill id is required");
            id = "runrender:invalid_id";
        }

        String displayName = safeOptStr(sink, root, "display_name", id, "$.display_name");
        ExprValue cooldownExpr = optExpr(sink, root, "cooldown_ticks", "$.cooldown_ticks", ExprValue.constant(20), 0.0, 20.0 * 300.0, true);
        ExprValue energyCostExpr = optExpr(sink, root, "energy_cost", "$.energy_cost", ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);

        double interruptDamage = 4.0;
        try {
            interruptDamage = optDouble(root, "interrupt_damage", 4.0);
            if (interruptDamage < 0.0) {
                sink.error("$.interrupt_damage", "Invalid interrupt_damage: " + interruptDamage);
                interruptDamage = 4.0;
            }
        } catch (RuntimeException ex) {
            sink.error("$.interrupt_damage", ex.getMessage());
        }

        int maxCharges = 1;
        try {
            maxCharges = optInt(root, "max_charges", 1);
            if (maxCharges < 1 || maxCharges > 16) {
                sink.error("$.max_charges", "Invalid max_charges: " + maxCharges);
                maxCharges = 1;
            }
        } catch (RuntimeException ex) {
            sink.error("$.max_charges", ex.getMessage());
        }

        boolean allowLockOn = true;
        try {
            allowLockOn = optBool(root, "allow_lock_on", true);
        } catch (RuntimeException ex) {
            sink.error("$.allow_lock_on", ex.getMessage());
        }

        boolean singleStageSyntax = root.has("stage") && !root.has("stages");
        List<SkillStageSpec> stages = parseStagesCollecting(sink, root);

        SkillSpec.ChargeSpec charge = SkillSpec.ChargeSpec.INSTANT;
        try {
            charge = parseCharge(optObj(root, "charge"));
        } catch (RuntimeException ex) {
            sink.error("$.charge", ex.getMessage());
        }

        SkillSpec.MobilitySpec mobility = SkillSpec.MobilitySpec.NONE;
        try {
            mobility = parseMobility(optObj(root, "mobility"));
        } catch (RuntimeException ex) {
            sink.error("$.mobility", ex.getMessage());
        }

        SkillSpec.VfxBinding vfx = parseVfxCollecting(sink, root);

        DamageImmunity immunity = DamageImmunity.NONE;
        try {
            immunity = parseDamageImmunity(root);
        } catch (RuntimeException ex) {
            sink.error("$.damage_immunity", ex.getMessage());
        }

        TargetFilter targetFilter = TargetFilter.DEFAULT;
        try {
            targetFilter = parseTargetFilter(root);
        } catch (RuntimeException ex) {
            sink.error("$.target_filter", ex.getMessage());
        }

        StatusSpec.SkillStatuses statuses = parseStatusesCollecting(sink, root);
        RecastSpec recast = parseRecastCollecting(sink, root);
        List<HitTriggerSpec> hitTriggers = parseHitTriggersCollecting(sink, root);

        CastOriginSpec castOrigin = null;
        try {
            castOrigin = parseCastOrigin(optObj(root, "cast_origin"));
        } catch (RuntimeException ex) {
            sink.error("$.cast_origin", ex.getMessage());
        }

        List<DisplacementSpec> displacements = List.of();
        try {
            displacements = parseDisplacements(root);
        } catch (RuntimeException ex) {
            sink.error("$.displacements", ex.getMessage());
        }

        ComboChainSpec comboChain = parseComboChainCollecting(sink, root, energyCostExpr);

        SustainSpec sustain = SustainSpec.NONE;
        try {
            sustain = parseSustain(optObj(root, "sustain"));
        } catch (RuntimeException ex) {
            sink.error("$.sustain", ex.getMessage());
        }

        CastPhaseSpec castPhase = CastPhaseSpec.NONE;
        try {
            castPhase = parseCastPhase(optObj(root, "cast_phase"));
        } catch (RuntimeException ex) {
            sink.error("$.cast_phase", ex.getMessage());
        }
        CasterEchoSpec casterEcho = null;
        if (root.has("caster_echo")) {
            try {
                JsonObject e = obj(root, "caster_echo");
                onlyKeysIn(e, Set.of("mode", "duration_ticks", "interval_ticks", "max_actions", "amount", "range"), "caster_echo");
                casterEcho = new CasterEchoSpec(CasterEchoSpec.Mode.valueOf(str(e, "mode").toUpperCase(Locale.ROOT)),
                        e.has("duration_ticks") ? number(e, "duration_ticks").getAsBigDecimal().intValueExact() : 80,
                        e.has("interval_ticks") ? number(e, "interval_ticks").getAsBigDecimal().intValueExact() : 12,
                        e.has("max_actions") ? number(e, "max_actions").getAsBigDecimal().intValueExact() : 3,
                        e.has("amount") ? number(e, "amount").getAsDouble() : 2,
                        e.has("range") ? number(e, "range").getAsDouble() : 6);
                if (casterEcho.mode() == CasterEchoSpec.Mode.SUPPORT_HEAL && !targetFilter.allowsSelf()) {
                    sink.error("$.caster_echo.mode", "SUPPORT_HEAL requires SELF_ONLY or ALLY_AND_SELF target_filter");
                }
            } catch (RuntimeException ex) {
                sink.error("$.caster_echo", ex.getMessage());
            }
        }
        List<String> passiveIds = safeOptStrList(sink, root, "passive_ids", "$.passive_ids");

        if (stages.isEmpty()) {
            return null;
        }
        SkillSpec spec;
        try {
            spec = new SkillSpec(
                    id, displayName, cooldownExpr.isConstant() ? (int) Math.round(cooldownExpr.constantValue()) : 0,
                    energyCostExpr.fallbackDouble(), interruptDamage, maxCharges,
                    charge, stages, mobility, vfx,
                    allowLockOn, immunity, targetFilter,
                    statuses, recast, hitTriggers, castOrigin, displacements,
                    comboChain, sustain, castPhase, cooldownExpr, energyCostExpr, passiveIds, casterEcho
            );
        } catch (SkillSpec.UnknownTransitionStage ex) {
            sink.error(ex.jsonPath(singleStageSyntax), ex.getMessage());
            return null;
        } catch (RuntimeException ex) {
            sink.error("$", ex.getMessage());
            return null;
        }

        SkillValidator.validate(spec, singleStageSyntax, out);
        return spec;
    }

    private static SkillSpec.VfxBinding parseVfxCollecting(ParseSink sink, JsonObject root) {
        JsonObject vObj = null;
        try {
            vObj = optObj(root, "vfx");
        } catch (RuntimeException ex) {
            sink.error("$.vfx", ex.getMessage());
        }
        if (vObj == null) {
            if (!root.has("vfx")) sink.error("$.vfx", "Missing object 'vfx'");
            return new SkillSpec.VfxBinding("runrender:arcane_lance", "release", "hit", "", 0.65, 1.35, 1.5);
        }
        sink.checkOnlyKeys(vObj, Set.of("asset", "release_signal", "hit_signal", "charge_param",
                "min_param_scale", "max_param_scale", "tail_seconds"), "$.vfx", "vfx");
        try {
            return new SkillSpec.VfxBinding(
                    str(vObj, "asset"),
                    optStr(vObj, "release_signal", "release"),
                    optStr(vObj, "hit_signal", "hit"),
                    optStr(vObj, "charge_param", ""),
                    optDouble(vObj, "min_param_scale", 0.65),
                    optDouble(vObj, "max_param_scale", 1.35),
                    optDouble(vObj, "tail_seconds", 1.5)
            );
        } catch (RuntimeException ex) {
            sink.error("$.vfx", ex.getMessage());
            return new SkillSpec.VfxBinding("runrender:arcane_lance", "release", "hit", "", 0.65, 1.35, 1.5);
        }
    }

    private static List<SkillStageSpec> parseStagesCollecting(ParseSink sink, JsonObject root) {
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
        List<EffectSpec> onHitEffects = parseEffectListCollecting(sink, o, "on_hit_effects", path + ".on_hit_effects");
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
                    SpawnPatternSpec.SINGLE, Set.of(), true, List.of(), List.of()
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
                mode, count.isConstant() ? (int) count.constantValue() : 1,
                optDouble(o, "spread_angle_deg", mode == SpawnPatternSpec.Mode.RING ? 360.0 : 45.0),
                optDouble(o, "radius", mode == SpawnPatternSpec.Mode.RING ? 2.5 : 0.0),
                optDouble(o, "spacing", 1.0),
                optNonNegativeInt(o, "stagger_interval_ticks", mode == SpawnPatternSpec.Mode.STAGGERED_SALVO ? 3 : 0),
                optLong(o, "seed", 0L), count, optDouble(o, "nearby_radius", SpawnPatternSpec.DEFAULT_NEARBY_RADIUS)
        );
    }

    private static Set<String> parseTagSet(JsonObject owner, String member) {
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
            ConditionSpec when = obj.has("when") ? parseConditionCollecting(sink, obj.get("when"), branchPath + ".when") : null;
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
            if (!el.isJsonObject()) return true; // The condition reader diagnoses the shape.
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

    private static CastOriginSpec parseCastOrigin(JsonObject o) {
        if (o == null) return null;
        onlyKeysIn(o, Set.of("base", "right_offset", "up_offset", "forward_offset", "mirror_main_arm"), "cast_origin");
        CastOriginSpec.Base base = CastOriginSpec.Base.valueOf(
                optStr(o, "base", "EYES").toUpperCase(Locale.ROOT));
        boolean handOrShoulder = base == CastOriginSpec.Base.HAND || base == CastOriginSpec.Base.SHOULDER;
        double defRight = switch (base) {
            case HAND -> 0.36;
            case SHOULDER -> 0.45;
            default -> 0.0;
        };
        double defUp = switch (base) {
            case HAND -> -0.34;
            case SHOULDER -> -0.18;
            default -> 0.0;
        };
        double defFwd = switch (base) {
            case HAND -> 0.50;
            case SHOULDER -> 0.25;
            case BACK_RING -> -0.60;
            default -> 0.0;
        };
        return new CastOriginSpec(
                base,
                optDouble(o, "right_offset", defRight),
                optDouble(o, "up_offset", defUp),
                optDouble(o, "forward_offset", defFwd),
                optBool(o, "mirror_main_arm", handOrShoulder)
        );
    }

    private static StatusSpec.SkillStatuses parseStatusesCollecting(ParseSink sink, JsonObject root) {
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

    private static List<StatusSpec.Entry> parseStatusEntryListCollecting(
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

    private static StatusSpec.Entry parseSingleStatusEntryCollecting(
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
        JsonArray arr = arr(root, member);
        List<StatusSpec.Entry> list = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            JsonObject o = objItem(el, member);
            onlyKeysIn(o, Set.of("id", "kind", "duration_ticks", "tick_interval_ticks",
                    "potency", "max_stacks", "stack_rule", "vfx_asset", "trigger", "icd_ticks", "tags", "stat_modifiers"),
                    member);
            StatusSpec.EffectKind kind = StatusSpec.EffectKind.valueOf(str(o, "kind").toUpperCase(Locale.ROOT));
            StatusSpec.StackRule stackRule = o.has("stack_rule")
                    ? StatusSpec.StackRule.valueOf(str(o, "stack_rule").toUpperCase(Locale.ROOT))
                    : null;
            HitOutcome.Condition trigger = parseHitCondition(o);
            double potency = optDouble(o, "potency", 0.0);
            list.add(new StatusSpec.Entry(
                    str(o, "id"),
                    kind,
                    ticks(o, "duration_ticks"),
                    optNonNegativeInt(o, "tick_interval_ticks", 20),
                    potency,
                    optInt(o, "max_stacks", 1),
                    stackRule,
                    optStr(o, "vfx_asset", ""),
                    trigger,
                    optNonNegativeInt(o, "icd_ticks", 0),
                    parseTagSet(o, "tags"),
                    ExprValue.constant(potency),
                    parseStatModifiers(optObj(o, "stat_modifiers"))
            ));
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

    private static TargetFilter parseTargetFilter(JsonObject root) {
        if (!root.has("target_filter")) return TargetFilter.DEFAULT;
        JsonObject tf = obj(root, "target_filter");
        onlyKeysIn(tf, Set.of("mode", "exclude_tamed", "exclude_allies", "exclude_villagers",
                "exclude_armor_stands", "respect_pvp_rule"), "target_filter");
        TargetFilter.Mode mode = TargetFilter.Mode.valueOf(
                optStr(tf, "mode", "NON_ALLY").toUpperCase(Locale.ROOT));
        TargetFilter base = TargetFilter.defaultsFor(mode);
        return new TargetFilter(
                mode,
                optBool(tf, "exclude_tamed", base.excludeTamed()),
                optBool(tf, "exclude_allies", base.excludeAllies()),
                optBool(tf, "exclude_villagers", base.excludeVillagers()),
                optBool(tf, "exclude_armor_stands", base.excludeArmorStands()),
                optBool(tf, "respect_pvp_rule", base.respectPvpRule())
        );
    }

    private static void onlyKeysIn(JsonObject obj, Set<String> allowed, String blockName) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown " + blockName + " field: " + key);
            }
        }
    }

    private static DamageImmunity parseDamageImmunity(JsonObject root) {
        if (!root.has("damage_immunity")) return DamageImmunity.NONE;
        JsonObject rules = obj(root, "damage_immunity");
        onlyKeys(rules, Set.of("on_cast", "on_incoming_hit"));
        DamageImmunity.OnCast cast = null;
        DamageImmunity.OnIncomingHit hit = null;
        if (rules.has("on_cast")) {
            JsonObject c = obj(rules, "on_cast");
            onlyKeys(c, Set.of("duration_ticks", "damage_tag", "max_hits",
                    "energy_cost", "energy_per_damage",
                    "knockback_radius", "knockback_strength", "knockback_lift", "block_vfx_asset",
                    "heal_amount", "cooldown_reduction_ticks", "reflect_damage"));
            cast = new DamageImmunity.OnCast(
                    ticks(c, "duration_ticks"),
                    damageTag(c),
                    optNonNegativeInt(c, "max_hits", 0),
                    parseBlockReaction(c));
        }
        if (rules.has("on_incoming_hit")) {
            JsonObject h = obj(rules, "on_incoming_hit");
            onlyKeys(h, Set.of("health_below", "cooldown_ticks", "damage_tag",
                    "duration_ticks", "max_hits", "always_active",
                    "energy_cost", "energy_per_damage",
                    "knockback_radius", "knockback_strength", "knockback_lift", "block_vfx_asset",
                    "heal_amount", "cooldown_reduction_ticks", "reflect_damage"));
            hit = new DamageImmunity.OnIncomingHit(
                    number(h, "health_below").getAsDouble(),
                    ticks(h, "cooldown_ticks"),
                    damageTag(h),
                    optNonNegativeInt(h, "duration_ticks", 0),
                    optNonNegativeInt(h, "max_hits", 0),
                    optBool(h, "always_active", false),
                    parseBlockReaction(h));
        }
        if (cast == null && hit == null) throw new IllegalArgumentException("damage_immunity requires a trigger");
        return new DamageImmunity(cast, hit);
    }

    private static DamageImmunity.BlockReaction parseBlockReaction(JsonObject o) {
        double energyCost = o.has("energy_cost") ? number(o, "energy_cost").getAsDouble() : 0.0;
        double energyPerDamage = o.has("energy_per_damage") ? number(o, "energy_per_damage").getAsDouble() : 0.0;
        double kbRadius = o.has("knockback_radius") ? number(o, "knockback_radius").getAsDouble() : 0.0;
        double kbStrength = o.has("knockback_strength") ? number(o, "knockback_strength").getAsDouble() : 0.0;
        double kbLift = o.has("knockback_lift") ? number(o, "knockback_lift").getAsDouble() : 0.0;
        String blockVfx = o.has("block_vfx_asset") ? str(o, "block_vfx_asset") : "";
        double healAmount = o.has("heal_amount") ? number(o, "heal_amount").getAsDouble() : 0.0;
        int cdReduce = optNonNegativeInt(o, "cooldown_reduction_ticks", 0);
        double reflect = o.has("reflect_damage") ? number(o, "reflect_damage").getAsDouble() : 0.0;
        if (energyCost == 0.0 && energyPerDamage == 0.0 && kbRadius == 0.0
                && kbStrength == 0.0 && kbLift == 0.0 && blockVfx.isEmpty()
                && healAmount == 0.0 && cdReduce == 0 && reflect == 0.0) {
            return DamageImmunity.BlockReaction.NONE;
        }
        return new DamageImmunity.BlockReaction(
                energyCost, energyPerDamage, kbRadius, kbStrength, kbLift, blockVfx,
                healAmount, cdReduce, reflect);
    }

    private static int optNonNegativeInt(JsonObject obj, String field, int def) {
        if (!obj.has(field)) return def;
        int n = optInt(obj, field, def);
        if (n < 0) throw new IllegalArgumentException(field + " must be a non-negative whole number");
        return n;
    }

    private static void onlyKeys(JsonObject obj, Set<String> allowed) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) throw new IllegalArgumentException("Unknown damage_immunity field: " + key);
        }
    }

    private static String damageTag(JsonObject rule) {
        return rule.has("damage_tag") ? str(rule, "damage_tag") : null;
    }

    private static JsonElement number(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Missing numeric '" + key + "'");
        }
        return value;
    }

    private static int ticks(JsonObject obj, String key) {
        try {
            return number(obj, key).getAsBigDecimal().intValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(key + " must be a whole number of ticks in the integer range", ex);
        }
    }

    public static SkillSpec.EngineResourceConfig parseEngineConfig(String json) {
        JsonObject root = rootObject(json);
        int schema = optInt(root, "schema_version", 1);
        if (schema != 1) {
            throw new IllegalArgumentException("Unsupported skill_engine schema_version: " + schema);
        }
        onlyKeysIn(root, Set.of("schema_version", "max_energy", "regen_per_tick",
                "default_skill", "input_buffer_ticks", "default_passives"), "skill_engine");
        return new SkillSpec.EngineResourceConfig(
                optDouble(root, "max_energy", SkillSpec.EngineResourceConfig.DEFAULT.maxEnergy()),
                optDouble(root, "regen_per_tick", SkillSpec.EngineResourceConfig.DEFAULT.regenPerTick()),
                optStr(root, "default_skill", SkillSpec.EngineResourceConfig.DEFAULT.defaultSkill()),
                optNonNegativeInt(root, "input_buffer_ticks", SkillSpec.EngineResourceConfig.DEFAULT_INPUT_BUFFER_TICKS),
                optStrList(root, "default_passives")
        );
    }

    private static ComboChainSpec parseComboChainCollecting(
            ParseSink sink, JsonObject root, ExprValue rootEnergyExpr
    ) {
        JsonObject o = safeOptObj(sink, root, "combo_chain", "$.combo_chain");
        if (o == null) return ComboChainSpec.NONE;
        sink.checkOnlyKeys(o, Set.of("steps", "window_ticks", "step_cooldown_ticks"), "$.combo_chain", "combo_chain");
        JsonArray arr;
        try {
            arr = arr(o, "steps");
        } catch (RuntimeException ex) {
            sink.error("$.combo_chain.steps", ex.getMessage());
            return ComboChainSpec.NONE;
        }
        if (arr.isEmpty()) {
            sink.error("$.combo_chain.steps", "combo_chain.steps must contain at least one step");
            return ComboChainSpec.NONE;
        }
        int defWindow = 40;
        int defStepCd = 4;
        try { defWindow = optNonNegativeInt(o, "window_ticks", 40); }
        catch (RuntimeException ex) { sink.error("$.combo_chain.window_ticks", ex.getMessage()); }
        try { defStepCd = optNonNegativeInt(o, "step_cooldown_ticks", 4); }
        catch (RuntimeException ex) { sink.error("$.combo_chain.step_cooldown_ticks", ex.getMessage()); }

        List<ComboChainSpec.Step> steps = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String sp = "$.combo_chain.steps[" + i + "]";
            JsonObject so;
            try {
                so = objItem(arr.get(i), "combo_chain.steps");
            } catch (RuntimeException ex) {
                sink.error(sp, ex.getMessage());
                continue;
            }
            sink.checkOnlyKeys(so, Set.of("stage", "window_ticks", "step_cooldown_ticks", "energy_cost"), sp, "combo_chain.steps");
            ExprValue defCost = i == 0 ? rootEnergyExpr : ExprValue.ZERO;
            ExprValue stepCost = optExpr(sink, so, "energy_cost", sp + ".energy_cost", defCost, 0.0, Double.POSITIVE_INFINITY, false);
            try {
                steps.add(new ComboChainSpec.Step(
                        str(so, "stage"),
                        optNonNegativeInt(so, "window_ticks", defWindow),
                        optNonNegativeInt(so, "step_cooldown_ticks", defStepCd),
                        stepCost.fallbackDouble(),
                        stepCost
                ));
            } catch (RuntimeException ex) {
                sink.error(sp, ex.getMessage());
            }
        }
        if (steps.isEmpty()) return ComboChainSpec.NONE;
        try {
            return new ComboChainSpec(steps);
        } catch (RuntimeException ex) {
            sink.error("$.combo_chain", ex.getMessage());
            return ComboChainSpec.NONE;
        }
    }

    private static SustainSpec parseSustain(JsonObject o) {
        if (o == null) return SustainSpec.NONE;
        onlyKeysIn(o, Set.of("mode", "energy_per_tick", "tick_interval_ticks", "max_duration_ticks",
                "min_duration_ticks", "repeat_interval_ticks", "interrupt_on"), "sustain");
        SustainSpec.Mode mode = SustainSpec.Mode.valueOf(str(o, "mode").toUpperCase(Locale.ROOT));
        if (mode == SustainSpec.Mode.NONE) return SustainSpec.NONE;
        Set<SustainSpec.InterruptCondition> interrupts = EnumSet.noneOf(SustainSpec.InterruptCondition.class);
        if (o.has("interrupt_on")) {
            for (String raw : parseTagSet(o, "interrupt_on")) {
                interrupts.add(SustainSpec.InterruptCondition.valueOf(raw.toUpperCase(Locale.ROOT)));
            }
        }
        return new SustainSpec(
                mode,
                optDouble(o, "energy_per_tick", 0.5),
                optInt(o, "tick_interval_ticks", 1),
                optNonNegativeInt(o, "max_duration_ticks", 0),
                optNonNegativeInt(o, "min_duration_ticks", 0),
                optNonNegativeInt(o, "repeat_interval_ticks", 0),
                interrupts.isEmpty() ? SustainSpec.DEFAULT_INTERRUPTS : interrupts
        );
    }

    private static CastPhaseSpec parseCastPhase(JsonObject o) {
        if (o == null) return CastPhaseSpec.NONE;
        onlyKeysIn(o, Set.of("windup_ticks", "active_ticks", "recovery_ticks",
                "lock_move", "lock_aim", "lock_cast", "cancelable"), "cast_phase");
        return new CastPhaseSpec(
                optNonNegativeInt(o, "windup_ticks", 0),
                optNonNegativeInt(o, "active_ticks", 0),
                optNonNegativeInt(o, "recovery_ticks", 0),
                optBool(o, "lock_move", false),
                optBool(o, "lock_aim", false),
                optBool(o, "lock_cast", false),
                optBool(o, "cancelable", true)
        );
    }

    private static SkillSpec.ChargeSpec parseCharge(JsonObject cObj) {
        if (cObj == null) return SkillSpec.ChargeSpec.INSTANT;
        onlyKeysIn(cObj, Set.of("min_ticks", "max_ticks", "auto_release_at_max"), "charge");
        return new SkillSpec.ChargeSpec(
                optInt(cObj, "min_ticks", 0),
                optInt(cObj, "max_ticks", 0),
                optBool(cObj, "auto_release_at_max", false)
        );
    }

    private static RecastSpec parseRecastCollecting(ParseSink sink, JsonObject root) {
        JsonObject rObj = safeOptObj(sink, root, "recast", "$.recast");
        if (rObj == null) return RecastSpec.NONE;
        sink.checkOnlyKeys(rObj, Set.of("enabled", "window_ticks", "min_delay_ticks",
                "energy_cost", "end_on_recast", "recast_vfx_asset"), "$.recast", "recast");
        try {
            boolean enabled = optBool(rObj, "enabled", true);
            if (!enabled) return RecastSpec.NONE;
            ExprValue energyExpr = optExpr(sink, rObj, "energy_cost", "$.recast.energy_cost",
                    ExprValue.ZERO, 0.0, Double.POSITIVE_INFINITY, false);
            return new RecastSpec(
                    true,
                    optNonNegativeInt(rObj, "window_ticks", 0),
                    optNonNegativeInt(rObj, "min_delay_ticks", 4),
                    energyExpr.fallbackDouble(),
                    optBool(rObj, "end_on_recast", true),
                    optStr(rObj, "recast_vfx_asset", ""),
                    energyExpr
            );
        } catch (RuntimeException ex) {
            sink.error("$.recast", ex.getMessage());
            return RecastSpec.NONE;
        }
    }

    private static List<HitTriggerSpec> parseHitTriggersCollecting(ParseSink sink, JsonObject root) {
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

    private static List<DisplacementSpec> parseDisplacements(JsonObject root) {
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

    public static StatusReactionSpec parseReaction(String json, String fallbackId) {
        List<Diagnostic> diags = new ArrayList<>();
        StatusReactionSpec spec = parseReactionCollecting(json, fallbackId, diags);
        for (int i = 0; i < diags.size(); i++) {
            if (diags.get(i).isError()) {
                throw new IllegalArgumentException(diags.get(i).format());
            }
        }
        if (spec == null) {
            throw new IllegalArgumentException("Failed to parse skill_reaction");
        }
        return spec;
    }

    public static StatusReactionSpec parseReactionCollecting(String json, String fallbackId, List<Diagnostic> out) {
        JsonObject root;
        try {
            root = rootObject(json);
        } catch (RuntimeException ex) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR,
                    (fallbackId == null || fallbackId.isBlank()) ? "<reaction>" : fallbackId,
                    "$", ex.getMessage()));
            return null;
        }
        String label = fallbackId == null || fallbackId.isBlank() ? "<reaction>" : fallbackId;
        if (root.has("id") && root.get("id").isJsonPrimitive() && root.get("id").getAsJsonPrimitive().isString()) {
            String candidate = root.get("id").getAsString().trim();
            if (!candidate.isEmpty()) label = candidate;
        }
        ParseSink sink = new ParseSink(label, out);
        try {
            int schema = optInt(root, "schema_version", 1);
            if (schema != 1 && schema != 2) {
                sink.error("$.schema_version", "Unsupported skill_reaction schema_version: " + schema);
            }
        } catch (RuntimeException ex) {
            sink.error("$.schema_version", ex.getMessage());
        }
        sink.checkOnlyKeys(root, Set.of("$schema", "schema_version", "id", "enabled", "priority",
                "ordered", "icd_ticks", "existing", "incoming", "consume",
                "consume_existing_stacks", "effects"), "$", "skill_reaction");
        try {
            String id = root.has("id") ? str(root, "id") : fallbackId;
            if (id == null || id.isBlank()) {
                sink.error("$.id", "Reaction id is required");
                return null;
            }
            StatusReactionSpec.ConsumeMode consume = root.has("consume")
                    ? StatusReactionSpec.ConsumeMode.valueOf(str(root, "consume").toUpperCase(Locale.ROOT))
                    : StatusReactionSpec.ConsumeMode.BOTH;
            StatusReactionSpec.ReactionEffects effects = parseReactionEffectsCollecting(
                    sink, safeOptObj(sink, root, "effects", "$.effects"), "$.effects");
            return new StatusReactionSpec(
                    id,
                    optBool(root, "enabled", true),
                    optInt(root, "priority", 0),
                    optBool(root, "ordered", false),
                    optNonNegativeInt(root, "icd_ticks", 0),
                    parseReactionMatcher(obj(root, "existing"), "existing"),
                    parseReactionMatcher(obj(root, "incoming"), "incoming"),
                    consume,
                    optNonNegativeInt(root, "consume_existing_stacks", 0),
                    effects
            );
        } catch (RuntimeException ex) {
            sink.error("$", ex.getMessage());
            return null;
        }
    }

    private static StatusReactionSpec.Matcher parseReactionMatcher(JsonObject m, String name) {
        onlyKeysIn(m, Set.of("tags", "status_id", "min_stacks"), name);
        return new StatusReactionSpec.Matcher(
                parseTagSet(m, "tags"),
                optStr(m, "status_id", ""),
                optInt(m, "min_stacks", 1)
        );
    }

    private static StatusReactionSpec.ReactionEffects parseReactionEffectsCollecting(
            ParseSink sink, JsonObject e, String path
    ) {
        if (e == null) return StatusReactionSpec.ReactionEffects.NONE;
        sink.checkOnlyKeys(e, Set.of("damage", "aoe_radius", "aoe_damage", "vfx_asset",
                "sound", "apply_statuses", "extra_effects"), path, "reaction.effects");
        List<StatusSpec.Entry> applyStatuses = parseStatusEntryListCollecting(sink, e, "apply_statuses", path + ".apply_statuses");
        List<EffectSpec> extraEffects = parseEffectListCollecting(sink, e, "extra_effects", path + ".extra_effects");
        try {
            return new StatusReactionSpec.ReactionEffects(
                    optDouble(e, "damage", 0.0),
                    optDouble(e, "aoe_radius", 0.0),
                    optDouble(e, "aoe_damage", 0.0),
                    optStr(e, "vfx_asset", ""),
                    optStr(e, "sound", ""),
                    applyStatuses,
                    extraEffects
            );
        } catch (RuntimeException ex) {
            sink.error(path, ex.getMessage());
            return StatusReactionSpec.ReactionEffects.NONE;
        }
    }

    public static PassiveSpec parsePassive(String json, String fallbackId) {
        List<Diagnostic> diags = new ArrayList<>();
        PassiveSpec spec = parsePassiveCollecting(json, fallbackId, diags);
        for (int i = 0; i < diags.size(); i++) {
            if (diags.get(i).isError()) {
                throw new IllegalArgumentException(diags.get(i).format());
            }
        }
        if (spec == null) {
            throw new IllegalArgumentException("Failed to parse skill_passive");
        }
        return spec;
    }

    public static PassiveSpec parsePassiveCollecting(String json, String fallbackId, List<Diagnostic> out) {
        JsonObject root;
        try {
            root = rootObject(json);
        } catch (RuntimeException ex) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR,
                    (fallbackId == null || fallbackId.isBlank()) ? "<passive>" : fallbackId,
                    "$", ex.getMessage()));
            return null;
        }
        String id = fallbackId;
        if (root.has("id") && root.get("id").isJsonPrimitive() && root.get("id").getAsJsonPrimitive().isString()) {
            String candidate = root.get("id").getAsString().trim();
            if (!candidate.isEmpty()) id = candidate;
        }
        String label = (id == null || id.isBlank()) ? "<passive>" : id;
        ParseSink sink = new ParseSink(label, out);
        try {
            int schema = optInt(root, "schema_version", 1);
            if (schema != 1 && schema != 2) {
                sink.error("$.schema_version", "Unsupported skill_passive schema_version: " + schema);
            }
        } catch (RuntimeException ex) {
            sink.error("$.schema_version", ex.getMessage());
        }
        sink.checkOnlyKeys(root, Set.of("$schema", "schema_version", "id", "display_name", "enabled", "rules"),
                "$", "skill_passive");
        if (id == null || id.isBlank()) {
            sink.error("$.id", "Passive id is required");
            return null;
        }
        String displayName = safeOptStr(sink, root, "display_name", id, "$.display_name");
        boolean enabled = true;
        try {
            enabled = optBool(root, "enabled", true);
        } catch (RuntimeException ex) {
            sink.error("$.enabled", ex.getMessage());
        }
        JsonArray rulesArr;
        try {
            rulesArr = arr(root, "rules");
        } catch (RuntimeException ex) {
            sink.error("$.rules", ex.getMessage());
            return null;
        }
        List<PassiveSpec.Rule> rules = new ArrayList<>(rulesArr.size());
        for (int i = 0; i < rulesArr.size(); i++) {
            String rPath = "$.rules[" + i + "]";
            JsonObject ro;
            try {
                ro = objItem(rulesArr.get(i), "rules");
            } catch (RuntimeException ex) {
                sink.error(rPath, ex.getMessage());
                continue;
            }
            sink.checkOnlyKeys(ro, Set.of("hook", "when", "icd_ticks", "effects"), rPath, "passive.rule");
            PassiveSpec.Hook hook = null;
            try {
                hook = PassiveSpec.Hook.valueOf(str(ro, "hook").toUpperCase(Locale.ROOT));
            } catch (RuntimeException ex) {
                sink.error(rPath + ".hook", ex.getMessage());
            }
            ConditionSpec when = ro.has("when")
                    ? parseConditionCollecting(sink, ro.get("when"), rPath + ".when")
                    : ConditionSpec.TRUE;
            int icd = 0;
            try {
                icd = optNonNegativeInt(ro, "icd_ticks", 0);
            } catch (RuntimeException ex) {
                sink.error(rPath + ".icd_ticks", ex.getMessage());
            }
            List<EffectSpec> effects = parseEffectListCollecting(sink, ro, "effects", rPath + ".effects");
            if (hook != null) {
                try {
                    rules.add(new PassiveSpec.Rule(hook, when, icd, effects));
                } catch (RuntimeException ex) {
                    sink.error(rPath, ex.getMessage());
                }
            }
        }
        try {
            PassiveSpec passive = new PassiveSpec(id, displayName, enabled, rules);
            SkillValidator.validatePassive(passive, out);
            return passive;
        } catch (RuntimeException ex) {
            sink.error("$", ex.getMessage());
            return null;
        }
    }

    private static List<EffectSpec> parseEffectListCollecting(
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

    private static ConditionSpec parseConditionCollecting(ParseSink sink, JsonElement el, String path) {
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

    private static SkillSpec.MobilitySpec parseMobility(JsonObject mObj) {
        if (mObj == null) return SkillSpec.MobilitySpec.NONE;
        onlyKeysIn(mObj, Set.of("kind", "strength", "lift"), "mobility");
        String raw = optStr(mObj, "kind", "NONE").toUpperCase(Locale.ROOT);
        SkillSpec.MobilityKind kind = SkillSpec.MobilityKind.valueOf(raw);
        return new SkillSpec.MobilitySpec(kind, optDouble(mObj, "strength", 0.0), optDouble(mObj, "lift", 0.0));
    }

    private static JsonObject rootObject(String json) {
        JsonElement el = JsonParser.parseString(json);
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("Expected root JSON object");
        }
        return el.getAsJsonObject();
    }

    private static JsonArray arr(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonArray()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an array");
        }
        return el.getAsJsonArray();
    }

    private static JsonObject objItem(JsonElement el, String member) {
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Elements of '" + member + "' must be objects");
        }
        return el.getAsJsonObject();
    }

    private static JsonObject obj(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Missing object '" + member + "'");
        }
        return el.getAsJsonObject();
    }

    private static JsonObject optObj(JsonObject root, String member) {
        if (!root.has(member)) return null;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            throw new IllegalArgumentException("Field '" + member + "' must be an object");
        }
        return el.getAsJsonObject();
    }

    private static String str(JsonObject root, String member) {
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Missing string '" + member + "'");
        }
        return el.getAsString();
    }

    private static String optStr(JsonObject root, String member, String def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Field '" + member + "' must be a string");
        }
        return el.getAsString();
    }

    private static int optInt(JsonObject root, String member, int def) {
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

    private static long optLong(JsonObject root, String member, long def) {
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

    private static double optDouble(JsonObject root, String member, double def) {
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

    private static ExprValue optExpr(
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

    private static String safeOptStr(ParseSink sink, JsonObject root, String member, String def, String path) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            sink.error(path, "Field '" + member + "' must be a string");
            return def;
        }
        return el.getAsString();
    }

    private static JsonObject safeOptObj(ParseSink sink, JsonObject root, String member, String path) {
        if (!root.has(member)) return null;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonObject()) {
            sink.error(path, "Field '" + member + "' must be an object");
            return null;
        }
        return el.getAsJsonObject();
    }

    private static List<String> safeOptStrList(ParseSink sink, JsonObject root, String member, String path) {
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

    private static List<String> optStrList(JsonObject root, String member) {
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

    private static boolean optBool(JsonObject root, String member, boolean def) {
        if (!root.has(member)) return def;
        JsonElement el = root.get(member);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Field '" + member + "' must be a boolean");
        }
        return el.getAsBoolean();
    }
}
