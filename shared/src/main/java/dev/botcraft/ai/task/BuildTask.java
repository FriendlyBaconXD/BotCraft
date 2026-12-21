package dev.botcraft.ai.task;

import dev.botcraft.ai.Mining;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.world.Blueprint;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Executes a blueprint placement-by-placement (bottom-up), skipping blocks that
 * are already correct. Resumable: re-running the same blueprint continues where
 * it left off. Scaffold placements are built like everything else; finishing
 * the build (or failing on materials) hands control back to the planner.
 */
public final class BuildTask extends BaseTask {
    private final BlockPos origin;
    private final List<Blueprint.Placement> placements;
    private final boolean includeScaffold;
    private int index;
    private Task current;
    private int currentFails;
    private String missingItem;

    public BuildTask(BlockPos origin, List<Blueprint.Placement> placements) {
        this(origin, placements, true);
    }

    public BuildTask(BlockPos origin, List<Blueprint.Placement> placements, boolean includeScaffold) {
        super(1800, true);
        this.origin = origin.immutable();
        this.placements = new ArrayList<>(placements);
        this.placements.sort(Comparator
                .comparingInt((Blueprint.Placement p) -> p.scaffold() ? 99 : p.rel().getY())
                .thenComparingInt(p -> p.rel().getX())
                .thenComparingInt(p -> p.rel().getZ()));
        this.includeScaffold = includeScaffold;
    }

    public String missingItem() {
        return missingItem;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        while (index < placements.size()) {
            Blueprint.Placement placement = placements.get(index);
            if (placement.scaffold() && !includeScaffold) {
                index++;
                continue;
            }
            BlockPos worldPos = origin.offset(placement.rel());
            if (PlaceTask.isDesired(player, worldPos, placement.acceptable())) {
                index++;
                current = null;
                currentFails = 0;
                continue;
            }
            if (current == null) {
                // fast-fail on missing materials so the planner can go gather some
                boolean anyMaterial = placement.acceptable().stream()
                        .anyMatch(item -> dev.botcraft.ai.InventoryUtil.countItem(player, item) > 0);
                if (!anyMaterial) {
                    missingItem = placement.acceptable().isEmpty() ? null
                            : dev.botcraft.util.Ids.idOf(placement.acceptable().get(0));
                    return Result.FAIL;
                }
                current = new PlaceTask(worldPos, placement.acceptable());
            }
            brain.setStatus("building " + (index + 1) + "/" + placements.size());
            Result r = current.tick(brain);
            if (r == Result.SUCCESS) {
                index++;
                current = null;
                currentFails = 0;
                continue;
            }
            if (r == Result.FAIL) {
                current = null;
                if (++currentFails >= 2) {
                    brain.logDebug("build: giving up on " + placement.rel() + " after retries");
                    index++;
                    currentFails = 0;
                    continue;
                }
                // try a scaffold-assisted retry: mine obstruction then re-place
                if (ticks % 60 == 0) {
                    Mining.breakInstant(player, worldPos);
                }
                continue;
            }
            return Result.RUNNING;
        }
        return Result.SUCCESS;
    }

    @Override
    public void stop(BotBrain brain) {
        if (current != null) {
            current.stop(brain);
        }
    }

    @Override
    public String name() {
        return "build";
    }
}
