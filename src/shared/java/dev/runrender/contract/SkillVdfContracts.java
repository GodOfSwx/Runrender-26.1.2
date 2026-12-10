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
            if (skill == null) continue;
            var check = new Check(skill, vdfs, result);
            check.run();
        }
        return result;
    }

    private record Check(SkillSpec skill, Map<String, SkillDefinition> vdfs, List<Diagnostic> out) {
        private void error(String path, String message) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, skill.id(), path, message));
        }

        private SkillDefinition asset(String path, String raw) {
            if (raw == null || raw.isBlank()) return null;
            String id = raw.indexOf(':') >= 0 ? raw : "runrender:" + raw;
            var def = vdfs.get(id);
            if (def == null) error(path, "Missing VDF '" + id + "'");
            return def;
        }

        private void signal(String path, String name, Set<String> signals) {
            if (name != null && !name.isBlank() && !signals.contains(name)) {
                error(path, "Signal '" + name + "' has no matching SIGNAL transition in VDF '" + skill.vfx().asset() + "'");
            }
        }

        private void signals(String path, StageTransitions.Routes routes, Set<String> signals) {
            for (int i = 0; i < routes.branches().size(); i++) {
                signal(routes.path(path, i) + ".signal", routes.branches().get(i).target().vfxSignal(), signals);
            }
        }

        private void param(String path, String name, SkillDefinition def) {
            if (!name.isBlank() && !def.params().containsKey(name)) {
                error(path, "Parameter '" + name + "' is not declared in VDF '" + skill.vfx().asset() + "'");
            }
        }

        private void run() {
            var def = asset("$.vfx.asset", skill.vfx().asset());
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
                asset(p + ".clone_self.split_vfx_asset", stage.cloneSelf().splitVfxAsset());
                asset(p + ".effects.pulse_vfx_asset", fx.pulseVfxAsset());
                asset(p + ".effects.recast_vfx_asset", fx.recastVfxAsset());
                asset(p + ".effects.secondary_vfx_asset", fx.secondaryVfxAsset());
                asset(p + ".detector.chain.arc_vfx_asset", stage.detector().chain().arcVfxAsset());
                asset(p + ".detector.chain.chain_arc_vfx_asset", stage.detector().chain().chainArcVfxAsset());
            }
            asset("$.recast.recast_vfx_asset", skill.recast().recastVfxAsset());
            var immunity = skill.damageImmunity();
            if (immunity.onCast() != null) asset("$.damage_immunity.on_cast.block_vfx_asset", immunity.onCast().reaction().blockVfxAsset());
            if (immunity.onIncomingHit() != null) asset("$.damage_immunity.on_incoming_hit.block_vfx_asset", immunity.onIncomingHit().reaction().blockVfxAsset());
            statusAssets("$.on_cast_statuses", skill.statuses().onCast());
            statusAssets("$.on_hit_statuses", skill.statuses().onHit());
            var rules = skill.statuses().detonateMarks();
            for (int i = 0; i < rules.size(); ++i) {
                String p = "$.detonate_marks[" + i + "]";
                asset(p + ".vfx_asset", rules.get(i).vfxAsset());
                statusAssets(p + ".apply_statuses", rules.get(i).applyOnDetonate());
            }
        }

        private void statusAssets(String path, List<StatusSpec.Entry> entries) {
            for (int i = 0; i < entries.size(); ++i) asset(path + "[" + i + "].vfx_asset", entries.get(i).vfxAsset());
        }
    }
}
