package dev.runrender.engine.definition;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Limits shared by datapack readers, pack validation, and the v1 catalog protocol. */
public final class CatalogLimits {
    public static final int MAX_SKILLS = 256;
    public static final int MAX_OPTION_CHARS = 128;
    public static final int MAX_VFX_CONTROL_CHARS = 128;
    public static final int MAX_VFX_START_PARAM_CHARS = 64;
    public static final int MAX_EXTENDS_DEPTH = 32;
    public static final int MAX_JSON_BYTES = 1024 * 1024;
    public static final int MAX_BUNDLE_BYTES = 16 * 1024 * 1024;
    public static final int MAX_RESOURCES = 4096;

    private CatalogLimits() {}

    public static int checkedSkillCount(int count) {
        if (count < 0 || count > MAX_SKILLS) {
            throw new IllegalArgumentException("Catalog size must be between 0 and " + MAX_SKILLS + ": " + count);
        }
        return count;
    }

    /** One budget per prepare/validate pass, including config, skills, reactions, and passives. */
    public static final class ReadBudget {
        private int filesLeft = MAX_RESOURCES;
        private int bytesLeft = MAX_BUNDLE_BYTES;

        public void reserveFiles(int count) throws IOException {
            if (count < 0 || count > filesLeft) {
                throw new IOException("Catalog exceeds the " + MAX_RESOURCES + "-resource limit");
            }
            filesLeft -= count;
        }

        public String readJson(InputStream stream) throws IOException {
            if (bytesLeft <= 0) throw new IOException("Catalog byte budget exhausted");
            int allowed = Math.min(MAX_JSON_BYTES, bytesLeft);
            byte[] bytes = stream.readNBytes(allowed + 1);
            bytesLeft = Math.max(0, bytesLeft - bytes.length);
            if (bytes.length > allowed) {
                throw new IOException(allowed == MAX_JSON_BYTES
                        ? "Resource exceeds the " + MAX_JSON_BYTES + "-byte limit"
                        : "Catalog exceeds the " + MAX_BUNDLE_BYTES + "-byte limit");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
}
