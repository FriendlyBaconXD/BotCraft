package dev.botcraft.ai.task;

import dev.botcraft.bot.BotBrain;

/** A unit of bot behaviour, ticked once per server tick. */
public interface Task {
    enum Result {RUNNING, SUCCESS, FAIL}

    Result tick(BotBrain brain);

    /** Cleanup when the task is replaced/aborted. */
    default void stop(BotBrain brain) {
    }

    default String name() {
        return getClass().getSimpleName();
    }
}
