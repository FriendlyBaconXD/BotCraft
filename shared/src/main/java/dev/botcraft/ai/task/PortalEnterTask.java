package dev.botcraft.ai.task;

import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/** Steps into a portal and waits for the dimension change to complete. */
public final class PortalEnterTask extends BaseTask {
    private final BlockPos portalInside;
    private ResourceKey<Level> startDimension;
    private int insideTicks;

    public PortalEnterTask(BlockPos portalInside) {
        super(180, true);
        this.portalInside = portalInside.immutable();
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        if (startDimension == null) {
            startDimension = player.level().dimension();
        }
        brain.setStatus("entering portal");
        if (player.level().dimension() != startDimension) {
            brain.navigator().stop();
            return Result.SUCCESS;
        }
        var nav = brain.navigator().moveTo(portalInside, Navigator.Options.WALK, 0.6);
        if (nav == Navigator.Status.ARRIVED) {
            brain.navigator().stop();
            insideTicks++;
            if (insideTicks > 140) {
                return Result.FAIL; // portal should have triggered by now
            }
        }
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "portal";
    }
}
