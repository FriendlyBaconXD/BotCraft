package dev.botcraft.modcompat;

import dev.botcraft.BotCraft;
import dev.botcraft.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server-side compatibility for henkelmax's GraveStone Mod.
 *
 * <p>GraveStone Mod normally stores a player's inventory in a block that the
 * player later breaks. A BotCraft player has no client, so it cannot perform
 * that interaction. The adapter lets the mod create its grave through its
 * normal death event, then performs the equivalent of recovering that grave
 * when the bot's replacement player is ready. It clears the grave's contents
 * before removing the mod's death record, so the bot never duplicates items
 * while the memorial block remains in the world.</p>
 *
 * <p>No GraveStone classes are referenced in the compiled linkage. This is
 * intentional: the adapter works with both the relocated
 * {@code de.maxhenkel.gravestone.corelib} package used by current releases
 * and the older {@code de.maxhenkel.corelib} package, and BotCraft remains
 * loadable when the optional mod is absent.</p>
 */
public final class GravestoneAdapter implements ModAdapter {
    private static final String MOD_ID = "gravestone";
    private static final String[] DEATH_MANAGER_CLASSES = {
            "de.maxhenkel.gravestone.corelib.death.DeathManager",
            "de.maxhenkel.corelib.death.DeathManager"
    };
    private static final long DEATH_TIME_TOLERANCE_MS = 5_000L;

    /** Wall-clock time of the most recent BotCraft death awaiting recovery. */
    private final Map<UUID, Long> pendingDeaths = new HashMap<>();

    @Override
    public String modId() {
        return MOD_ID;
    }

    @Override
    public boolean available() {
        return Platform.get().isModLoaded(MOD_ID);
    }

    @Override
    public void onBotDeath(ServerPlayer player) {
        if (Platform.get().keepInventoryEnabled((ServerLevel) player.level())) {
            // GraveStone Mod also honours keepInventory; BotCraft's normal
            // player-data respawn path handles this case.
            pendingDeaths.remove(player.getUUID());
            return;
        }
        pendingDeaths.put(player.getUUID(), System.currentTimeMillis());
    }

    @Override
    public void onBotRespawn(ServerPlayer player) {
        Long deathStartedAt = pendingDeaths.remove(player.getUUID());
        if (deathStartedAt == null) {
            return;
        }

        try {
            RecoveryCandidate candidate = findLatestDeath(player);
            if (candidate == null) {
                BotCraft.LOGGER.debug("[BotCraft] Gravestone has no recoverable death record for {}", player.getScoreboardName());
                return;
            }
            if (candidate.timestamp > 0L
                    && candidate.timestamp < deathStartedAt - DEATH_TIME_TOLERANCE_MS) {
                BotCraft.LOGGER.debug("[BotCraft] Gravestone record for {} predates its current death", player.getScoreboardName());
                return;
            }

            BlockEntity grave = findGrave(candidate.level, candidate.death);
            if (grave == null) {
                // Do not consume the record if the grave could not be found:
                // otherwise a delayed chunk load could turn a recoverable grave
                // into silent item loss or, worse, a duplicate.
                BotCraft.LOGGER.warn("[BotCraft] could not locate {}'s Gravestone; leaving its loot untouched",
                        player.getScoreboardName());
                return;
            }

            Object graveDeath = invokeNoArg(grave, "getDeath");
            if (graveDeath == null) {
                return;
            }
            int recovered = recoverItems(player, graveDeath);
            recoverExperience(player, graveDeath);

            // clearContent is the mod's own supported way to empty a grave;
            // doing it before removeDeath makes the operation idempotent.
            invokeNoArg(grave, "clearContent");
            invokeRemoveDeath(candidate.manager, candidate.level, candidate.death);

            BotCraft.LOGGER.info("[BotCraft] recovered {} item stack(s) from {}'s Gravestone",
                    recovered, player.getScoreboardName());
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] Gravestone recovery failed for {}: {}",
                    player.getScoreboardName(), t.toString());
        }
    }

    @Override
    public void reset() {
        pendingDeaths.clear();
    }

    private RecoveryCandidate findLatestDeath(ServerPlayer player) {
        Class<?> manager = findDeathManager();
        if (manager == null) {
            return null;
        }

        List<RecoveryCandidate> candidates = new ArrayList<>();
        MinecraftServer server = player.getServer();
        if (server == null) {
            return null;
        }

        for (ServerLevel level : server.getAllLevels()) {
            for (Method method : manager.getMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || !method.getName().equals("getDeaths")) {
                    continue;
                }
                Class<?>[] parameters = method.getParameterTypes();
                try {
                    Object result;
                    if (parameters.length == 2
                            && parameters[1] == UUID.class
                            && parameters[0].isAssignableFrom(level.getClass())) {
                        result = method.invoke(null, level, player.getUUID());
                    } else {
                        continue;
                    }
                    if (!(result instanceof Iterable<?> deaths)) {
                        continue;
                    }
                    for (Object death : deaths) {
                        if (death == null) {
                            continue;
                        }
                        Object owner = invokeNoArg(death, "getPlayerUUID");
                        if (!player.getUUID().equals(owner)) {
                            continue;
                        }
                        candidates.add(new RecoveryCandidate(manager, level, death,
                                longValue(death, "getTimestamp")));
                    }
                } catch (Throwable ignored) {
                    // API details differ between mod versions; try the next
                    // compatible overload rather than affecting bot respawn.
                }
            }
        }

        // A few older builds only expose getDeaths(ServerPlayer).
        for (Method method : manager.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || !method.getName().equals("getDeaths")) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length != 1 || !parameters[0].isAssignableFrom(player.getClass())) {
                continue;
            }
            try {
                Object result = method.invoke(null, player);
                if (result instanceof Iterable<?> deaths) {
                    for (Object death : deaths) {
                        if (death == null || !player.getUUID().equals(invokeNoArg(death, "getPlayerUUID"))) {
                            continue;
                        }
                        candidates.add(new RecoveryCandidate(manager, player.serverLevel(), death,
                                longValue(death, "getTimestamp")));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        return candidates.stream()
                .max(Comparator.comparingLong(RecoveryCandidate::timestamp))
                .orElse(null);
    }

    private static Class<?> findDeathManager() {
        for (String name : DEATH_MANAGER_CLASSES) {
            try {
                return Class.forName(name, false, GravestoneAdapter.class.getClassLoader());
            } catch (ClassNotFoundException ignored) {
            }
        }
        return null;
    }

    private static BlockEntity findGrave(ServerLevel level, Object death) {
        Object posObject = invokeNoArg(death, "getBlockPos");
        if (!(posObject instanceof BlockPos deathPos)) {
            return null;
        }

        Object deathId = invokeNoArg(death, "getId");
        Object owner = invokeNoArg(death, "getPlayerUUID");
        int minY = Math.max(level.getMinBuildHeight(), deathPos.getY());
        int maxY = level.getMaxBuildHeight();
        for (int y = minY; y < maxY; y++) {
            BlockEntity blockEntity = level.getBlockEntity(new BlockPos(deathPos.getX(), y, deathPos.getZ()));
            if (blockEntity == null || !blockEntity.getClass().getSimpleName().contains("GraveStone")) {
                continue;
            }
            Object tileDeath = invokeNoArg(blockEntity, "getDeath");
            if (tileDeath == null) {
                continue;
            }
            Object tileDeathId = invokeNoArg(tileDeath, "getId");
            Object tileOwner = invokeNoArg(tileDeath, "getPlayerUUID");
            if ((deathId != null && deathId.equals(tileDeathId))
                    || (owner != null && owner.equals(tileOwner))) {
                return blockEntity;
            }
        }
        return null;
    }

    private static int recoverItems(ServerPlayer player, Object death) {
        Object allItems = invokeNoArg(death, "getAllItems");
        if (!(allItems instanceof Iterable<?> items)) {
            return 0;
        }
        int recovered = 0;
        for (Object value : items) {
            if (!(value instanceof ItemStack stack) || stack.isEmpty()) {
                continue;
            }
            ItemStack remaining = stack.copy();
            player.getInventory().add(remaining);
            if (!remaining.isEmpty()) {
                ItemEntity entity = new ItemEntity(
                        player.level(), player.getX(), player.getY() + 0.5, player.getZ(), remaining);
                player.level().addFreshEntity(entity);
            }
            recovered++;
        }
        return recovered;
    }

    private static void recoverExperience(ServerPlayer player, Object death) {
        int experience = (int) longValue(death, "getExperience");
        if (experience <= 0) {
            return;
        }
        try {
            Method giveLevels = player.getClass().getMethod("giveExperienceLevels", int.class);
            giveLevels.invoke(player, experience);
        } catch (Throwable ignored) {
            // XP is best-effort; inventory recovery remains independent.
        }
    }

    private static void invokeRemoveDeath(Class<?> manager, ServerLevel level, Object death) {
        for (Method method : manager.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || !method.getName().equals("removeDeath")) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length != 2 || !parameters[0].isAssignableFrom(level.getClass())
                    || !parameters[1].isAssignableFrom(death.getClass())) {
                continue;
            }
            try {
                method.invoke(null, level, death);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) {
            return null;
        }
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long longValue(Object target, String methodName) {
        Object value = invokeNoArg(target, methodName);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private record RecoveryCandidate(Class<?> manager, ServerLevel level, Object death, long timestamp) {
    }
}
