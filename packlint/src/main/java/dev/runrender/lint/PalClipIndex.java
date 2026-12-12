package dev.runrender.lint;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Declaration-only index for the PAL version pinned by RunRender.
 * PlayerAnimResources prefixes each UniversalAnimLoader key with the resource namespace.
 * The JSON filename/directory never contributes to the clip's path.
 */
final class PalClipIndex {
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern PATH = Pattern.compile("[a-z0-9/._-]+");
    private static final int MAX_FILES = 8192;
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 64 * 1024 * 1024;

    private final Set<String> clips = new HashSet<>();
    private final BiConsumer<String, String> warn;
    private int files;
    private int bytes;

    private PalClipIndex(BiConsumer<String, String> warn) {
        this.warn = warn;
    }

    static Set<String> scan(Path root, BiConsumer<String, String> warn) {
        var index = new PalClipIndex(warn);
        Path assets = root.resolve("assets");
        if (!Files.isDirectory(assets, LinkOption.NOFOLLOW_LINKS)) return Set.of();
        try (var namespaces = Files.newDirectoryStream(assets)) {
            for (Path namespace : namespaces) {
                String name = namespace.getFileName().toString();
                if (!NAMESPACE.matcher(name).matches() || !Files.isDirectory(namespace, LinkOption.NOFOLLOW_LINKS)) continue;
                Path animations = namespace.resolve("player_animations");
                if (!Files.isDirectory(animations, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var paths = Files.walk(animations)) {
                    var it = paths.iterator();
                    while (it.hasNext()) {
                        Path file = it.next();
                        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                                || !file.getFileName().toString().endsWith(".json")
                                || !PATH.matcher(animations.relativize(file).toString().replace(File.separatorChar, '/')).matches()) {
                            continue;
                        }
                        if (!index.read(name, file, root)) return index.clips;
                    }
                }
            }
        } catch (IOException | UncheckedIOException ex) {
            warn.accept("assets", "Could not finish the PAL clip scan: " + ex.getMessage());
        }
        return index.clips;
    }

    private boolean read(String namespace, Path file, Path root) {
        String path = root.relativize(file).toString().replace(File.separatorChar, '/');
        if (++files > MAX_FILES || bytes == MAX_TOTAL_BYTES) {
            warn.accept(path, "PAL clip scan limit reached; the index may be incomplete");
            return false;
        }
        int limit = Math.min(MAX_FILE_BYTES, MAX_TOTAL_BYTES - bytes);
        try (var in = Files.newInputStream(file)) {
            byte[] content = in.readNBytes(limit + 1);
            bytes += Math.min(content.length, MAX_TOTAL_BYTES - bytes);
            if (content.length > limit) {
                warn.accept(path, "PAL animation JSON exceeds the scan size limit; file skipped");
                return bytes < MAX_TOTAL_BYTES;
            }
            readDeclarations(namespace, JsonParser.parseString(new String(content, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (IOException | RuntimeException ex) {
            warn.accept(path, "Could not index PAL clips: " + ex.getMessage());
        }
        return true;
    }

    private void readDeclarations(String namespace, JsonObject root) {
        if (root.has("animations")) {
            // Bedrock/Blockbench: only the map keys are used, even if a clip contains its own name.
            for (var entry : root.getAsJsonObject("animations").entrySet()) {
                if (entry.getValue().isJsonObject()) add(namespace, entry.getKey());
            }
            return;
        }
        // Legacy PlayerAnimator/Emotecraft: PAL uses the normalized name or the animation UUID.
        JsonObject emote = root.getAsJsonObject("emote");
        if (emote == null || !emote.has("moves") || !emote.get("moves").isJsonArray()) {
            throw new IllegalArgumentException("expected an animations object or an emote with a moves array");
        }
        JsonElement name = root.get("name");
        if (name != null) {
            if (!name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("expected a string PAL emote name");
            }
            add(namespace, name.getAsString().toLowerCase(Locale.ROOT).replace("\"", "").replace(' ', '_'));
        } else if (root.has("uuid")) {
            add(namespace, UUID.fromString(root.get("uuid").getAsString()).toString());
        }
        // If the UUID is generated by PAL from parsed animation content, it cannot be derived
        // by this declaration scanner. Describe all misses as "not found in this root".
    }

    private void add(String namespace, String path) {
        if (PATH.matcher(path).matches()) clips.add(namespace + ":" + path);
    }
}
