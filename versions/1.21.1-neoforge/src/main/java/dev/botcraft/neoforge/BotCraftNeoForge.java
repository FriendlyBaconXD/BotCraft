package dev.botcraft.neoforge;

import dev.botcraft.BotCraftCommon;
import dev.botcraft.platform.Platform;
import dev.botcraft.platform.PlatformImplNeo;
import net.neoforged.fml.common.Mod;

/** NeoForge entry point. All gameplay lives in the shared code; this only wires the loader. */
@Mod("botcraft")
public class BotCraftNeoForge {
    public BotCraftNeoForge() {
        Platform.install(new PlatformImplNeo());
        BotCraftCommon.init();
    }
}
