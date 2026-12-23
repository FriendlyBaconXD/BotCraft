package dev.botcraft.platform;

import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Pair;
import dev.botcraft.BotCraft;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.bot.BotConnection;
import dev.botcraft.bot.BotListener;
import dev.botcraft.bot.BotPlayer;
import dev.botcraft.util.Ids;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Minecraft 1.21.1 (Forge, Mojang mappings) platform glue. */
public final class PlatformImplForge implements Platform {

    @Override
    public String minecraftVersion() {
        return "1.21.1";
    }

    @Override
    public int detectedModCount() {
        return ModList.get().getMods().size();
    }

    @Override
    public boolean isModLoaded(String modId) {
        return ModList.get().isLoaded(modId);
    }

    @Override
    public ServerPlayer createBotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
        return new BotPlayer(server, level, profile);
    }

    @Override
    public Connection createStubConnection() {
        return new BotConnection();
    }

    @Override
    public void placeBotPlayer(MinecraftServer server, GameProfile profile, ServerPlayer player) {
        BotConnection connection = new BotConnection();
        CommonListenerCookie cookie = new CommonListenerCookie(profile, 0, ClientInformation.createDefault(), false);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        // swap in the bot-safe listener (physics only, no anti-cheat/timeout logic)
        BotListener listener = new BotListener(server, connection, player, cookie);
        connection.setInboundListener(listener);
        player.connection = listener;
    }

    @Override
    public void deleteSavedPlayerData(MinecraftServer server, UUID id) {
        try {
            Files.deleteIfExists(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat"));
        } catch (IOException e) {
            BotCraft.LOGGER.warn("[BotCraft] could not delete saved data for {}: {}", id, e.getMessage());
        }
    }

    @Override
    public boolean savedPlayerDataExists(MinecraftServer server, UUID id) {
        return Files.exists(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat"));
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public int craftItem(ServerPlayer player, Item resultItem, int times) {
        RecipeManager recipeManager = player.level().getServer().getRecipeManager();
        var access = player.level().registryAccess();
        int crafted = 0;
        for (int n = 0; n < times; n++) {
            boolean didCraft = false;
            for (RecipeHolder<?> holder : recipeManager.getRecipes()) {
                Recipe recipe = holder.value();
                if (!(recipe instanceof CraftingRecipe)) {
                    continue;
                }
                ItemStack template = recipe.getResultItem(access);
                if (!template.is(resultItem)) {
                    continue;
                }
                List<Ingredient> ingredients;
                int width;
                int height;
                if (recipe instanceof ShapedRecipe shaped) {
                    ingredients = shaped.getIngredients();
                    width = shaped.getWidth();
                    height = shaped.getHeight();
                } else if (recipe instanceof ShapelessRecipe shapeless) {
                    ingredients = shapeless.getIngredients();
                    width = Math.max(1, ingredients.size());
                    height = 1;
                } else {
                    continue;
                }

                // match ingredients against a scratch copy of inventory counts
                Map<Integer, Integer> use = new HashMap<>();
                List<ItemStack> grid = new ArrayList<>();
                boolean ok = true;
                int cells = width * height;
                for (int cell = 0; cell < cells; cell++) {
                    Ingredient ingredient = cell < ingredients.size() ? ingredients.get(cell) : Ingredient.EMPTY;
                    if (ingredient.isEmpty()) {
                        grid.add(ItemStack.EMPTY);
                        continue;
                    }
                    int bestSlot = -1;
                    int bestAvail = Integer.MAX_VALUE;
                    var inv = player.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        ItemStack stack = inv.getItem(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        int avail = stack.getCount() - use.getOrDefault(i, 0);
                        if (avail <= 0 || !ingredient.test(stack)) {
                            continue;
                        }
                        if (stack.getCount() < bestAvail) {
                            bestAvail = stack.getCount();
                            bestSlot = i;
                        }
                    }
                    if (bestSlot < 0) {
                        ok = false;
                        break;
                    }
                    use.merge(bestSlot, 1, Integer::sum);
                    grid.add(player.getInventory().getItem(bestSlot).copyWithCount(1));
                }
                if (!ok) {
                    continue;
                }
                CraftingInput input;
                try {
                    input = CraftingInput.of(width, height, grid);
                } catch (Exception e) {
                    continue;
                }
                if (!recipe.matches(input, player.level())) {
                    continue;
                }
                ItemStack result = recipe.assemble(input, access);
                if (result.isEmpty() || !result.is(resultItem)) {
                    continue;
                }
                // commit: consume ingredients, give result
                use.forEach((slot, cnt) -> player.getInventory().getItem(slot).shrink(cnt));
                InventoryUtil.give(player, result.copy());
                crafted++;
                didCraft = true;
                break;
            }
            if (!didCraft) {
                break;
            }
        }
        return crafted;
    }

    @Override
    public Optional<BlockPos> locateStructure(ServerLevel level, String structureId, BlockPos from) {
        try {
            var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            ResourceKey<Structure> key = ResourceKey.create(Registries.STRUCTURE, Ids.rl(structureId));
            var holder = registry.getHolder(key);
            if (holder.isEmpty()) {
                return Optional.empty();
            }
            var pair = level.getChunkSource().getGenerator()
                    .findNearestMapStructure(level, HolderSet.direct(holder.get()), from, 100, false);
            return pair == null ? Optional.empty() : Optional.of(pair.getFirst());
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] structure locate failed for {}: {}", structureId, t.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public boolean supportsPlayerDataFiles() {
        return true;
    }

    @Override
    public void snapBot(ServerPlayer player, double x, double y, double z, float yaw, float pitch) {
        player.absMoveTo(x, y, z, yaw, pitch);
    }

    @Override
    public void moveBot(ServerPlayer player, ServerLevel targetLevel, double x, double y, double z, float yaw, float pitch) {
        if (player.level() == targetLevel) {
            player.absMoveTo(x, y, z, yaw, pitch);
        } else {
            player.teleportTo(targetLevel, x, y, z, yaw, pitch);
        }
    }

    @Override
    public void swingMainHand(ServerPlayer player) {
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    @Override
    public BlockPos sharedSpawnPos(ServerLevel level) {
        return level.getSharedSpawnPos();
    }

    @Override
    public boolean keepInventoryEnabled(ServerLevel level) {
        return level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_KEEPINVENTORY);
    }

    @Override
    public boolean trySleepInBed(ServerPlayer player, BlockPos bedPos) {
        return player.startSleepInBed(bedPos).right().isPresent();
    }

    @Override
    public String dimensionIdString(net.minecraft.world.level.Level level) {
        return level.dimension().location().toString();
    }

    @Override
    public boolean hasCommandPermission(net.minecraft.commands.CommandSourceStack source, int level) {
        return source.hasPermission(level);
    }

    @Override
    public boolean isDaytime(net.minecraft.world.level.Level level) {
        return level.isDay();
    }

    @Override
    public int selectedSlot(net.minecraft.world.entity.player.Inventory inventory) {
        return inventory.selected;
    }

    @Override
    public void selectSlot(net.minecraft.world.entity.player.Inventory inventory, int slot) {
        inventory.selected = slot;
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> wordArgument() {
        return com.mojang.brigadier.arguments.StringArgumentType.word();
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> greedyStringArgument() {
        return com.mojang.brigadier.arguments.StringArgumentType.greedyString();
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> stringArgument() {
        return com.mojang.brigadier.arguments.StringArgumentType.string();
    }

    @Override
    public void copyPlayerData(MinecraftServer server, UUID from, UUID to) {
        try {
            var dir = server.getWorldPath(LevelResource.PLAYER_DATA_DIR);
            Files.createDirectories(dir);
            Files.copy(dir.resolve(from + ".dat"), dir.resolve(to + ".dat"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            BotCraft.LOGGER.warn("[BotCraft] could not copy playerdata {} -> {}: {}", from, to, e.getMessage());
        }
    }

    @Override
    public void applySkinTexture(GameProfile profile, String textureValue) {
        profile.getProperties().put("textures", new com.mojang.authlib.properties.Property("textures", textureValue));
    }

    @Override
    public void setTeamColor(Object team, String colorName) {
        try {
            ((net.minecraft.world.scores.PlayerTeam) team).setColor(net.minecraft.ChatFormatting.valueOf(colorName));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public java.nio.file.Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public void registerLifecycle(java.util.function.Consumer<MinecraftServer> onStarted,
                                  java.util.function.Consumer<MinecraftServer> onTick,
                                  java.util.function.Consumer<MinecraftServer> onStopping) {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.server.ServerStartedEvent e) -> onStarted.accept(e.getServer()));
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.TickEvent.ServerTickEvent.Post e) -> onTick.accept(e.getServer()));
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.server.ServerStoppingEvent e) -> onStopping.accept(e.getServer()));
    }

    @Override
    public void registerCommands(java.util.function.Consumer<com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>> registrar) {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.RegisterCommandsEvent e) -> registrar.accept(e.getDispatcher()));
    }
}
