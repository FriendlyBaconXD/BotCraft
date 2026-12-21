package dev.botcraft.ai.task;

import dev.botcraft.bot.BotBrain;

/** Task base class with a tick timeout so a stuck bot always recovers and re-plans. */
public abstract class BaseTask implements Task {
    protected final int timeoutTicks;
    protected int ticks;

    protected BaseTask(int timeoutTicks) {
        this.timeoutTicks = timeoutTicks;
    }

    protected BaseTask(int timeoutSeconds, boolean seconds) {
        this.timeoutTicks = timeoutSeconds * 20;
    }

    @Override
    public final Result tick(BotBrain brain) {
        ticks++;
        if (ticks > timeoutTicks) {
            stop(brain);
            return Result.FAIL;
        }
        return tickInternal(brain);
    }

    protected abstract Result tickInternal(BotBrain brain);

    protected boolean timedOut() {
        return ticks > timeoutTicks;
    }
}
