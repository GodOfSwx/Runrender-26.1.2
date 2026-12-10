package dev.runrender.engine.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.engine.model.CasterEchoSpec;
import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.DamageImmunity;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.model.SustainSpec;
import dev.runrender.engine.model.TargetFilter;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dev.runrender.engine.definition.SkillJsonPrimitives.*;

/**
 * Public parser facade for datapack skill specifications ({@code schema_version: 2}),
 * engine resource config, status reactions, and passives.
 */
public final class SkillJsonReader {
    private static final Set<String> ROOT_KEYS = Set.of(
            "$schema", "schema_version", "id", "display_name", "abstract", "extends", "variables",
            "cooldown_ticks", "energy_cost",
            "interrupt_damage", "max_charges", "charge", "stage", "stages", "mobility", "vfx",
            "allow_lock_on", "damage_immunity", "target_filter", "on_cast_statuses",
            "on_hit_statuses", "detonate_marks", "recast", "hit_triggers", "cast_origin",
            "displacements", "combo_chain", "sustain", "cast_phase", "passive_ids", "caster_echo", "animation"
    );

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
        List<SkillStageSpec> stages = SkillStageReader.parseStagesCollecting(sink, root);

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

        StatusSpec.SkillStatuses statuses = SkillEffectAndStatusReader.parseStatusesCollecting(sink, root);
        RecastSpec recast = parseRecastCollecting(sink, root);
        List<HitTriggerSpec> hitTriggers = SkillEffectAndStatusReader.parseHitTriggersCollecting(sink, root);

        CastOriginSpec castOrigin = null;
        try {
            castOrigin = parseCastOrigin(optObj(root, "cast_origin"));
        } catch (RuntimeException ex) {
            sink.error("$.cast_origin", ex.getMessage());
        }

        List<DisplacementSpec> displacements = List.of();
        try {
            displacements = SkillEffectAndStatusReader.parseDisplacements(root);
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
        SkillAnimationSpec animation = SkillAnimationSpec.NONE;
        try {
            animation = parseAnimation(optObj(root, "animation"));
        } catch (RuntimeException ex) {
            sink.error("$.animation", ex.getMessage());
        }
        CasterEchoSpec casterEcho = null;
        if (root.has("caster_echo")) {
            try {
                JsonObject e = obj(root, "caster_echo");
                onlyKeysIn(e, Set.of("mode", "duration_ticks", "interval_ticks", "max_actions", "amount", "range"), "caster_echo");
                casterEcho = new CasterEchoSpec(
                        CasterEchoSpec.Mode.valueOf(str(e, "mode").toUpperCase(Locale.ROOT)),
                        e.has("duration_ticks") ? number(e, "duration_ticks").getAsBigDecimal().intValueExact() : 80,
                        e.has("interval_ticks") ? number(e, "interval_ticks").getAsBigDecimal().intValueExact() : 12,
                        e.has("max_actions") ? number(e, "max_actions").getAsBigDecimal().intValueExact() : 3,
                        e.has("amount") ? number(e, "amount").getAsDouble() : 2.0,
                        e.has("range") ? number(e, "range").getAsDouble() : 6.0);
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
                    comboChain, sustain, castPhase, cooldownExpr, energyCostExpr, passiveIds, casterEcho, animation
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

    private static DamageImmunity parseDamageImmunity(JsonObject root) {
        if (!root.has("damage_immunity")) return DamageImmunity.NONE;
        JsonObject rules = obj(root, "damage_immunity");
        onlyKeysIn(rules, Set.of("on_cast", "on_incoming_hit"), "damage_immunity");
        DamageImmunity.OnCast cast = null;
        DamageImmunity.OnIncomingHit hit = null;
        if (rules.has("on_cast")) {
            JsonObject c = obj(rules, "on_cast");
            onlyKeysIn(c, Set.of("duration_ticks", "damage_tag", "max_hits",
                    "energy_cost", "energy_per_damage",
                    "knockback_radius", "knockback_strength", "knockback_lift", "block_vfx_asset",
                    "heal_amount", "cooldown_reduction_ticks", "reflect_damage"), "damage_immunity");
            cast = new DamageImmunity.OnCast(
                    ticks(c, "duration_ticks"),
                    damageTag(c),
                    optNonNegativeInt(c, "max_hits", 0),
                    parseBlockReaction(c));
        }
        if (rules.has("on_incoming_hit")) {
            JsonObject h = obj(rules, "on_incoming_hit");
            onlyKeysIn(h, Set.of("health_below", "cooldown_ticks", "damage_tag",
                    "duration_ticks", "max_hits", "always_active",
                    "energy_cost", "energy_per_damage",
                    "knockback_radius", "knockback_strength", "knockback_lift", "block_vfx_asset",
                    "heal_amount", "cooldown_reduction_ticks", "reflect_damage"), "damage_immunity");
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

    private static String damageTag(JsonObject rule) {
        return rule.has("damage_tag") ? str(rule, "damage_tag") : null;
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

    private static SkillAnimationSpec parseAnimation(JsonObject o) {
        if (o == null) return SkillAnimationSpec.NONE;
        onlyKeysIn(o, Set.of("windup", "active", "cancel_on_interrupt"), "animation");
        return new SkillAnimationSpec(
                optStr(o, "windup", ""),
                optStr(o, "active", ""),
                optBool(o, "cancel_on_interrupt", true)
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

    private static SkillSpec.MobilitySpec parseMobility(JsonObject mObj) {
        if (mObj == null) return SkillSpec.MobilitySpec.NONE;
        onlyKeysIn(mObj, Set.of("kind", "strength", "lift"), "mobility");
        String raw = optStr(mObj, "kind", "NONE").toUpperCase(Locale.ROOT);
        SkillSpec.MobilityKind kind = SkillSpec.MobilityKind.valueOf(raw);
        return new SkillSpec.MobilitySpec(kind, optDouble(mObj, "strength", 0.0), optDouble(mObj, "lift", 0.0));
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
        List<StatusSpec.Entry> applyStatuses = SkillEffectAndStatusReader.parseStatusEntryListCollecting(
                sink, e, "apply_statuses", path + ".apply_statuses");
        List<EffectSpec> extraEffects = SkillEffectAndStatusReader.parseEffectListCollecting(
                sink, e, "extra_effects", path + ".extra_effects");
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
                    ? SkillEffectAndStatusReader.parseConditionCollecting(sink, ro.get("when"), rPath + ".when")
                    : ConditionSpec.TRUE;
            int icd = 0;
            try {
                icd = optNonNegativeInt(ro, "icd_ticks", 0);
            } catch (RuntimeException ex) {
                sink.error(rPath + ".icd_ticks", ex.getMessage());
            }
            List<EffectSpec> effects = SkillEffectAndStatusReader.parseEffectListCollecting(
                    sink, ro, "effects", rPath + ".effects");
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
}
