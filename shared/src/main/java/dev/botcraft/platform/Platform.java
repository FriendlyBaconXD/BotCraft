package dev.botcraft.platform;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;

import java.util.Optional;
import java.util.UUID;

/**
 * The only place where Minecraft-version differences are allowed to leak in.
 * Each supported game version ships one small implementation of this interface
 * (see {@code PlatformImpl} in the per-version source set); everything else in
 * the mod is shared code.
 */
public interface Platform {
    Platform INSTANCE = null; // replaced by PlatformBootstrap via Holder below

    /** Mutable holder so implementations can be installed during mod init. */
    final class Holder {
        public static Platform platform;
    }

    static Platform get() {
        Platform p = Holder.platform;
        if (p == null) {
            throw new IllegalStateException("Platform not installed (PlatformBootstrap.install() not called)");
        }
        return p;
    }

    static void install(Platform platform) {
        Holder.platform = platform;
    }

    String minecraftVersion();

    int detectedModCount();

    boolean isModLoaded(String modId);

    /** Creates the fake ServerPlayer implementation used for bots in this version. */
    ServerPlayer createBotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile);

    /** A connection that swallows every packet: bots have no real client. */
    Connection createStubConnection();

    /**
     * Registers a freshly created bot player with the server's PlayerList
     * (so mob targeting, sleeping, tab list and other mods see a real player)
     * and swaps its network listener for the bot-safe one.
     */
    void placeBotPlayer(MinecraftServer server, GameProfile profile, ServerPlayer player);

    /** Deletes the vanilla playerdata file for a UUID (used before a death-respawn). */
    void deleteSavedPlayerData(MinecraftServer server, UUID id);

    /** True if a vanilla playerdata file already exists for this UUID. */
    boolean savedPlayerDataExists(MinecraftServer server, UUID id);

    /**
     * Tries to craft {@code times} of {@code resultItem} using any recipe known
     * to the game (vanilla or modded, shaped or shapeless), consuming matching
     * ingredients already in the player's inventory. Returns how many were crafted.
     */
    int craftItem(ServerPlayer player, Item resultItem, int times);

    /** Locates a structure (e.g. "minecraft:stronghold") near {@code from}, if the version exposes a way. */
    Optional<BlockPos> locateStructure(ServerLevel level, String structureId, BlockPos from);

    /** True if vanilla player-data files should be used for bot persistence in this version. */
    boolean supportsPlayerDataFiles();

    /** Moves a player within its current level (server-side position set). */
    void snapBot(ServerPlayer player, double x, double y, double z, float yaw, float pitch);

    /** Moves a player to a position, changing dimension if needed. */
    void moveBot(ServerPlayer player, ServerLevel targetLevel, double x, double y, double z, float yaw, float pitch);

    /** Swings the main hand (animation differs across versions). */
    void swingMainHand(ServerPlayer player);

    /** World spawn position of a level. */
    net.minecraft.core.BlockPos sharedSpawnPos(ServerLevel level);

    /** keepInventory gamerule state. */
    boolean keepInventoryEnabled(ServerLevel level);

    /** Attempts to sleep in the bed at {@code bedPos}; true when sleeping started. */
    boolean trySleepInBed(ServerPlayer player, net.minecraft.core.BlockPos bedPos);

    /** "minecraft:overworld"-style dimension id string. */
    String dimensionIdString(net.minecraft.world.level.Level level);

    /** Whether the source has at least the given command permission level. */
    boolean hasCommandPermission(net.minecraft.commands.CommandSourceStack source, int level);

    /** Is it daytime (beds usable / sleep over)? */
    boolean isDaytime(net.minecraft.world.level.Level level);

    /** Currently selected hotbar slot of an inventory. */
    int selectedSlot(net.minecraft.world.entity.player.Inventory inventory);

    /** Selects a hotbar slot. */
    void selectSlot(net.minecraft.world.entity.player.Inventory inventory, int slot);

    /** A single-word string argument type accepted by this version's command system. */
    com.mojang.brigadier.arguments.ArgumentType<String> wordArgument();

    /** A greedy (rest-of-input) string argument type accepted by this version's command system. */
    com.mojang.brigadier.arguments.ArgumentType<String> greedyStringArgument();

    /** A quoted-or-single-token string argument (allows commas etc., unlike word()). */
    com.mojang.brigadier.arguments.ArgumentType<String> stringArgument();

    /** Copies a bot's saved playerdata to a new UUID (used when renaming a bot). */
    void copyPlayerData(MinecraftServer server, UUID from, UUID to);

    /** Attaches an unsigned skin texture property to a game profile. */
    void applySkinTexture(GameProfile profile, String textureValue);

    /** Sets a scoreboard team's colour from a ChatFormatting/TeamColor name (team type differs per version). */
    void setTeamColor(Object team, String colorName);

    /** Loader config directory (Fabric: config/, NeoForge: config/). */
    java.nio.file.Path configDir();

    /** Registers server lifecycle callbacks with this loader's event system. */
    void registerLifecycle(java.util.function.Consumer<MinecraftServer> onStarted,
                           java.util.function.Consumer<MinecraftServer> onTick,
                           java.util.function.Consumer<MinecraftServer> onStopping);

    /** Registers a command-tree registrar with this loader's command system. */
    void registerCommands(java.util.function.Consumer<com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>> registrar);
}
