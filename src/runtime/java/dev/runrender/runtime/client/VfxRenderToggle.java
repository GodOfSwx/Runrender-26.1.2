package dev.runrender.runtime.client;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/** Session-only render preferences. Minimal mode masks individual choices without overwriting them. */
enum VfxRenderToggle {
    MINIMAL("minimal", false),
    VOLUME("volume", true),
    LIGHT_POOL("lightpool", true);

    private final String key;
    private volatile boolean enabled;

    VfxRenderToggle(String key, boolean enabled) {
        this.key = key;
        this.enabled = enabled;
    }

    boolean active() {
        return enabled && (this == MINIMAL || !MINIMAL.enabled);
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal(key)
                .executes(ctx -> report(ctx.getSource()))
                .then(Commands.literal("on").executes(ctx -> set(ctx.getSource(), true)))
                .then(Commands.literal("off").executes(ctx -> set(ctx.getSource(), false)));
    }

    private int set(CommandSourceStack source, boolean value) {
        setEnabled(value);
        return report(source);
    }

    private int report(CommandSourceStack source) {
        String message = "VFX | " + status();
        if (enabled && !active()) {
            message += " | " + key + " sẽ bật khi dùng /vdf minimal off";
        }
        Component feedback = Component.literal(message);
        source.sendSuccess(() -> feedback, false);
        return 1;
    }

    static String status() {
        return "minimal=" + MINIMAL.active()
                + " | volume=" + VOLUME.active()
                + " | lightpool=" + LIGHT_POOL.active()
                + " | customGpuPipelines=" + ShaderPackCompat.useCustomGpuPipelines();
    }
}
