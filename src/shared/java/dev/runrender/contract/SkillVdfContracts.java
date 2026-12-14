package dev.runrender.contract;

import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.model.*;
import dev.runrender.model.SkillDefinition;

import java.util.*;

/** Pure cross-module checks, used by the client reload audit and headless pack linter. */
public final class SkillVdfContracts {
    private SkillVdfContracts() {}

    public static List<Diagnostic> check(Collection<SkillSpec> skills, Map<String, SkillDefinition> vdfs) {
        List<Diagnostic> result = new ArrayList<>();
        for (SkillSpec skill : skills) {
            if (skill != null) new SkillCheck(skill, new Assets(skill.id(), vdfs, result)).run();
        }
        return result;
    }

    public static List<Diagnostic> checkPassives(Collection<PassiveSpec> passives, Map<String, SkillDefinition> vdfs) {
        List<Diagnostic> result = new ArrayList<>();
        for (PassiveSpec passive : passives) {
            var assets = new Assets(passive.id(), vdfs, result);
            for (int i = 0; i < passive.rules().size(); i++) {
                assets.effectAssets("$.rules[" + i + "].effects", passive.rules().get(i).effects());
            }
        }
        return result;
    }

    public static List<Diagnostic> checkReactions(Collection<StatusReactionSpec> reactions, Map<String, SkillDefinition> vdfs) {
        List<Diagnostic> result = new ArrayList<>();
        for (StatusReactionSpec reaction : reactions) {
            var assets = new Assets(reaction.id(), vdfs, result);
            var effects = reaction.effects();
            assets.asset("$.effects.vfx_asset", effects.vfxAsset());
            assets.statusAssets("$.effects.apply_statuses", effects.applyStatuses());
            assets.effectAssets("$.effects.extra_effects", effects.extraEffects());
        }
        return result;
    }

    private record Assets(String owner, Map<String, SkillDefinition> vdfs, List<Diagnostic> out) {
        private void error(String path, String message) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, owner, path, message));
        }

        private SkillDefinition asset(String path, String raw) {
            if (raw == null || raw.isBlank()) return null;
            String id = CatalogIds.qualify(raw);
            var def = vdfs.get(id);
            if (def == null) error(path, "Missing VDF '" + id + "'");
            return def;
        }

        private void statusAssets(String path, List<StatusSpec.Entry> entries) {
            for (int i = 0; i < entries.size(); ++i) asset(path + "[" + i + "].vfx_asset", entries.get(i).vfxAsset());
        }

        private void displacementAssets(String path, DisplacementSpec displacement) {
            var slam = displacement.onWallSlam();
            if (!slam.enabled()) return;
            String p = path + ".on_wall_slam";
            asset(p + ".vfx_asset", slam.vfxAsset());
            statusAssets(p + ".statuses", slam.statuses());
        }

        private void effectAssets(String path, List<EffectSpec> effects) {
            for (int i = 0; i < effects.size(); i++) {
                var effect = effects.get(i);
                String p = path + "[" + i + "]";
                if (effect.kind() == EffectSpec.Kind.APPLY_STATUS) {
                    asset(p + ".status.vfx_asset", effect.status().vfxAsset());
                } else if (effect.kind() == EffectSpec.Kind.DISPLACE) {
                    displacementAssets(p + ".displacement", effect.displacement());
                }
            }
        }
    }

    private record SkillCheck(SkillSpec skill, Assets assets) {
        private void signal(String path, String name, Set<String> signals) {
            if (name != null && !name.isBlank() && !signals.contains(name)) {
                assets.error(path, "Signal '" + name + "' has no matching SIGNAL transition in VDF '" + skill.vfx().asset() + "'");
            }
        }

        private void signals(String path, StageTransitions.Routes routes, Set<String> signals) {
            for (int i = 0; i < routes.branches().size(); i++) {
                signal(routes.path(path, i) + ".signal", routes.branches().get(i).target().vfxSignal(), signals);
            }
        }

        private void param(String path, String name, SkillDefinition def) {
            if (!name.isBlank() && !def.params().containsKey(name)) {
                assets.error(path, "Parameter '" + name + "' is not declared in VDF '" + skill.vfx().asset() + "'");
            }
        }

        private void run() {
            var def = assets.asset("$.vfx.asset", skill.vfx().asset());
            Set<String> signals = new HashSet<>();
            if (def != null) {
                for (var phase : def.phases().values()) {
                    for (var tr : phase.transitions()) {
                        if (tr.trigger() == SkillDefinition.TransitionTrigger.SIGNAL) signals.add(tr.signal());
                    }
                }
                param("$.vfx.charge_param", skill.vfx().chargeParam(), def);
                if (skill.charge().requiresHold()) signal("$.vfx.release_signal", skill.vfx().releaseSignal(), signals);
                if (skill.recast().enabled() && skill.recast().recastVfxAsset().isBlank()
                        && skill.stages().stream().allMatch(s -> s.effects().recastVfxAsset().isBlank())) {
                    signal("$.recast", "recast", signals);
                }
            }
            for (int i = 0; i < skill.stages().size(); ++i) {
                var stage = skill.stages().get(i);
                String p = "$.stages[" + i + "]";
                var fx = stage.effects();
                if (def != null) {
                    var length = fx.lengthParam();
                    if (stage.motion() instanceof SkillMotionSpec.CasterAttached
                            && stage.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE) {
                        param(p + ".effects.length_param", length.isBlank() ? "beamLength" : length, def);
                    } else if (stage.motion() instanceof SkillMotionSpec.LinkedTether) {
                        param(p + ".effects.length_param", length.isBlank() ? "reach" : length, def);
                    }
                    signal(p + ".on_enter_vfx_signal", stage.onEnterVfxSignal(), signals);
                    var tr = stage.transitions();
                    signal(p + ".transitions.on_ground_hover.signal", tr.onGroundHover().vfxSignal(), signals);
                    signals(p + ".transitions.on_block_hit", tr.blockHitRoutes(), signals);
                    signals(p + ".transitions.on_entity_hit", tr.entityHitRoutes(), signals);
                    signals(p + ".transitions.on_expire", tr.expireRoutes(), signals);
                    signal(p + ".transitions.on_recast.signal", tr.onRecast().vfxSignal(), signals);
                    signal(p + ".transitions.on_kill.signal", tr.onKill().vfxSignal(), signals);
                }
                var interactions = stage.interactions();
                for (int j = 0; j < interactions.size(); j++) {
                    assets.asset(p + ".interactions[" + j + "].vfx_asset", interactions.get(j).vfxAsset());
                }
                assets.effectAssets(p + ".on_hit_effects", stage.extraEffects());
                assets.asset(p + ".clone_self.split_vfx_asset", stage.cloneSelf().splitVfxAsset());
                assets.asset(p + ".effects.pulse_vfx_asset", fx.pulseVfxAsset());
                assets.asset(p + ".effects.recast_vfx_asset", fx.recastVfxAsset());
                assets.asset(p + ".effects.secondary_vfx_asset", fx.secondaryVfxAsset());
                assets.asset(p + ".detector.chain.arc_vfx_asset", stage.detector().chain().arcVfxAsset());
                assets.asset(p + ".detector.chain.chain_arc_vfx_asset", stage.detector().chain().chainArcVfxAsset());
            }
            var displacements = skill.displacements();
            for (int i = 0; i < displacements.size(); i++) {
                assets.displacementAssets("$.displacements[" + i + "]", displacements.get(i));
            }
            assets.asset("$.recast.recast_vfx_asset", skill.recast().recastVfxAsset());
            var immunity = skill.damageImmunity();
            if (immunity.onCast() != null) assets.asset("$.damage_immunity.on_cast.block_vfx_asset", immunity.onCast().reaction().blockVfxAsset());
            if (immunity.onIncomingHit() != null) assets.asset("$.damage_immunity.on_incoming_hit.block_vfx_asset", immunity.onIncomingHit().reaction().blockVfxAsset());
            assets.statusAssets("$.on_cast_statuses", skill.statuses().onCast());
            assets.statusAssets("$.on_hit_statuses", skill.statuses().onHit());
            var rules = skill.statuses().detonateMarks();
            for (int i = 0; i < rules.size(); ++i) {
                String p = "$.detonate_marks[" + i + "]";
                assets.asset(p + ".vfx_asset", rules.get(i).vfxAsset());
                assets.statusAssets(p + ".apply_statuses", rules.get(i).applyOnDetonate());
            }
        }

    }
}
