package dev.runrender.definition;

import dev.runrender.model.VdfException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class EmitterSeedTest {
    private static long seed(String motion) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:seed","phases":{"p":{"elements":[{
                  "id":"e","emit":{"motion":{%s},"particle":{"lifetime":1}}}]}}}
                """.formatted(motion)).phase("p").elements().getFirst().emitter().seed();
    }

    @Test
    void seedsPreserveAllSignedLongBitsWithoutChangingTheDefault() {
        assertEquals(1L, seed(""));
        for (long value : new long[]{Long.MIN_VALUE, -2147483649L, -7L, 0L, 2147483648L, 2147483649L,
                9007199254740993L, Long.MAX_VALUE}) {
            assertEquals(value, seed("\"seed\":" + value));
        }
        assertEquals(12300L, seed("\"seed\":1.23e4"));
    }

    @Test
    void fractionsAndOverflowAreRejectedEvenWhenDoubleWouldRoundToAnInteger() {
        for (String invalid : new String[]{"1.00000000000000001", "-9223372036854775809", "9223372036854775808"}) {
            var ex = assertThrows(VdfException.class, () -> seed("\"seed\":" + invalid));
            assertEquals("phases.p.elements[0].emit.motion.seed", ex.path());
        }
    }
}
