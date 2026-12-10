package dev.runrender.runtime.client;

import dev.runrender.engine.definition.CatalogLimits;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Client-only ordered preferences. A pinned ID is not a capability: slot values come only from the current catalog. */
final class WheelFavorites {
    static final int LIMIT = 8;
    static final int ALL_PAGE_SIZE = 9;
    static final WheelFavorites EMPTY = new WheelFavorites(List.of());
    private static final int MAX_FILE_BYTES = 8192;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private final List<String> ids;

    private WheelFavorites(List<String> ids) {
        this.ids = List.copyOf(ids);
    }

    record Slot<T>(String id, T option) {
        boolean available() { return option != null; }
    }

    int size() { return ids.size(); }
    boolean contains(String id) { return ids.contains(id); }

    WheelFavorites toggle(String id) {
        if (!valid(id)) return this;
        List<String> next = new ArrayList<>(ids);
        if (!next.remove(id)) {
            if (next.size() >= LIMIT) return this; // Do not silently evict another pin.
            next.add(id);
        }
        return new WheelFavorites(next);
    }

    <T> List<Slot<T>> slots(List<T> catalog, Function<T, String> idOf) {
        Map<String, T> byId = new HashMap<>();
        for (T option : catalog) byId.putIfAbsent(idOf.apply(option), option);
        List<Slot<T>> out = new ArrayList<>(ids.size());
        for (String id : ids) out.add(new Slot<>(id, byId.get(id)));
        return List.copyOf(out);
    }

    static int pageCount(int count) { return Math.max(1, (count + ALL_PAGE_SIZE - 1) / ALL_PAGE_SIZE); }

    static <T> List<Slot<T>> page(List<T> catalog, Function<T, String> idOf, int page) {
        int start = Math.clamp(page, 0, pageCount(catalog.size()) - 1) * ALL_PAGE_SIZE;
        int end = Math.min(start + ALL_PAGE_SIZE, catalog.size());
        List<Slot<T>> out = new ArrayList<>(end - start);
        for (T option : catalog.subList(start, end)) out.add(new Slot<>(idOf.apply(option), option));
        return List.copyOf(out);
    }

    private static boolean valid(String id) {
        return id != null && id.length() <= CatalogLimits.MAX_OPTION_CHARS && ID.matcher(id).matches();
    }

    static WheelFavorites read(Path file) throws IOException {
        byte[] bytes;
        try (var in = Files.newInputStream(file)) {
            bytes = in.readNBytes(MAX_FILE_BYTES + 1);
        } catch (NoSuchFileException notCreatedYet) {
            return EMPTY;
        }
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Skill wheel favorites file is too large");
        var ordered = new LinkedHashSet<String>();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\R")) {
            String candidate = line.trim();
            if (valid(candidate)) ordered.add(candidate);
            if (ordered.size() >= LIMIT) break;
        }
        return new WheelFavorites(List.copyOf(ordered));
    }

    void write(Path file) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, "favorites-", ".tmp");
        try {
            Files.write(temp, ids, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
