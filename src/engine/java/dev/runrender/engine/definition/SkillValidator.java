package dev.runrender.engine.definition;

import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Semantic validator collecting multi-error and warning {@link Diagnostic} entries for a parsed {@link SkillSpec}.
 */
public final class SkillValidator {
    private SkillValidator() {}

    public static void validate(SkillSpec spec, boolean singleStageSyntax, List<Diagnostic> out) {
        if (spec == null || out == null) return;
        String id = spec.id();

        checkVfxControl(id, "$.vfx.release_signal", spec.vfx().releaseSignal(), out);
        checkVfxControl(id, "$.vfx.hit_signal", spec.vfx().hitSignal(), out);
        checkVfxControl(id, "$.vfx.charge_param", spec.vfx().chargeParam(), out);
        checkNoTarget(spec.cooldownExpr(), id, "$.cooldown_ticks", out);
        checkNoOverkillWarning(spec.cooldownExpr(), id, "$.cooldown_ticks", out);
        checkNoTarget(spec.energyCostExpr(), id, "$.energy_cost", out);
        checkNoOverkillWarning(spec.energyCostExpr(), id, "$.energy_cost", out);
        if (spec.recast().enabled()) {
            checkNoTarget(spec.recast().energyCostExpr(), id, "$.recast.energy_cost", out);
            checkNoOverkillWarning(spec.recast().energyCostExpr(), id, "$.recast.energy_cost", out);
        }
        if (spec.comboChain().enabled()) {
            List<ComboChainSpec.Step> steps = spec.comboChain().steps();
            for (int i = 0; i < steps.size(); i++) {
                String p = "$.combo_chain.steps[" + i + "].energy_cost";
                checkNoTarget(steps.get(i).energyCostExpr(), id, p, out);
                checkNoOverkillWarning(steps.get(i).energyCostExpr(), id, p, out);
            }
        }
        List<StatusSpec.Entry> onCast = spec.statuses().onCast();
        for (int i = 0; i < onCast.size(); i++) {
            String p = "$.on_cast_statuses[" + i + "].potency";
            checkNoTarget(onCast.get(i).potencyExpr(), id, p, out);
            checkNoOverkillWarning(onCast.get(i).potencyExpr(), id, p, out);
        }
        List<StatusSpec.Entry> onHit = spec.statuses().onHit();
        for (int i = 0; i < onHit.size(); i++) {
            checkNoOverkillWarning(onHit.get(i).potencyExpr(), id, "$.on_hit_statuses[" + i + "].potency", out);
        }
        List<HitTriggerSpec> triggers = spec.hitTriggers();
        for (int i = 0; i < triggers.size(); i++) {
            HitTriggerSpec trig = triggers.get(i);
            checkNoOverkillWarning(trig.valueExpr(), id, "$.hit_triggers[" + i + "].value", out);
            if (trig.selfStatus() != null) {
                String p = "$.hit_triggers[" + i + "].status.potency";
                checkNoTarget(trig.selfStatus().potencyExpr(), id, p, out);
                checkNoOverkillWarning(trig.selfStatus().potencyExpr(), id, p, out);
            }
        }

        List<SkillStageSpec> stages = spec.stages();
        Map<String, Integer> stageIndices = new HashMap<>(stages.size());
        for (int i = 0; i < stages.size(); i++) {
            stageIndices.put(stages.get(i).id(), i);
        }

        for (int i = 0; i < stages.size(); i++) {
            SkillStageSpec stage = stages.get(i);
            String base = singleStageSyntax ? "$.stage" : "$.stages[" + i + "]";

            ExprValue radExpr = stage.detector().radiusExpr();
            checkNoTarget(radExpr, id, base + ".detector.radius", out);
            checkNoOverkillWarning(radExpr, id, base + ".detector.radius", out);
            if (radExpr.usesRadiusMult()) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING, id, base + ".detector.radius",
                        "Expression references 'radius_mult', which StageContext already multiplies externally on AMPLIFY"));
            }

            StageEffectSpec fx = stage.effects();
            checkVfxControl(id, base + ".on_enter_vfx_signal", stage.onEnterVfxSignal(), out);
            if (stage.motion() instanceof SkillMotionSpec.LinkedTether
                    || (stage.motion() instanceof SkillMotionSpec.CasterAttached
                        && stage.detector().shape() != DetectorSpec.Shape.CONE_SWEEP)) {
                // startBeam includes this name in Start.params, whose keys have a narrower limit.
                checkTextLength(id, base + ".effects.length_param", fx.lengthParam(),
                        CatalogLimits.MAX_VFX_START_PARAM_CHARS, out);
            }
            checkDamageMultiplierWarning(fx.minDamageExpr(), id, base + ".effects.min_damage", out);
            checkDamageMultiplierWarning(fx.maxDamageExpr(), id, base + ".effects.max_damage", out);
            checkDamageMultiplierWarning(fx.directHitBonusExpr(), id, base + ".effects.direct_hit_bonus", out);
            checkDamageMultiplierWarning(fx.endPopDamageExpr(), id, base + ".effects.end_pop_damage", out);
            checkDamageMultiplierWarning(fx.recastDamageExpr(), id, base + ".effects.recast_damage", out);
            checkNoOverkillWarning(fx.minDamageExpr(), id, base + ".effects.min_damage", out);
            checkNoOverkillWarning(fx.maxDamageExpr(), id, base + ".effects.max_damage", out);
            checkNoOverkillWarning(fx.directHitBonusExpr(), id, base + ".effects.direct_hit_bonus", out);
            checkNoOverkillWarning(fx.endPopDamageExpr(), id, base + ".effects.end_pop_damage", out);
            checkNoOverkillWarning(fx.recastDamageExpr(), id, base + ".effects.recast_damage", out);
            checkNoOverkillWarning(fx.healExpr(), id, base + ".effects.heal", out);
            checkEffectsOverkillWarning(stage.extraEffects(), id, base + ".on_hit_effects", out);

            StageTransitions tr = stage.transitions();
            checkVfxControl(id, base + ".transitions.on_ground_hover.signal", tr.onGroundHover().vfxSignal(), out);
            checkVfxControl(id, base + ".transitions.on_recast.signal", tr.onRecast().vfxSignal(), out);
            checkVfxControl(id, base + ".transitions.on_kill.signal", tr.onKill().vfxSignal(), out);
            validateRoutes(tr.blockHitRoutes(), false, id, base + ".transitions.on_block_hit", out);
            validateRoutes(tr.entityHitRoutes(), true, id, base + ".transitions.on_entity_hit", out);
            validateRoutes(tr.expireRoutes(), false, id, base + ".transitions.on_expire", out);

            List<StageInteractionSpec> interactions = stage.interactions();
            for (int k = 0; k < interactions.size(); k++) {
                String nextStage = interactions.get(k).nextStage();
                if (nextStage != null && !nextStage.isBlank() && !stageIndices.containsKey(nextStage)) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, id, base + ".interactions[" + k + "].next_stage",
                            "Interaction references unknown stage '" + nextStage + "'"));
                }
            }
        }

        List<DisplacementSpec> displacements = spec.displacements();
        for (int i = 0; i < displacements.size(); i++) {
            DisplacementSpec.SlamSpec slam = displacements.get(i).onWallSlam();
            if (slam != null && slam.enabled() && !slam.followUpStage().isBlank()
                    && !stageIndices.containsKey(slam.followUpStage())) {
                out.add(new Diagnostic(Diagnostic.Severity.ERROR, id, "$.displacements[" + i + "].on_wall_slam.follow_up_stage",
                        "on_wall_slam references unknown stage '" + slam.followUpStage() + "'"));
            }
        }

        if (stages.size() > 1 && !singleStageSyntax) {
            warnUnreachableStages(spec, stages, stageIndices, out);
        }
    }

    public static void validatePassive(PassiveSpec passive, List<Diagnostic> out) {
        if (passive == null || out == null) return;
        String id = passive.id();
        List<PassiveSpec.Rule> rules = passive.rules();
        for (int i = 0; i < rules.size(); i++) {
            PassiveSpec.Rule rule = rules.get(i);
            String rPath = "$.rules[" + i + "]";
            if (!rule.hook().hasTarget()) {
                if (rule.when().referencesTarget()) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, id, rPath + ".when",
                            "Passive hook " + rule.hook() + " has no TARGET and cannot reference target.* or target role"));
                }
                List<EffectSpec> effects = rule.effects();
                for (int k = 0; k < effects.size(); k++) {
                    if (effects.get(k).referencesTarget()) {
                        out.add(new Diagnostic(Diagnostic.Severity.ERROR, id, rPath + ".effects[" + k + "]",
                                "Passive hook " + rule.hook() + " has no TARGET and effect cannot reference TARGET"));
                    }
                }
            }
            if (rule.hook() != PassiveSpec.Hook.ON_OVERKILL) {
                if (rule.when().referencesOverkillAmount()) {
                    out.add(new Diagnostic(Diagnostic.Severity.WARNING, id, rPath + ".when",
                            "Expression references 'overkill_amount' outside hook ON_OVERKILL (evaluates to 0.0)"));
                }
                checkEffectsOverkillWarning(rule.effects(), id, rPath + ".effects", out);
            }
        }
    }

    private static void checkCatalogText(String id, String path, String text, List<Diagnostic> out) {
        checkTextLength(id, path, text, CatalogLimits.MAX_OPTION_CHARS, out);
    }

    private static void checkVfxControl(String id, String path, String text, List<Diagnostic> out) {
        checkTextLength(id, path, text, CatalogLimits.MAX_VFX_CONTROL_CHARS, out);
    }

    private static void checkTextLength(String id, String path, String text, int max, List<Diagnostic> out) {
        if (text.length() > max) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, id, path,
                    "Text sent to the client exceeds " + max + " UTF-16 code units"));
        }
    }

    public static void validateBundle(
            Map<String, SkillSpec> skills,
            Map<String, StatusReactionSpec> reactions,
            Map<String, PassiveSpec> passives,
            SkillSpec.EngineResourceConfig engineConfig,
            List<Diagnostic> out
    ) {
        if (out == null) return;
        Map<String, SkillSpec> skillMap = skills != null ? skills : Map.of();
        Map<String, StatusReactionSpec> reactionMap = reactions != null ? reactions : Map.of();
        Map<String, PassiveSpec> passiveMap = passives != null ? passives : Map.of();

        if (engineConfig != null) {
            checkCatalogText("skill_engine", "$.default_skill", engineConfig.defaultSkill(), out);
            if (!engineConfig.defaultSkill().isEmpty() && !skillMap.containsKey(engineConfig.defaultSkill())) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING, "skill_engine", "$.default_skill",
                        "Unknown default skill '" + engineConfig.defaultSkill() + "'; runtime will choose a fallback"));
            }
            List<String> defs = engineConfig.defaultPassives();
            for (int i = 0; i < defs.size(); i++) {
                String pid = defs.get(i);
                if (!passiveMap.containsKey(pid)) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, "skill_engine",
                            "$.default_passives[" + i + "]",
                            "Unknown default passive '" + pid + "'"));
                }
            }
        }

        for (SkillSpec skill : skillMap.values()) {
            checkCatalogText(skill.id(), "$.id", skill.id(), out);
            checkCatalogText(skill.id(), "$.display_name", skill.displayName(), out);
            List<String> pids = skill.passiveIds();
            for (int i = 0; i < pids.size(); i++) {
                String pid = pids.get(i);
                if (!passiveMap.containsKey(pid)) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, skill.id(),
                            "$.passive_ids[" + i + "]",
                            "Skill references unknown passive '" + pid + "'"));
                }
            }
            List<SkillStageSpec> stages = skill.stages();
            for (int i = 0; i < stages.size(); i++) {
                validateEffectReferences(
                        stages.get(i).extraEffects(), skill.id(),
                        "$.stages[" + i + "].on_hit_effects", skillMap, out);
            }
        }

        for (StatusReactionSpec reaction : reactionMap.values()) {
            checkCatalogText(reaction.id(), "$.id", reaction.id(), out);
            validateEffectReferences(
                    reaction.effects().extraEffects(), reaction.id(),
                    "$.effects.extra_effects", skillMap, out);
            checkEffectsOverkillWarning(reaction.effects().extraEffects(), reaction.id(), "$.effects.extra_effects", out);
            List<StatusSpec.Entry> rStatuses = reaction.effects().applyStatuses();
            for (int i = 0; i < rStatuses.size(); i++) {
                checkNoOverkillWarning(rStatuses.get(i).potencyExpr(), reaction.id(),
                        "$.effects.apply_statuses[" + i + "].potency", out);
            }
        }

        for (PassiveSpec passive : passiveMap.values()) {
            checkCatalogText(passive.id(), "$.id", passive.id(), out);
            checkCatalogText(passive.id(), "$.display_name", passive.displayName(), out);
            List<PassiveSpec.Rule> rules = passive.rules();
            for (int i = 0; i < rules.size(); i++) {
                validateEffectReferences(
                        rules.get(i).effects(), passive.id(),
                        "$.rules[" + i + "].effects", skillMap, out);
            }
        }
    }

    private static void validateEffectReferences(
            List<EffectSpec> effects,
            String ownerId,
            String basePath,
            Map<String, SkillSpec> skillMap,
            List<Diagnostic> out
    ) {
        if (effects == null || effects.isEmpty()) return;
        for (int i = 0; i < effects.size(); i++) {
            EffectSpec fx = effects.get(i);
            String ePath = basePath + "[" + i + "]";
            if (fx.kind() == EffectSpec.Kind.SPAWN_STAGE) {
                SkillSpec targetSkill = skillMap.get(fx.spawnSkillId());
                if (targetSkill == null) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, ownerId, ePath + ".skill_id",
                            "SPAWN_STAGE references unknown skill '" + fx.spawnSkillId() + "'"));
                } else if (!fx.spawnStageId().isEmpty() && targetSkill.findStage(fx.spawnStageId()) == null) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, ownerId, ePath + ".stage_id",
                            "SPAWN_STAGE references unknown stage '" + fx.spawnStageId()
                                    + "' in skill '" + fx.spawnSkillId() + "'"));
                }
            } else if (fx.kind() == EffectSpec.Kind.MODIFY_COOLDOWN && !fx.cooldownSkillId().isEmpty()) {
                if (!skillMap.containsKey(fx.cooldownSkillId())) {
                    out.add(new Diagnostic(Diagnostic.Severity.ERROR, ownerId, ePath + ".cooldown_skill_id",
                            "MODIFY_COOLDOWN references unknown skill '" + fx.cooldownSkillId() + "'"));
                }
            }
        }
    }

    private static void checkNoTarget(ExprValue value, String skillId, String path, List<Diagnostic> out) {
        if (value != null && value.usesTarget()) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, path,
                    "Field evaluated at cast/stage-init cannot reference 'target.*' or 'target.stacks(...)'"));
        }
    }

    private static void checkNoOverkillWarning(ExprValue value, String ownerId, String path, List<Diagnostic> out) {
        if (value != null && value.usesOverkillAmount()) {
            out.add(new Diagnostic(Diagnostic.Severity.WARNING, ownerId, path,
                    "Expression references 'overkill_amount' outside hook ON_OVERKILL (evaluates to 0.0)"));
        }
    }

    private static void checkEffectsOverkillWarning(List<EffectSpec> effects, String ownerId, String basePath, List<Diagnostic> out) {
        if (effects == null || effects.isEmpty()) return;
        for (int i = 0; i < effects.size(); i++) {
            EffectSpec fx = effects.get(i);
            if (fx.referencesOverkillAmount()) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING, ownerId, basePath + "[" + i + "]",
                        "Expression references 'overkill_amount' outside hook ON_OVERKILL (evaluates to 0.0)"));
            }
        }
    }

    private static void checkDamageMultiplierWarning(ExprValue value, String skillId, String path, List<Diagnostic> out) {
        if (value != null && value.usesDamageMult()) {
            out.add(new Diagnostic(Diagnostic.Severity.WARNING, skillId, path,
                    "Expression references 'damage_mult', which StageContext already multiplies externally on AMPLIFY"));
        }
    }

    private static void warnUnreachableStages(
            SkillSpec spec, List<SkillStageSpec> stages, Map<String, Integer> stageIndices, List<Diagnostic> out
    ) {
        Set<Integer> visited = new HashSet<>(stages.size());
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        visited.add(0);
        queue.add(0);

        if (spec.comboChain().enabled()) {
            for (ComboChainSpec.Step step : spec.comboChain().steps()) {
                Integer idx = stageIndices.get(step.stageId());
                if (idx != null && visited.add(idx)) {
                    queue.add(idx);
                }
            }
        }

        for (DisplacementSpec d : spec.displacements()) {
            DisplacementSpec.SlamSpec slam = d.onWallSlam();
            if (slam != null && slam.enabled() && !slam.followUpStage().isBlank()) {
                Integer idx = stageIndices.get(slam.followUpStage());
                if (idx != null && visited.add(idx)) {
                    queue.add(idx);
                }
            }
        }

        while (!queue.isEmpty()) {
            int cur = queue.poll();
            SkillStageSpec st = stages.get(cur);
            StageTransitions tr = st.transitions();
            enqueueTransition(tr.onGroundHover(), stageIndices, visited, queue);
            enqueueTransition(tr.blockHitRoutes(), stageIndices, visited, queue);
            enqueueTransition(tr.entityHitRoutes(), stageIndices, visited, queue);
            enqueueTransition(tr.expireRoutes(), stageIndices, visited, queue);
            enqueueTransition(tr.onRecast(), stageIndices, visited, queue);
            enqueueTransition(tr.onKill(), stageIndices, visited, queue);
            for (StageInteractionSpec inter : st.interactions()) {
                if (inter.nextStage() != null && !inter.nextStage().isBlank()) {
                    Integer idx = stageIndices.get(inter.nextStage());
                    if (idx != null && visited.add(idx)) {
                        queue.add(idx);
                    }
                }
            }
            for (EffectSpec ef : st.extraEffects()) {
                if (ef.kind() == EffectSpec.Kind.SPAWN_STAGE
                        && ef.spawnSkillId().equals(spec.id())
                        && !ef.spawnStageId().isEmpty()) {
                    Integer idx = stageIndices.get(ef.spawnStageId());
                    if (idx != null && visited.add(idx)) {
                        queue.add(idx);
                    }
                }
            }
        }

        for (int i = 1; i < stages.size(); i++) {
            if (!visited.contains(i)) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING, spec.id(), "$.stages[" + i + "].id",
                        "Stage '" + stages.get(i).id() + "' is unreachable from entry stage or combo_chain"));
            }
        }
    }

    private static void validateRoutes(StageTransitions.Routes routes, boolean hasTarget, String skillId, String path,
                                       List<Diagnostic> out) {
        for (int i = 0; i < routes.branches().size(); i++) {
            checkVfxControl(skillId, routes.path(path, i) + ".signal", routes.branches().get(i).target().vfxSignal(), out);
            var when = routes.branches().get(i).when();
            if (when == null) continue;
            String conditionPath = routes.path(path, i) + ".when";
            if (!hasTarget && when.referencesTarget()) {
                out.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, conditionPath,
                        "This event has no entity target; target conditions are only available on on_entity_hit"));
            }
            if (when.referencesOverkillAmount()) {
                out.add(new Diagnostic(Diagnostic.Severity.ERROR, skillId, conditionPath,
                        "overkill_amount is only available in an ON_OVERKILL hook"));
            }
        }
    }

    private static void enqueueTransition(StageTransitions.Routes routes, Map<String, Integer> stageIndices,
                                          Set<Integer> visited, ArrayDeque<Integer> queue) {
        for (var branch : routes.branches()) enqueueTransition(branch.target(), stageIndices, visited, queue);
    }

    private static void enqueueTransition(
            StageTransitions.Target target,
            Map<String, Integer> stageIndices,
            Set<Integer> visited,
            ArrayDeque<Integer> queue
    ) {
        if (target != null && target.isPresent()) {
            Integer idx = stageIndices.get(target.nextStageId());
            if (idx != null && visited.add(idx)) {
                queue.add(idx);
            }
        }
    }
}
