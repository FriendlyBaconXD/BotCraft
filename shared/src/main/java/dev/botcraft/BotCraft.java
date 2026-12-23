package dev.botcraft;

import dev.botcraft.config.BotConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared constants/state holder (loader-agnostic). The actual loader entry
 * points are dev.botcraft.fabric.BotCraftFabricEntry (Fabric) and
 * dev.botcraft.neoforge.BotCraftNeoForge (NeoForge); both delegate to
 * BotCraftCommon. Bots are real (server-side) players: they are spawned as
 * ServerPlayer instances with a stub network connection, so the full vanilla
 * player systems (inventory, health, hunger, XP, physics, death, respawn,
 * advancements, other mods' player checks) treat them as players.
 */
public final class BotCraft {
    public static final String MOD_ID = "botcraft";
    public static final String NAME = "BotCraft";
    public static final Logger LOGGER = LoggerFactory.getLogger(NAME);

    public static BotConfig config;

    private BotCraft() {
    }
}
