package dev.botcraft.fabric;

import dev.botcraft.BotCraftCommon;
import dev.botcraft.platform.PlatformBootstrap;
import net.fabricmc.api.ModInitializer;

/** Fabric entry point (Minecraft 1.21.1). */
public final class BotCraftFabricEntry implements ModInitializer {
    @Override
    public void onInitialize() {
        PlatformBootstrap.install();
        BotCraftCommon.init();
    }
}
