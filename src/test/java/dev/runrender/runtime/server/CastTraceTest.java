package dev.runrender.runtime.server;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CastTraceTest {
    @Test void bindsExactlyOneRootDuringActualDispatch() {
        UUID owner = UUID.randomUUID(), root = UUID.randomUUID(), other = UUID.randomUUID();
        var t = new CastTrace(owner, "test:skill", 50);
        assertFalse(t.bind(owner, t.skill, root));
        t.dispatching = true;
        assertFalse(t.bind(other, t.skill, root));
        assertFalse(t.bind(owner, "test:other", root));
        assertTrue(t.bind(owner, t.skill, root));
        assertFalse(t.bind(owner, t.skill, other));
        t.dispatching = false;
        assertTrue(t.matches(root));
        assertFalse(t.matches(other));
        t.stop("finished");
        assertFalse(t.matches(root));
        assertFalse(t.expired(50 + CastTrace.RETAIN_TICKS - 1));
        assertTrue(t.expired(50 + CastTrace.RETAIN_TICKS));
    }

    @Test void limitsMemoryAndChatPagesAndFreezesFinalReport() {
        var t = new CastTrace(UUID.randomUUID(), "test:skill", 10);
        for (int i = 0; i < 500; i++) t.event(10 + i, "signal " + i + "x".repeat(400));
        assertFalse(t.open());
        assertEquals("event limit reached", t.status());
        assertEquals(16, t.pages());
        assertEquals(8, t.page(16).size());
        assertTrue(t.page(16).getLast().startsWith("+127t signal 127"));
        assertTrue(t.page(1).getFirst().length() < 250);
        assertTrue(t.page(-1).isEmpty());
        assertTrue(t.page(17).isEmpty());
        t.stop("finish");
        assertEquals("event limit reached", t.status());
    }
}
