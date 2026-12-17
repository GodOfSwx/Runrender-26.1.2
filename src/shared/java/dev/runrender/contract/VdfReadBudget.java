package dev.runrender.contract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Limits decoded resource streams (after pack decompression), independently of server data. */
public final class VdfReadBudget {
    public static final int MAX_FILES = 8192;
    public static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    public static final int MAX_TOTAL_BYTES = 64 * 1024 * 1024;

    private int used;

    public VdfReadBudget() {}

    public VdfReadBudget(int retainedBytes) {
        if (retainedBytes < 0 || retainedBytes > MAX_TOTAL_BYTES) throw new IllegalArgumentException("Invalid VDF byte count");
        used = retainedBytes;
    }

    public int bytesUsed() {
        return used;
    }

    public boolean exhausted() {
        return used == MAX_TOTAL_BYTES;
    }

    public String readJson(InputStream stream) throws IOException {
        return new String(readBytes(stream), StandardCharsets.UTF_8);
    }

    public byte[] readBytes(InputStream stream) throws IOException {
        int remaining = MAX_TOTAL_BYTES - used;
        if (remaining == 0) throw new IOException("VDF byte budget exhausted");
        int allowed = Math.min(MAX_FILE_BYTES, remaining);
        byte[] bytes = stream.readNBytes(allowed + 1);
        used += Math.min(bytes.length, remaining);
        if (bytes.length > allowed) {
            throw new IOException(remaining < MAX_FILE_BYTES
                    ? "VDF catalog exceeds " + MAX_TOTAL_BYTES + " bytes"
                    : "VDF file exceeds " + MAX_FILE_BYTES + " bytes");
        }
        return bytes;
    }
}
