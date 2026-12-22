package dev.botcraft.ai.task;

import dev.botcraft.bot.BotBrain;

import java.util.List;

/** Runs tasks in order. On failure: aborts (failFast) or skips to the next step. */
public final class SequenceTask extends BaseTask {
    private final List<Task> steps;
    private final boolean failFast;
    private int index;

    public SequenceTask(List<Task> steps) {
        this(steps, true);
    }

    public SequenceTask(List<Task> steps, boolean failFast) {
        super(3600, true);
        this.steps = steps;
        this.failFast = failFast;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        while (index < steps.size()) {
            Task step = steps.get(index);
            brain.setStatus("step " + (index + 1) + "/" + steps.size() + ": " + step.name());
            Result r = step.tick(brain);
            if (r == Result.RUNNING) {
                return Result.RUNNING;
            }
            if (r == Result.FAIL && failFast) {
                return Result.FAIL;
            }
            index++;
        }
        return Result.SUCCESS;
    }

    @Override
    public void stop(BotBrain brain) {
        if (index < steps.size()) {
            steps.get(index).stop(brain);
        }
    }

    /** Name of the step currently running (used for chat announcements). */
    public String currentStepName() {
        if (index < steps.size()) {
            Task step = steps.get(index);
            return step instanceof SequenceTask seq ? seq.currentStepName() : step.name();
        }
        return "sequence";
    }

    @Override
    public String name() {
        return "sequence";
    }
}
