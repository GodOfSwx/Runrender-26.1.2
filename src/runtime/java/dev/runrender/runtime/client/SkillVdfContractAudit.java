package dev.runrender.runtime.client;

import com.mojang.logging.LogUtils;
import dev.runrender.contract.SkillVdfContracts;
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
        for (String warning : auditLoadedAssets(SkillCatalog.all().values())) {
            LOGGER.warn("[RunRender ContractAudit] {}", warning);
        }
    }

    static List<String> auditLoadedAssets(Collection<SkillSpec> skills) {
        if (skills.isEmpty() || !VdfAssetCatalog.hasScanned()) return List.of();
        List<VdfAssetCatalog.Entry> entries = VdfAssetCatalog.list(null);
        Map<Identifier, SkillDefinition> vdfs = new LinkedHashMap<>(entries.size());
        for (VdfAssetCatalog.Entry entry : entries) {
            if (entry.isValid()) {
                vdfs.put(entry.id(), entry.definition());
            }
        }
        return audit(skills, vdfs);
    }

    public static List<String> audit(Collection<SkillSpec> skills, Map<Identifier, SkillDefinition> vdfs) {
        if (skills == null || skills.isEmpty() || vdfs == null) return List.of();
        Map<String, SkillDefinition> byId = new LinkedHashMap<>();
        vdfs.forEach((id, def) -> byId.put(id.toString(), def));
        return SkillVdfContracts.check(skills, byId).stream()
                .map(d -> d.skillId() + " @ " + d.jsonPath() + ": " + d.message()).toList();
    }
}
