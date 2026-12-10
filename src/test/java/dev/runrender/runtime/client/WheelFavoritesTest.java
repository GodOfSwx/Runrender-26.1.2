package dev.runrender.runtime.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class WheelFavoritesTest {
    @TempDir Path tmp;
    record Skill(String id, String displayName) {}

    @Test void pinsByStableIdNotCatalogOrderOrTranslatedName() {
        var prefs = WheelFavorites.EMPTY.toggle("demo:beta").toggle("demo:alpha");
        var slots = prefs.slots(List.of(new Skill("demo:alpha", "New name"), new Skill("demo:beta", "Other")), Skill::id);
        assertEquals("demo:beta", slots.getFirst().id());
        assertEquals("New name", slots.getLast().option().displayName());
        assertTrue(slots.getFirst().available());
    }

    @Test void loadIsBoundedAndOnePinCannotSilentlyReplaceAnother() throws IOException {
        var file = tmp.resolve("favorites.txt");
        Files.writeString(file, "in valid\ndemo:skill0\ndemo:skill0\n"
                + String.join("\n", IntStream.range(1, 12).mapToObj(i -> "demo:skill" + i).toList()));
        var full = WheelFavorites.read(file);
        assertEquals(8, full.size());
        assertSame(full, full.toggle("demo:new"));
        assertFalse(full.contains("demo:skill8"));
        var replaced = full.toggle("demo:skill3").toggle("demo:new");
        assertEquals(8, replaced.size());
        assertTrue(replaced.contains("demo:new"));
        assertFalse(replaced.contains("demo:skill3"));
        assertFalse(full.contains("demo:new"));
    }

    @Test void removedSkillCannotBeEquippedAndCanRecoverOrBeUnpinnedOffline() {
        var prefs = WheelFavorites.EMPTY.toggle("pack:temporary");
        var missing = prefs.slots(List.<Skill>of(), Skill::id).getFirst();
        assertFalse(missing.available());
        assertNull(missing.option());
        assertEquals("pack:temporary", missing.id());
        var restored = new Skill(missing.id(), "Restored");
        assertSame(restored, prefs.slots(List.of(restored), Skill::id).getFirst().option());
        assertEquals(0, prefs.toggle(missing.id()).size());
    }

    @Test void preferencesSurviveRestartAndFailedReadCannotBecomeDiskWrites() throws IOException {
        var file = tmp.resolve("config/runrender-wheel-favorites.txt");
        assertEquals(0, WheelFavorites.read(file).size());
        WheelFavorites.EMPTY.toggle("demo:b").toggle("demo:a").write(file);
        assertEquals(List.of("demo:b","demo:a"), WheelFavorites.read(file).slots(List.<Skill>of(), Skill::id)
                .stream().map(WheelFavorites.Slot::id).toList());
        WheelFavorites.EMPTY.write(file);
        assertEquals(0, WheelFavorites.read(file).size());
        String oversized = "a".repeat(8193);
        Files.writeString(file, oversized);
        assertThrows(IOException.class, () -> WheelFavorites.read(file));
        assertEquals(oversized, Files.readString(file));
    }

    @Test void allPagesRetainFullServerCatalogAndClampAfterReload() {
        var all = IntStream.range(0, 20).mapToObj(i -> new Skill("demo:s" + i,"Skill")).toList();
        var regrouped = IntStream.range(0, WheelFavorites.pageCount(all.size()))
                .mapToObj(i -> WheelFavorites.page(all, Skill::id, i)).flatMap(List::stream)
                .map(WheelFavorites.Slot::option).toList();
        assertEquals(all, regrouped);
        assertEquals(2, WheelFavorites.page(all, Skill::id, 7).size());
        assertEquals(all.getFirst(), WheelFavorites.page(all.subList(0,3), Skill::id, 2).getFirst().option());
        assertTrue(WheelFavorites.page(List.<Skill>of(), Skill::id, 0).isEmpty());
    }
}
