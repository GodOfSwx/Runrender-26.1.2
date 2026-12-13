package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;
import dev.runrender.playback.SkillSession;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleBirthPlacementTest {
    private static final double DT = 1.0 / 120;
    private static final String BIRTH = "\"ratePlacement\":\"BIRTH_TIME\",";

    private static SkillDefinition line(String mode, int rate, int capacity) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:spacing","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","duration":1,"path":{"kind":"LINEAR","space":"LOCAL","from":[0,0,0],"to":[0,0,24]},
                  "emit":{%s"rate":%d,"particle":{"capacity":%d,"lifetime":1,"space":"LOCAL"}}}]}}}
                """.formatted(mode, rate, capacity));
    }

    private static SkillSession play(SkillDefinition definition) {
        var session = SkillSession.create(definition);
        session.start();
        return session;
    }

    private static void checkZ(SkillSession session, double... expected) {
        assertNotEquals(SkillSession.State.FAILED, session.state());
        var particles = session.currentSnapshot().particles();
        assertEquals(expected.length, particles.count());
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], particles.z(i), 1e-12, "index " + i);
    }

    @Test
    void endpointIsTheDefaultAndOnlyRateBirthPlacementIsOptIn() {
        for (String mode : new String[]{"", "\"ratePlacement\":\"ENDPOINT\","}) {
            var session = play(line(mode, 240, 64));
            for (int i = 0; i < 4; i++) session.tick(DT);
            checkZ(session, .2, .2, .4, .4, .6, .6, .8, .8);
        }
        var session = play(line(BIRTH, 240, 64));
        for (int i = 0; i < 4; i++) session.tick(DT);
        checkZ(session, .1, .2, .3, .4, .5, .6, .7, .8);
        session.refreshSnapshot();
        session.seekTo(2 * DT, DT);
        checkZ(session, .1, .2, .3, .4);
        session.seekTo(4 * DT, DT);
        checkZ(session, .1, .2, .3, .4, .5, .6, .7, .8);
        var coarse = play(line(BIRTH, 240, 64));
        coarse.tick(4 * DT);
        checkZ(coarse, .1, .2, .3, .4, .5, .6, .7, .8);
    }

    @Test
    void fractionalCarryPlacesEvenSingleBirthsAndSaturationKeepsLatestCrossings() {
        var slow = play(line(BIRTH, 80, 64));
        for (int i = 0; i < 3; i++) slow.tick(DT);
        checkZ(slow, .3, .6);
        var limited = play(line(BIRTH, 240, 2));
        limited.tick(.01875); // 4.5 particles, only the latest two are admitted
        checkZ(limited, .3, .4);
        limited.tick(.001);
        checkZ(limited, .3, .4);
        limited.tick(.002);
        checkZ(limited, .3, .4, .5);
    }

    @Test
    void clippedWindowUsesAuthoredCurveAndOffsetClocksButDoesNotPreAgeOrMoveBurst() {
        var session = play(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:curve","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","delay":0.010,"duration":0.005,
                  "path":{"kind":"BEZIER","segments":[{"p0":[0,0,0],"p1":[2,0,0],"p2":[2,0,0],"p3":[0,0,0]}]},
                  "offset":[{"time":"LIFE"},{"time":"ELEMENT"},{"add":[{"time":"PHASE"},{"time":"EFFECT"}]}],
                  "emit":{"burst":1,"rate":{"mul":[400,{"time":"LIFE"}]},"ratePlacement":"BIRTH_TIME",
                    "motion":{"vel":[0,10,0]},"particle":{"lifetime":1}}}]}}}
                """));
        session.tick(.05);
        checkZ(session, .030, .025, .030);
        var p = session.currentSnapshot().particles();
        assertEquals(1, p.x(0), 1e-12);
        assertEquals(2, p.x(1), 1e-12); // Bézier midpoint 1.5, LIFE offset .5
        assertEquals(.0025, p.y(1), 1e-12);
        assertEquals(1, p.x(2), 1e-12);
        session.tick(.01);
        assertEquals(.1025, session.currentSnapshot().particles().y(1), 1e-12);
    }

    @Test
    void teleportsDoNotConnectOldAndNewAnchors() {
        var space = new SpaceTransform.MutableOrigin();
        space.set(10, 0, 0, Math.PI / 2);
        var session = SkillSession.create(line(BIRTH, 240, 64), space);
        session.start();
        session.tick(DT);
        space.setOriginOnly(100, 0, 0);
        session.tick(DT);
        var p = session.currentSnapshot().particles();
        assertEquals(4, p.count());
        assertEquals(9.9, p.x(0), 1e-12);
        assertEquals(9.8, p.x(1), 1e-12);
        assertEquals(99.7, p.x(2), 1e-12);
        assertEquals(99.6, p.x(3), 1e-12);
    }

    @Test
    void terrainDependentEmittersKeepResolvedEndpointOrHideTheWholeGroup() {
        var session = play(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:terrain","phases":{"p":{"duration":1,"elements":[
                  {"id":"shown","duration":1,"ground":{"whenMissing":"ORIGINAL"},
                   "path":{"kind":"LINEAR","from":[0,0,0],"to":[0,0,24]},
                   "emit":{"rate":240,"ratePlacement":"BIRTH_TIME","particle":{"lifetime":1}}},
                  {"id":"textured","duration":1,
                   "path":{"kind":"LINEAR","from":[0,0,0],"to":[0,0,48]},
                   "emit":{"rate":240,"ratePlacement":"BIRTH_TIME",
                     "particle":{"lifetime":1,"mesh":{"shape":"CUBE","terrainTexture":true}}}},
                  {"id":"hidden","duration":1,"ground":{"whenMissing":"HIDE"},
                   "emit":{"rate":240,"ratePlacement":"BIRTH_TIME","particle":{"lifetime":1}}}]}}}
                """));
        session.tick(DT);
        checkZ(session, .2, .2, .4, .4);
    }

    @Test
    void seededMotionAndAppearanceKeepTheirRandomSequenceAndParticleAges() {
        String spec = """
                {"vdf_version":2,"id":"test:seed","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","duration":1,"path":{"kind":"LINEAR","from":[0,0,0],"to":[0,0,24]},
                  "emit":{%s"rate":240,"burst":3,
                    "motion":{"seed":77,"shape":"RING_STRATIFIED","spread":[1,2,3],"velJitter":[2,3,4]},
                    "particle":{"lifetime":1,"sizeJitter":0.6,"tiles":4}}}]}}}
                """;
        var old = play(VdfJsonReader.load(spec.formatted("")));
        var spaced = play(VdfJsonReader.load(spec.formatted(BIRTH)));
        for (int step = 1; step <= 5; step++) {
            old.tick(DT);
            spaced.tick(DT);
            var a = old.currentSnapshot().particles();
            var b = spaced.currentSnapshot().particles();
            assertEquals(3 + step * 2, b.count());
            assertEquals(a.count(), b.count());
            for (int i = 0; i < b.count(); i++) {
                assertEquals(a.x(i), b.x(i));
                assertEquals(a.y(i), b.y(i));
                double shift = i >= 3 && i % 2 == 1 ? .1 : 0.0;
                assertEquals(a.z(i) - shift, b.z(i), 1e-12);
                assertEquals(a.size(i), b.size(i));
                assertEquals(a.a(i), b.a(i));
                assertEquals(a.u0(i), b.u0(i));
                assertEquals(a.v0(i), b.v0(i));
                assertEquals(a.spawnEpoch(i), b.spawnEpoch(i));
            }
        }
    }

    @Test
    void badPlacementIsRejectedAtTheField() {
        for (String value : new String[]{"null", "1", "false", "\"BIRTH\"", "\" \""}) {
            var error = assertThrows(VdfException.class, () -> line("\"ratePlacement\":" + value + ",", 240, 64));
            assertTrue(error.path().endsWith(".emit.ratePlacement"), error::getMessage);
        }
    }
}
