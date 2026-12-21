package dev.botcraft.ai.task;

import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.bot.BotBrain;

/** Eats the best food carried. */
public final class EatTask extends BaseTask {
    public EatTask() {
        super(10, true);
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        brain.navigator().stop();
        brain.setStatus("eating");
        boolean ate = InventoryUtil.eatBestFood(brain.player());
        return ate ? Result.SUCCESS : Result.FAIL;
    }

    @Override
    public String name() {
        return "eat";
    }
}
