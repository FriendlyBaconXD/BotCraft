package dev.botcraft.modcompat;

import dev.botcraft.bot.BotBrain;
import dev.botcraft.world.Blueprint;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A bridge to one other mod. Adapters are optional: the base mod works fully
 * without any of them. The generic adaptation (recognising modded tools/food/
 * ores/recipes/containers structurally) lives in the shared AI utils; adapters
 * add mod-specific behaviour on top (e.g. building a Create power train).
 */
public interface ModAdapter {
    String modId();

    boolean available();

    /** Adds mod-specific placements to a house/base blueprint. */
    default void enhanceHouseBlueprint(List<Blueprint.Placement> plan, BlockPos origin) {
    }

    /** Periodic background work (e.g. feed a millstone). Null = nothing to do now. */
    @Nullable
    default dev.botcraft.ai.task.Task periodicTask(BotBrain brain) {
        return null;
    }
}
