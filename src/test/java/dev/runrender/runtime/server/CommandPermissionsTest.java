package dev.runrender.runtime.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CommandPermissionsTest {
    private static CommandSourceStack sourceWithPermissions(PermissionSet permissions) {
        return new CommandSourceStack(
                CommandSource.NULL,
                Vec3.ZERO,
                Vec2.ZERO,
                null,
                permissions,
                "tester",
                Component.literal("tester"),
                null,
                null
        );
    }

    @Test
    void skillRefillAndCooldownResetRequireGamemasterWhileNormalCommandsStayOpen() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        SkillCommands.register(dispatcher);

        CommandSourceStack player = sourceWithPermissions(LevelBasedPermissionSet.ALL);
        CommandSourceStack gamemaster = sourceWithPermissions(LevelBasedPermissionSet.GAMEMASTER);

        var root = dispatcher.getRoot().getChild("skill");
        assertNotNull(root);
        assertTrue(root.canUse(player));
        assertTrue(root.getChild("list").canUse(player));
        assertFalse(root.getChild("cast").canUse(player));
        assertFalse(root.getChild("trace").canUse(player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill trace show", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill trace cast test:skill", player));
        assertTrue(root.getChild("select").canUse(player));
        assertTrue(root.getChild("energy").canUse(player));
        assertTrue(root.getChild("energy").getChild("get").canUse(player));
        assertTrue(root.getChild("inspect").canUse(player));

        assertFalse(root.getChild("reload").canUse(player));
        assertFalse(root.getChild("energy").getChild("refill").canUse(player));
        assertFalse(root.getChild("cooldown").canUse(player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill reload", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill cast", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill energy refill", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("skill cooldown reset", player));

        assertTrue(root.getChild("reload").canUse(gamemaster));
        assertTrue(root.getChild("cast").canUse(gamemaster));
        assertFalse(dispatcher.parse("skill trace cast test:skill 0.7", gamemaster).getReader().canRead());
        assertFalse(dispatcher.parse("skill trace show 2", gamemaster).getReader().canRead());
        assertTrue(root.getChild("energy").getChild("refill").canUse(gamemaster));
        assertTrue(root.getChild("cooldown").canUse(gamemaster));
        assertFalse(dispatcher.parse("skill reload", gamemaster).getReader().canRead());
        assertFalse(dispatcher.parse("skill inspect runrender:void_orb_drop", player).getReader().canRead());
        assertFalse(dispatcher.parse("skill energy refill", gamemaster).getReader().canRead());
        assertFalse(dispatcher.parse("skill cooldown reset", gamemaster).getReader().canRead());

        SkillSpec sample = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:inspect_sample",
                  "stages": [
                    {
                      "id": "slash",
                      "motion": { "mode": "CASTER_ATTACHED", "range": 5.0 },
                      "detector": { "shape": "CONE_SWEEP", "half_angle_deg": 60.0 },
                      "transitions": { "on_kill": { "to": "boom", "signal": "pop" } }
                    },
                    {
                      "id": "boom",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.5 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 10 },
                      "effects": { "damage": 4.0 }
                    }
                  ],
                  "vfx": { "asset": "test:fx" }
                }
                """);
        var lines = SkillCommands.formatInspectLines(sample);
        assertEquals(4, lines.size());
        assertTrue(lines.get(0).contains("test:inspect_sample"));
        assertTrue(lines.get(2).contains("kill->boom(pop)"));
    }

    @Test
    void serverVfxCommandsRequireGamemasterPermissions() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        VfxServerCommands.register(dispatcher);

        CommandSourceStack player = sourceWithPermissions(LevelBasedPermissionSet.ALL);
        CommandSourceStack gamemaster = sourceWithPermissions(LevelBasedPermissionSet.GAMEMASTER);

        var vfx = dispatcher.getRoot().getChild("vfx");
        assertNotNull(vfx);
        assertFalse(vfx.canUse(player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("vfx stop", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("vfx stop 1", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("vfx spawn runrender:shape_3d", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("vfx signal hit", player));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("vfx param 1 x 2.0", player));

        assertTrue(vfx.canUse(gamemaster));
        assertFalse(dispatcher.parse("vfx stop", gamemaster).getReader().canRead());
        assertFalse(dispatcher.parse("vfx stop 1", gamemaster).getReader().canRead());
        assertFalse(dispatcher.parse("vfx spawn runrender:shape_3d", gamemaster).getReader().canRead());
    }
}
