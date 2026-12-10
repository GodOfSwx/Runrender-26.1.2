package dev.runrender.runtime.server;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One explicit debug cast. No world, entity, command source, or player references retained. */
final class CastTrace {
    static final int LIMIT = 128, PAGE = 8, CAPTURE_TICKS = 600, RETAIN_TICKS = 1200;
    final UUID owner;
    final String skill;
    final long start;
    private final List<String> events = new ArrayList<>();
    private UUID castId;
    private String stopped;
    boolean dispatching;

    CastTrace(UUID owner, String skill, long now) {
        this.owner = owner;
        this.skill = skill;
        this.start = now;
    }

    boolean inDispatch(UUID caster, String id) {
        return open() && dispatching && castId == null && owner.equals(caster) && skill.equals(id);
    }

    boolean bind(UUID caster, String id, UUID root) {
        if (!inDispatch(caster, id)) return false;
        castId = root;
        return true;
    }

    boolean matches(UUID id) { return open() && castId != null && castId.equals(id); }
    boolean bound() { return castId != null; }
    boolean open() { return stopped == null; }
    String status() { return open() ? "recording" : stopped; }

    void event(long now, String message) {
        if (!open()) return;
        events.add("+" + (now - start) + "t " + (message.length() <= 240 ? message : message.substring(0, 240)));
        if (events.size() == LIMIT) stop("event limit reached");
    }

    void stop(String reason) {
        if (open()) stopped = reason;
        dispatching = false;
    }

    boolean expired(long now) { return now - start >= RETAIN_TICKS; }
    int pages() { return Math.max(1, (events.size() + PAGE - 1) / PAGE); }
    List<String> page(int page) {
        if (page < 1 || page > pages()) return List.of();
        int offset = (page - 1) * PAGE;
        return List.copyOf(events.subList(offset, Math.min(events.size(), offset + PAGE)));
    }
}
