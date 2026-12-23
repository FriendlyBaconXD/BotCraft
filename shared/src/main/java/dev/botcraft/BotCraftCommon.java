package dev.botcraft;

import dev.botcraft.bot.BotManager;
import dev.botcraft.command.BotCraftCommand;
import dev.botcraft.config.BotConfig;
import dev.botcraft.platform.Platform;

/**
 * Loader-agnostic bootstrap shared by the Fabric entrypoint and the NeoForge
 * @Mod entrypoint. The platform implementation (installed first) owns all
 * loader-specific event registration.
 */
public final class BotCraftCommon {
    private BotCraftCommon() {
    }

    public static void init() {
        BotCraft.config = BotConfig.load();
        BotCraft.LOGGER.info("[BotCraft] loaded for Minecraft {} ({} mods detected)",
                Platform.get().minecraftVersion(), Platform.get().detectedModCount());
        Platform.get().registerLifecycle(
                BotManager::handleServerStarted,
                BotManager::handleServerTick,
                BotManager::handleServerStopping);
        Platform.get().registerCommands(dispatcher -> BotCraftCommand.register(dispatcher));
    }
}
