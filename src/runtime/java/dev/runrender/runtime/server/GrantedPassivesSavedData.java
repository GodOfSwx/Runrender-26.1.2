package dev.runrender.runtime.server;

import com.mojang.serialization.Codec;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Overworld-persisted store of permanently granted player passive IDs managed via {@code /skill passive}
 * and mirrored into {@link EngineServerState#grantedPassives} for zero-I/O runtime checks.
 */
public final class GrantedPassivesSavedData extends SavedData {
    private static final Codec<GrantedPassivesSavedData> CODEC = Codec
            .unboundedMap(Codec.STRING, Codec.STRING.listOf())
            .xmap(GrantedPassivesSavedData::fromSerialized, GrantedPassivesSavedData::toSerialized);

    private static final SavedDataType<GrantedPassivesSavedData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "granted_passives"),
            GrantedPassivesSavedData::new,
            CODEC
    );

    private final Map<UUID, Set<String>> entries = new HashMap<>();

    public GrantedPassivesSavedData() {}

    private static GrantedPassivesSavedData fromSerialized(Map<String, List<String>> raw) {
        GrantedPassivesSavedData data = new GrantedPassivesSavedData();
        if (raw == null || raw.isEmpty()) return data;
        for (Map.Entry<String, List<String>> e : raw.entrySet()) {
            try {
                UUID uuid = UUID.fromString(e.getKey());
                Set<String> set = new LinkedHashSet<>();
                for (String id : e.getValue()) {
                    if (id != null && !id.isBlank()) {
                        set.add(SkillCatalog.normalizeId(id.trim()));
                    }
                }
                if (!set.isEmpty()) {
                    data.entries.put(uuid, set);
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return data;
    }

    private Map<String, List<String>> toSerialized() {
        Map<String, List<String>> out = new LinkedHashMap<>(entries.size());
        for (Map.Entry<UUID, Set<String>> e : entries.entrySet()) {
            if (!e.getValue().isEmpty()) {
                List<String> sorted = new ArrayList<>(e.getValue());
                Collections.sort(sorted);
                out.put(e.getKey().toString(), sorted);
            }
        }
        return out;
    }

    static GrantedPassivesSavedData get(MinecraftServer server) {
        if (server == null) return null;
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    static void ensureLoaded(MinecraftServer server, EngineServerState st) {
        if (st == null || st.grantedPassivesLoaded || server == null) return;
        st.grantedPassives.clear();
        GrantedPassivesSavedData data = get(server);
        if (data != null) {
            for (Map.Entry<UUID, Set<String>> e : data.entries.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    st.grantedPassives.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
                }
            }
        }
        st.grantedPassivesLoaded = true;
    }

    static boolean grant(MinecraftServer server, EngineServerState st, UUID playerUuid, String rawPassiveId) {
        if (playerUuid == null || rawPassiveId == null || rawPassiveId.isBlank()) return false;
        String id = SkillCatalog.normalizeId(rawPassiveId.trim());
        if (server != null && st != null) {
            ensureLoaded(server, st);
        }
        boolean added = false;
        if (server != null) {
            GrantedPassivesSavedData data = get(server);
            if (data != null) {
                added = data.entries.computeIfAbsent(playerUuid, ignored -> new LinkedHashSet<>()).add(id);
                if (added) data.setDirty();
            }
        }
        if (st != null) {
            boolean memAdded = st.grantedPassives.computeIfAbsent(playerUuid, ignored -> new LinkedHashSet<>()).add(id);
            added = added || memAdded;
        }
        return added;
    }

    static boolean revoke(MinecraftServer server, EngineServerState st, UUID playerUuid, String rawPassiveId) {
        if (playerUuid == null || rawPassiveId == null || rawPassiveId.isBlank()) return false;
        String id = SkillCatalog.normalizeId(rawPassiveId.trim());
        if (server != null && st != null) {
            ensureLoaded(server, st);
        }
        boolean removed = false;
        if (server != null) {
            GrantedPassivesSavedData data = get(server);
            if (data != null) {
                Set<String> set = data.entries.get(playerUuid);
                if (set != null && set.remove(id)) {
                    if (set.isEmpty()) data.entries.remove(playerUuid);
                    data.setDirty();
                    removed = true;
                }
            }
        }
        if (st != null) {
            Set<String> memSet = st.grantedPassives.get(playerUuid);
            if (memSet != null && memSet.remove(id)) {
                if (memSet.isEmpty()) st.grantedPassives.remove(playerUuid);
                removed = true;
            }
        }
        return removed;
    }

    static Set<String> grantedFor(MinecraftServer server, EngineServerState st, UUID playerUuid) {
        if (playerUuid == null) return Set.of();
        if (server != null && st != null) {
            ensureLoaded(server, st);
        }
        if (st != null) {
            Set<String> mem = st.grantedPassives.get(playerUuid);
            return mem == null || mem.isEmpty() ? Set.of() : Collections.unmodifiableSet(mem);
        }
        return Set.of();
    }
}
