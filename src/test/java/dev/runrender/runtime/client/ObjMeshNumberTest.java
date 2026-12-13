package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ObjMeshNumberTest {
    @Test
    void preservesSignOnFallbackIncludingNegativeZero() {
        checkDecimal("-0.01234567890123456");
        checkDecimal("-0.000000000000000125");
        checkDecimal("-0.00000000000000000");
    }

    @Test
    void roundsOnceAroundTheMidpointBetweenOneAndItsNextFloat() {
        for (String sign : new String[]{"+", "-"}) {
            checkDecimal(sign + "1.000000059604644775390624");
            checkDecimal(sign + "1.000000059604644775390625");
            checkDecimal(sign + "1.000000059604644775390626");
        }
    }

    @Test
    void acceptsShortDecimalsExactOperandBoundariesAndExponents() {
        for (String value : new String[]{"-0", "-.25", "1.", "+000.00250", "-0.123456",
                "16777216", "16777217", "0.0016777216", "0.0016777217",
                "0.0000000001", "0.00000000001", "-1.25e-16", "+2E+1"}) {
            checkDecimal(value);
        }
    }

    private static void checkDecimal(String value) {
        var mesh = ObjMesh.parse("""
                v %1$s 0 0
                v %1$s 1 0
                v %1$s 0 1
                vt %1$s 0.5
                f 1/1 2/1 3/1
                """.formatted(value), null, false);
        assertEquals(1, mesh.quadCount());
        assertEquals(1, mesh.triangleCount());
        int expected = Float.floatToRawIntBits(Float.parseFloat(value));
        int first = mesh.triIndices()[0];
        assertEquals(expected, Float.floatToRawIntBits(mesh.positions()[0]), value);
        assertEquals(expected, Float.floatToRawIntBits(mesh.uvs()[0]), value);
        assertEquals(expected, Float.floatToRawIntBits(mesh.triPositions()[first * 3]), value);
        assertEquals(expected, Float.floatToRawIntBits(mesh.triUvs()[first * 2]), value);
    }

    @Test
    void preservesNegativeNormalsAndClampsNegativeMaterialChannels() {
        var mesh = ObjMesh.parse("""
                v 0 0 0
                v 1 0 0
                v 0 1 0
                vn -0.01234567890123456 1 0
                usemtl sky
                f 1//1 2//1 3//1
                """, """
                newmtl sky
                Kd -0.01234567890123456 0.5 1
                """, false);
        assertTrue(mesh.normals()[0] < 0);
        assertTrue(mesh.triNormals()[0] < 0);
        assertEquals(0.0f, mesh.colors()[0]);
        assertEquals(0.0f, mesh.triColors()[0]);
    }
}
