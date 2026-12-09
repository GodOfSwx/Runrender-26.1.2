package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.server.SkillCatalog;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

import java.util.*;

/**
 * Cross-validates loaded Skill JSON v2 stages against loaded VDF v2 definitions
 * and logs actionable warnings when expected assets, parameters, or signals are missing.
 */
public final class SkillVdfContractAudit {
    private static final Logger LOGGER = LogUtils.getLogger();

    private SkillVdfContractAudit() {}

    static void auditLoadedCatalogs() {
        Map<String, SkillSpec> skills = SkillCatalog.all();
        if (skills.isEmpty()) return;
        List<VdfAssetCatalog.Entry> entries = VdfAssetCatalog.list(null);
        if (entries.size() <= 1) return;

        Map<Identifier, SkillDefinition> vdfs = new LinkedHashMap<>(entries.size());
        for (VdfAssetCatalog.Entry entry : entries) {
            if (entry.isValid()) {
                vdfs.put(entry.id(), entry.definition());
            }
        }
        for (String warning : audit(skills.values(), vdfs)) {
            LOGGER.warn("[RunRender ContractAudit] {}", warning);
        }
    }

    public static List<String> audit(Collection<SkillSpec> skills, Map<Identifier, SkillDefinition> vdfs) {
        if (skills == null || skills.isEmpty() || vdfs == null) return List.of();
        List<String> warnings = new ArrayList<>();
        for (SkillSpec spec : skills) {
            if (spec == null) continue;
            Identifier primaryId = parseAssetId(spec.vfx().asset());
            SkillDefinition primaryDef = primaryId == null ? null : vdfs.get(primaryId);
            if (primaryDef == null) {
                warnings.add("Skill '" + spec.id() + "' references missing VDF '" + spec.vfx().asset() + "'");
            } else {
                auditStageContracts(spec, primaryDef, warnings);
            }
            auditReferencedSubAssets(spec, vdfs, warnings);
        }
        return warnings;
    }

    private static void auditStageContracts(SkillSpec spec, SkillDefinition def, List<String> warnings) {
        Set<String> signals = collectSignalNames(def);
        String cp = spec.vfx().chargeParam();
        if (!cp.isBlank() && !def.params().containsKey(cp)) {
            warnings.add("Skill '" + spec.id() + "' drives charge_param '" + cp
                    + "' which is not declared in VDF '" + def.id() + "' params");
        }
        if (spec.charge().requiresHold() && !spec.vfx().releaseSignal().isBlank()
                && !signals.contains(spec.vfx().releaseSignal())) {
            warnings.add("Charged skill '" + spec.id() + "' emits release_signal '"
                    + spec.vfx().releaseSignal() + "' which has no matching SIGNAL transition in VDF '"
                    + def.id() + "'");
        }
        if (spec.recast().enabled() && spec.recast().recastVfxAsset().isBlank()
                && !signals.contains("recast")) {
            boolean stageOverride = spec.stages().stream().anyMatch(st -> !st.effects().recastVfxAsset().isBlank());
            if (!stageOverride) {
                warnings.add("Recast-enabled skill '" + spec.id() + "' has no 'recast' SIGNAL transition in VDF '"
                        + def.id() + "'");
            }
        }

        for (SkillStageSpec stage : spec.stages()) {
            String lp = stage.effects().lengthParam();
            if (stage.motion() instanceof SkillMotionSpec.CasterAttached
                    && stage.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE) {
                String effective = lp.isBlank() ? "beamLength" : lp;
                if (!def.params().containsKey(effective)) {
                    warnings.add("RAY_CAPSULE stage '" + stage.id() + "' in '" + spec.id()
                            + "' drives length_param '" + effective + "' not declared in VDF '" + def.id() + "' params");
                }
            } else if (stage.motion() instanceof SkillMotionSpec.LinkedTether) {
                String effective = lp.isBlank() ? "reach" : lp;
                if (!def.params().containsKey(effective)) {
                    warnings.add("LINKED_TETHER stage '" + stage.id() + "' in '" + spec.id()
                            + "' drives '" + effective + "' not declared in VDF '" + def.id() + "' params");
                }
            }

            checkTransitionSignal(spec.id(), def.id(), stage.onEnterVfxSignal(), signals, warnings);
            StageTransitions tr = stage.transitions();
            checkTransitionSignal(spec.id(), def.id(), tr.onGroundHover().vfxSignal(), signals, warnings);
            checkTransitionSignal(spec.id(), def.id(), tr.onBlockHit().vfxSignal(), signals, warnings);
            checkTransitionSignal(spec.id(), def.id(), tr.onEntityHit().vfxSignal(), signals, warnings);
            checkTransitionSignal(spec.id(), def.id(), tr.onExpire().vfxSignal(), signals, warnings);
            checkTransitionSignal(spec.id(), def.id(), tr.onRecast().vfxSignal(), signals, warnings);
            checkTransitionSignal(spec.id(), def.id(), tr.onKill().vfxSignal(), signals, warnings);
        }
    }

    private static void checkTransitionSignal(
            String skillId, String vdfId, String signal, Set<String> vdfSignals, List<String> warnings
    ) {
        if (signal != null && !signal.isBlank() && !vdfSignals.contains(signal)) {
            warnings.add("Skill '" + skillId + "' emits stage signal '" + signal
                    + "' which has no matching SIGNAL transition in VDF '" + vdfId + "'");
        }
    }

    private static void auditReferencedSubAssets(
            SkillSpec spec, Map<Identifier, SkillDefinition> vdfs, List<String> warnings) {
        for (SkillStageSpec stage : spec.stages()) {
            String prefix = "stage[" + stage.id() + "]";
            checkSubAsset(spec.id(), prefix + ".effects.pulse_vfx_asset", stage.effects().pulseVfxAsset(), vdfs, warnings);
            checkSubAsset(spec.id(), prefix + ".effects.recast_vfx_asset", stage.effects().recastVfxAsset(), vdfs, warnings);
            checkSubAsset(spec.id(), prefix + ".effects.secondary_vfx_asset", stage.effects().secondaryVfxAsset(), vdfs, warnings);
            checkSubAsset(spec.id(), prefix + ".detector.chain.arc_vfx_asset", stage.detector().chain().arcVfxAsset(), vdfs, warnings);
            checkSubAsset(spec.id(), prefix + ".detector.chain.chain_arc_vfx_asset", stage.detector().chain().chainArcVfxAsset(), vdfs, warnings);
        }
        checkSubAsset(spec.id(), "recast.recast_vfx_asset", spec.recast().recastVfxAsset(), vdfs, warnings);
        if (spec.damageImmunity().onCast() != null) {
            checkSubAsset(spec.id(), "damage_immunity.on_cast.block_vfx_asset",
                    spec.damageImmunity().onCast().reaction().blockVfxAsset(), vdfs, warnings);
        }
        if (spec.damageImmunity().onIncomingHit() != null) {
            checkSubAsset(spec.id(), "damage_immunity.on_incoming_hit.block_vfx_asset",
                    spec.damageImmunity().onIncomingHit().reaction().blockVfxAsset(), vdfs, warnings);
        }
        for (StatusSpec.Entry entry : spec.statuses().onCast()) {
            checkSubAsset(spec.id(), "on_cast_statuses.vfx_asset", entry.vfxAsset(), vdfs, warnings);
        }
        for (StatusSpec.Entry entry : spec.statuses().onHit()) {
            checkSubAsset(spec.id(), "on_hit_statuses.vfx_asset", entry.vfxAsset(), vdfs, warnings);
        }
        for (StatusSpec.DetonateRule rule : spec.statuses().detonateMarks()) {
            checkSubAsset(spec.id(), "detonate_marks.vfx_asset", rule.vfxAsset(), vdfs, warnings);
            for (StatusSpec.Entry post : rule.applyOnDetonate()) {
                checkSubAsset(spec.id(), "detonate_marks.apply_statuses.vfx_asset", post.vfxAsset(), vdfs, warnings);
            }
        }
    }

    private static void checkSubAsset(
            String skillId, String field, String rawAsset,
            Map<Identifier, SkillDefinition> vdfs, List<String> warnings) {
        if (rawAsset == null || rawAsset.isBlank()) return;
        Identifier id = parseAssetId(rawAsset);
        if (id == null || !vdfs.containsKey(id)) {
            warnings.add("Skill '" + skillId + "' (" + field + ") references missing VDF '" + rawAsset + "'");
        }
    }

    private static Set<String> collectSignalNames(SkillDefinition def) {
        Set<String> signals = new HashSet<>();
        for (SkillDefinition.PhaseSpec phase : def.phases().values()) {
            for (SkillDefinition.TransitionSpec tr : phase.transitions()) {
                if (tr.trigger() == SkillDefinition.TransitionTrigger.SIGNAL && tr.signal() != null) {
                    signals.add(tr.signal());
                }
            }
        }
        return signals;
    }

    private static Identifier parseAssetId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String normalized = raw.indexOf(':') >= 0 ? raw : RunRenderMod.ID + ":" + raw;
        return Identifier.tryParse(normalized);
    }
}
