package dev.runrender.runtime;

import com.mojang.logging.LogUtils;
import dev.runrender.playback.SkillSession;
import net.neoforged.fml.common.Mod;

@Mod(RunRenderMod.ID)
public final class RunRenderMod {
    public static final String ID = "runrender";

    public RunRenderMod() {
        LogUtils.getLogger().info("RunRender initialized ({} ready)", SkillSession.class.getSimpleName());
    }
}
