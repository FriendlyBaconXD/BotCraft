package dev.botcraft.ai.task;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/**
 * Gets to a target dimension: if already there, done. Otherwise travels to the
 * known portal position (passed in) or finds a portal block nearby and steps in.
 */
public final class FindPortalAndEnterTask extends BaseTask {
    private final ResourceKey<Level> targetDimension;
    private final BlockPos knownPortalInside; // nullable

    public FindPortalAndEnterTask(ResourceKey<Level> targetDimension, BlockPos knownPortalInside) {
        super(600, true);
        this.targetDimension = targetDimension;
        this.knownPortalInside = knownPortalInside;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        if (player.level().dimension() == targetDimension) {
            return Result.SUCCESS;
        }
        brain.setStatus("travelling to " + targetDimension);
        BlockPos target = knownPortalInside;
        if (target == null) {
            target = BlockUtil.findNearest(player.level(), player.blockPosition(), 48,
                    state -> state.getBlock() == Blocks.NETHER_PORTAL || state.getBlock() == Blocks.END_PORTAL);
        }
        if (target == null) {
            return Result.FAIL;
        }
        var enter = new PortalEnterTask(target);
        Result r = enter.tick(brain);
        if (r == Result.SUCCESS) {
            return Result.SUCCESS;
        }
        return r == Result.FAIL ? Result.FAIL : Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "dimension-travel";
    }
}
