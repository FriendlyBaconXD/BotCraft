package dev.botcraft.modcompat;

import dev.botcraft.BotCraft;
import dev.botcraft.ai.task.Task;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.platform.Platform;
import dev.botcraft.world.Blueprint;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Registry of optional mod bridges, detected at runtime via Fabric Loader. */
public final class ModAdapters {
    private ModAdapters() {
    }

    private static final List<ModAdapter> ADAPTERS = List.of(
            new CreateAdapter(),
            new GravestoneAdapter(),
            new MineColoniesAdapter()
    );

    public static List<ModAdapter> active() {
        List<ModAdapter> out = new ArrayList<>();
        for (ModAdapter adapter : ADAPTERS) {
            try {
                if (adapter.available()) {
                    out.add(adapter);
                }
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] adapter {} failed: {}", adapter.modId(), t.getMessage());
            }
        }
        return out;
    }

    public static boolean isPresent(String modId) {
        return Platform.get().isModLoaded(modId);
    }

    public static void enhanceHouseBlueprint(List<Blueprint.Placement> plan, BlockPos origin) {
        for (ModAdapter adapter : active()) {
            try {
                adapter.enhanceHouseBlueprint(plan, origin);
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] adapter {} blueprint failed: {}", adapter.modId(), t.getMessage());
            }
        }
    }

    @Nullable
    public static Task periodicTask(BotBrain brain) {
        for (ModAdapter adapter : active()) {
            try {
                Task task = adapter.periodicTask(brain);
                if (task != null) {
                    return task;
                }
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] adapter {} periodic failed: {}", adapter.modId(), t.getMessage());
            }
        }
        return null;
    }

    public static void onBotDeath(ServerPlayer player) {
        for (ModAdapter adapter : active()) {
            try {
                adapter.onBotDeath(player);
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] adapter {} death hook failed: {}", adapter.modId(), t.getMessage());
            }
        }
    }

    public static void onBotRespawn(ServerPlayer player) {
        for (ModAdapter adapter : active()) {
            try {
                adapter.onBotRespawn(player);
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] adapter {} respawn hook failed: {}", adapter.modId(), t.getMessage());
            }
        }
    }

    public static void reset() {
        for (ModAdapter adapter : ADAPTERS) {
            try {
                adapter.reset();
            } catch (Throwable t) {
                BotCraft.LOGGER.debug("[BotCraft] adapter {} reset failed: {}", adapter.modId(), t.getMessage());
            }
        }
    }

    @Nullable
    public static MineColoniesAdapter mineColonies() {
        for (ModAdapter adapter : ADAPTERS) {
            if (adapter instanceof MineColoniesAdapter mc) {
                return mc;
            }
        }
        return null;
    }

    public static String describeActive() {
        List<ModAdapter> active = active();
        if (active.isEmpty()) {
            return "none (generic adaptation only)";
        }
        StringBuilder sb = new StringBuilder();
        for (ModAdapter a : active) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(a.modId());
        }
        return sb.toString();
    }
}
