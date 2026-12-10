package dev.runrender.engine.model;

import java.util.regex.Pattern;

/**
 * Optional client-side player animation clip bindings (e.g. Player Animation Library / PAL)
 * triggered by server-authoritative cast lifecycle transitions. Purely presentational; never
 * alters gameplay timing, damage, or cancellation rules.
 */
public record SkillAnimationSpec(
        String windupClip,
        String activeClip,
        boolean cancelOnInterrupt
) {
    public static final int MAX_CLIP_ID_CHARS = 128;
    public static final SkillAnimationSpec NONE = new SkillAnimationSpec("", "", true);
    private static final Pattern CLIP_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9/._-]+$");

    public SkillAnimationSpec {
        windupClip = normalizeClip(windupClip, "windup");
        activeClip = normalizeClip(activeClip, "active");
    }

    public boolean hasAny() {
        return !windupClip.isEmpty() || !activeClip.isEmpty();
    }

    public boolean hasWindup() {
        return !windupClip.isEmpty();
    }

    public boolean hasActive() {
        return !activeClip.isEmpty();
    }

    private static String normalizeClip(String raw, String field) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.length() > MAX_CLIP_ID_CHARS || !CLIP_ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid animation." + field + " clip id '" + trimmed + "' (expected namespace:path)");
        }
        return trimmed;
    }
}
