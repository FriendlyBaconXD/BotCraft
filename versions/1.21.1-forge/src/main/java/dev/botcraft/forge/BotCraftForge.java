package dev.botcraft.forge;

import dev.botcraft.BotCraftCommon;
import dev.botcraft.platform.Platform;
import dev.botcraft.platform.PlatformImplForge;
import net.minecraftforge.fml.common.Mod;

/** MinecraftForge entry point. All gameplay lives in the shared code; this only wires the loader. */
@Mod("botcraft")
public class BotCraftForge {
    public BotCraftForge() {
        Platform.install(new PlatformImplForge());
        BotCraftCommon.init();
    }
}
