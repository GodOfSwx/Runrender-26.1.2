package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.contract.SkillVdfContracts;
import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.model.SkillDefinition;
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
        if (!VdfAssetCatalog.hasScanned()) return;
        var vdfs = loadedVdfs();
        log(SkillVdfContracts.check(SkillCatalog.all().values(), vdfs));
        log(SkillVdfContracts.checkPassives(SkillCatalog.passives().values(), vdfs));
        log(SkillVdfContracts.checkReactions(SkillCatalog.reactions(), vdfs));
    }

    static List<String> auditLoadedAssets(Collection<SkillSpec> skills) {
        if (skills.isEmpty() || !VdfAssetCatalog.hasScanned()) return List.of();
        return SkillVdfContracts.check(skills, loadedVdfs()).stream().map(SkillVdfContractAudit::describe).toList();
    }

    private static Map<String, SkillDefinition> loadedVdfs() {
        var vdfs = new LinkedHashMap<String, SkillDefinition>();
        for (VdfAssetCatalog.Entry entry : VdfAssetCatalog.list(null)) {
            if (entry.isValid()) vdfs.put(entry.id().toString(), entry.definition());
        }
        return vdfs;
    }

    private static void log(List<Diagnostic> diagnostics) {
        for (var diagnostic : diagnostics) {
            LOGGER.warn("[RunRender ContractAudit] {}", describe(diagnostic));
        }
    }

    private static String describe(Diagnostic diagnostic) {
        return diagnostic.skillId() + " @ " + diagnostic.jsonPath() + ": " + diagnostic.message();
    }

    public static List<String> audit(Collection<SkillSpec> skills, Map<Identifier, SkillDefinition> vdfs) {
        if (skills == null || skills.isEmpty() || vdfs == null) return List.of();
        Map<String, SkillDefinition> byId = new LinkedHashMap<>();
        vdfs.forEach((id, def) -> byId.put(id.toString(), def));
        return SkillVdfContracts.check(skills, byId).stream()
                .map(SkillVdfContractAudit::describe).toList();
    }
}
