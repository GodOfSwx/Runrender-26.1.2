package dev.runrender.engine.model;

/** Shared catalog spelling for RunRender IDs accepted without an explicit namespace. */
public final class CatalogIds {
    private CatalogIds() {}

    public static String qualify(String raw) {
        if (raw == null) return "";
        String id = raw.trim();
        return id.isEmpty() || id.indexOf(':') >= 0 ? id : "runrender:" + id;
    }
}
