package dev.botcraft;

import dev.botcraft.bot.BotManager;
import dev.botcraft.command.BotCraftCommand;
import dev.botcraft.config.BotConfig;
import dev.botcraft.platform.Platform;
import dev.botcraft.platform.PlatformBootstrap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * BotCraft entry point. Bots are real (server-side) players: they are spawned as
 * ServerPlayer instances with a stub network connection, so the full vanilla
 * player systems (inventory, health, hunger, XP, physics, death, respawn,
 * advancements, other mods' player checks) treat them as players.
 */
public final class BotCraft implements ModInitializer {
    public static final String MOD_ID = "botcraft";
    public static final String NAME = "BotCraft";
    public static final Logger LOGGER = LoggerFactory.getLogger(NAME);

    public static BotConfig config;

    @Override
    public void onInitialize() {
        PlatformBootstrap.install();
        config = BotConfig.load();
        LOGGER.info("[BotCraft] loaded for Minecraft {} ({} mods detected)",
                Platform.get().minecraftVersion(), Platform.get().detectedModCount());

        BotManager.registerLifecycle();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                BotCraftCommand.register(dispatcher));

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> BotManager.shutdown(server));
    }
}
