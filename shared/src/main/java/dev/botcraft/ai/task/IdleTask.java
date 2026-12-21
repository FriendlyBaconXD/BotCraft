package dev.botcraft.ai.task;

import dev.botcraft.ai.LookUtil;
import dev.botcraft.bot.BotBrain;
import net.minecraft.world.phys.Vec3;

/** Stands still and looks around (used while waiting for day / instructions). */
public final class IdleTask extends BaseTask {
    public IdleTask(int seconds) {
        super(seconds, true);
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        brain.navigator().stop();
        brain.setStatus("waiting");
        if (ticks % 40 == 0) {
            double angle = brain.player().tickCount * 0.7;
            Vec3 front = brain.player().getEyePosition().add(Math.sin(angle), 0, Math.cos(angle));
            LookUtil.lookAt(brain.player(), front);
        }
        return ticks >= timeoutTicks ? Result.SUCCESS : Result.RUNNING;
    }

    @Override
    public String name() {
        return "idle";
    }
}
