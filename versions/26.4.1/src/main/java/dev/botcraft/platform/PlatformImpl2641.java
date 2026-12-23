package dev.botcraft.platform;

import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Pair;
import dev.botcraft.BotCraft;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.bot.BotConnection;
import dev.botcraft.bot.BotListener;
import dev.botcraft.bot.BotPlayer;
import dev.botcraft.util.Ids;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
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

/** Minecraft 26.4.1 (unobfuscated) platform glue. */
final class PlatformImpl2641 implements Platform {

    @Override
    public String minecraftVersion() {
        return "26.4.1";
    }

    @Override
    public int detectedModCount() {
        return FabricLoader.getInstance().getAllMods().size();
    }

    @Override
    public boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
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
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        // 26.4.1: placeNewPlayer no longer loads playerdata (PrepareSpawnTask does it in the
        // real login flow: load NBT into the player, snap to saved position, then place).
        // Replicate that here so bots keep inventory/position across restarts.
        try {
            var nameAndId = new net.minecraft.server.players.NameAndId(profile.id(), profile.name());
            var tagOpt = server.getPlayerList().loadPlayerData(nameAndId);
            if (tagOpt.isPresent()) {
                try (var reporter = new net.minecraft.util.ProblemReporter.ScopedCollector(player.problemPath(), BotCraft.LOGGER)) {
                    var input = net.minecraft.world.level.storage.TagValueInput.create(reporter, server.registryAccess(), tagOpt.get());
                    var saved = input.read(ServerPlayer.SavedPosition.MAP_CODEC)
                            .orElse(ServerPlayer.SavedPosition.EMPTY);
                    saved.dimension().flatMap(k -> Optional.ofNullable(server.getLevel(k))).ifPresent(lvl -> {
                        if (player.level() != lvl) {
                            player.setServerLevel(lvl);
                        }
                    });
                    player.load(input);
                    saved.position().ifPresent(pos -> {
                        var rot = saved.rotation().orElse(new net.minecraft.world.phys.Vec2(0, 0));
                        player.snapTo(pos, rot.x, rot.y);
                    });
                }
            }
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] could not load saved data for {}: {}", profile.name(), t.getMessage());
        }
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        BotListener listener = new BotListener(server, connection, player, cookie);
        connection.setInboundListener(listener);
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
        int crafted = 0;
        int diagTotal = 0, diagCrafting = 0, diagNoPlace = 0, diagNoIng = 0, diagNoMatch = 0, diagWrongResult = 0;
        for (int n = 0; n < times; n++) {
            boolean didCraft = false;
            for (RecipeHolder<?> holder : recipeManager.getRecipes()) {
                diagTotal++;
                Recipe recipe = holder.value();
                if (!(recipe instanceof CraftingRecipe)) {
                    continue;
                }
                diagCrafting++;
                PlacementInfo info;
                try {
                    info = recipe.placementInfo();
                } catch (Throwable t) {
                    continue;
                }
                if (info == null || info.isImpossibleToPlace()) {
                    diagNoPlace++;
                    continue;
                }
                List<Ingredient> ingredients = info.ingredients();
                int width;
                int height;
                if (recipe instanceof ShapedRecipe shaped) {
                    width = shaped.getWidth();
                    height = shaped.getHeight();
                } else {
                    width = Math.max(1, ingredients.size());
                    height = 1;
                }
                if (width <= 0 || height <= 0) {
                    continue;
                }
                var slots = info.slotsToIngredientIndex();
                Map<Integer, Integer> use = new HashMap<>();
                List<ItemStack> grid = new ArrayList<>();
                boolean ok = true;
                int cells = width * height;
                for (int cell = 0; cell < cells; cell++) {
                    int idx = cell < slots.size() ? slots.getInt(cell) : -1;
                    if (idx < 0 || idx >= ingredients.size()) {
                        grid.add(ItemStack.EMPTY);
                        continue;
                    }
                    Ingredient ingredient = ingredients.get(idx);
                    int bestSlot = -1;
                    int bestCount = Integer.MAX_VALUE;
                    var inv = player.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        ItemStack stack = inv.getItem(i);
                        if (stack.isEmpty()) continue;
                        int avail = stack.getCount() - use.getOrDefault(i, 0);
                        if (avail <= 0 || !ingredient.test(stack)) continue;
                        if (stack.getCount() < bestCount) {
                            bestCount = stack.getCount();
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
                    diagNoIng++;
                    continue;
                }
                CraftingInput input;
                try {
                    input = CraftingInput.of(width, height, grid);
                } catch (Exception e) {
                    diagNoIng++;
                    continue;
                }
                boolean matches;
                try {
                    matches = recipe.matches(input, player.level());
                } catch (Throwable t) {
                    continue;
                }
                if (!matches) {
                    diagNoMatch++;
                    continue;
                }
                ItemStack result = recipe.assemble(input);
                if (result.isEmpty() || !result.is(resultItem)) {
                    diagWrongResult++;
                    continue;
                }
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
        if (crafted == 0 && BotCraft.config != null && BotCraft.config.debug) {
            BotCraft.LOGGER.info("[BotCraft] craftItem {} failed: total={} crafting={} noPlace={} noIng={} noMatch={} wrongResult={}",
                    Ids.idOf(resultItem), diagTotal, diagCrafting, diagNoPlace, diagNoIng, diagNoMatch, diagWrongResult);
        }
        return crafted;
    }

    @Override
    public Optional<BlockPos> locateStructure(ServerLevel level, String structureId, BlockPos from) {
        try {
            var registry = level.registryAccess().lookup(Registries.STRUCTURE);
            if (registry.isEmpty()) {
                return Optional.empty();
            }
            ResourceKey<Structure> key = ResourceKey.create(Registries.STRUCTURE, Ids.rl(structureId));
            var holder = registry.get().get(key);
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
        player.snapTo(x, y, z, yaw, pitch);
    }

    @Override
    public void moveBot(ServerPlayer player, ServerLevel targetLevel, double x, double y, double z, float yaw, float pitch) {
        player.teleportTo(targetLevel, x, y, z, java.util.Set.of(), yaw, pitch, false);
    }

    @Override
    public void swingMainHand(ServerPlayer player) {
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND,
                net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
    }

    @Override
    public BlockPos sharedSpawnPos(ServerLevel level) {
        return level.getLevelData().getRespawnData().pos();
    }

    @Override
    public boolean keepInventoryEnabled(ServerLevel level) {
        return level.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY);
    }

    @Override
    public boolean trySleepInBed(ServerPlayer player, BlockPos bedPos) {
        var state = player.level().getBlockState(bedPos);
        if (!(state.getBlock() instanceof net.minecraft.world.level.block.AbstractBedBlock bedBlock)) {
            return false;
        }
        try {
            return player.startSleepInBed(bedBlock, state, bedBlock.getBedRule(player.level(), bedPos), bedPos)
                    .right().isPresent();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String dimensionIdString(net.minecraft.world.level.Level level) {
        return level.dimension().identifier().toString();
    }

    @Override
    public boolean hasCommandPermission(net.minecraft.commands.CommandSourceStack source, int level) {
        return source.permissions().hasPermission(
                new net.minecraft.server.permissions.Permission.HasCommandLevel(
                        net.minecraft.server.permissions.PermissionLevel.byId(level)));
    }

    @Override
    public boolean isDaytime(net.minecraft.world.level.Level level) {
        return level.getOverworldClockTime() % 24000L < 12000L;
    }

    @Override
    public int selectedSlot(net.minecraft.world.entity.player.Inventory inventory) {
        return inventory.getSelectedSlot();
    }

    @Override
    public void selectSlot(net.minecraft.world.entity.player.Inventory inventory, int slot) {
        inventory.setSelectedSlot(slot);
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> wordArgument() {
        return net.minecraft.commands.arguments.StringArgument.word();
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> greedyStringArgument() {
        return net.minecraft.commands.arguments.StringArgument.greedyString();
    }

    @Override
    public com.mojang.brigadier.arguments.ArgumentType<String> stringArgument() {
        return net.minecraft.commands.arguments.StringArgument.string();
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
        profile.properties().put("textures", new com.mojang.authlib.properties.Property("textures", textureValue));
    }

    @Override
    public void setTeamColor(Object team, String colorName) {
        try {
            var tc = net.minecraft.world.scores.TeamColor.byName(colorName);
            ((net.minecraft.world.scores.PlayerTeam) team).setColor(java.util.Optional.ofNullable(tc));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public java.nio.file.Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public void registerLifecycle(java.util.function.Consumer<MinecraftServer> onStarted,
                                  java.util.function.Consumer<MinecraftServer> onTick,
                                  java.util.function.Consumer<MinecraftServer> onStopping) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(onStarted::accept);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(onTick::accept);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(onStopping::accept);
    }

    @Override
    public void registerCommands(java.util.function.Consumer<com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>> registrar) {
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT
                .register((dispatcher, registryAccess, environment) -> registrar.accept(dispatcher));
    }
}
