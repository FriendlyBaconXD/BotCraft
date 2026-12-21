package dev.botcraft.ai.task;

import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.platform.Platform;
import dev.botcraft.util.Ids;
import net.minecraft.world.item.Item;

/** Crafts an item (any vanilla/modded recipe) from ingredients already carried. */
public final class CraftTask extends BaseTask {
    private final Item result;
    private final int wantedTotal;

    public CraftTask(String itemId, int wantedTotal) {
        super(30, true);
        this.result = Ids.item(itemId);
        this.wantedTotal = wantedTotal;
    }

    public CraftTask(Item result, int wantedTotal) {
        super(30, true);
        this.result = result;
        this.wantedTotal = wantedTotal;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        brain.navigator().stop();
        int have = InventoryUtil.countItem(brain.player(), result);
        brain.setStatus("crafting " + Ids.idOf(result) + " (" + have + "/" + wantedTotal + ")");
        if (have >= wantedTotal) {
            return Result.SUCCESS;
        }
        int crafted = Platform.get().craftItem(brain.player(), result, wantedTotal - have);
        if (InventoryUtil.countItem(brain.player(), result) >= wantedTotal) {
            return Result.SUCCESS;
        }
        return crafted > 0 ? Result.RUNNING : Result.FAIL;
    }

    @Override
    public String name() {
        return "craft";
    }
}
