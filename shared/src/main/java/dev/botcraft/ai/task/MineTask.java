package dev.botcraft.ai.task;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Mining;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Supplier;

/**
 * Mines one block: walks to a stand position in reach, equips the best tool,
 * then breaks the block with player-like progress. The target can be fixed or
 * supplied by a finder (re-evaluated if the block disappears).
 */
public final class MineTask extends BaseTask {
    private final Supplier<BlockPos> finder;
    private BlockPos target;
    private boolean fixed;
    private int attempts;

    public MineTask(BlockPos target) {
        super(120, true);
        this.target = target.immutable();
        this.fixed = true;
        this.finder = null;
    }

    /** Finder-based: repeatedly finds a matching block near the bot. */
    public MineTask(Supplier<BlockPos> finder) {
        super(180, true);
        this.finder = finder;
    }

    public MineTask(Supplier<BlockPos> finder, int timeoutSeconds) {
        super(timeoutSeconds, true);
        this.finder = finder;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        if (target == null || level.getBlockState(target).isAir()) {
            if (fixed) {
                return Result.SUCCESS;
            }
            target = finder.get();
            if (target == null) {
                return Result.FAIL;
            }
            attempts = 0;
        }
        brain.setStatus("mining " + BlockUtil.blockId(level.getBlockState(target)) + " at " + target.getX() + "," + target.getY() + "," + target.getZ());

        double eyeDist = Math.sqrt(player.getEyePosition().distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(target)));
        if (eyeDist > 4.4) {
            BlockPos stand = BlockUtil.findStandPos(level, target, true);
            if (stand == null) {
                return Result.FAIL;
            }
            Navigator.Status nav = brain.navigator().moveTo(stand, Navigator.Options.DIG, 1.2);
            if (nav == Navigator.Status.FAILED) {
                if (fixed) {
                    return Result.FAIL;
                }
                target = null;
                if (++attempts > 3) {
                    return Result.FAIL;
                }
            }
            return Result.RUNNING;
        }
        brain.navigator().stop();
        LookUtil.lookAtBlock(player, target);
        Mining.Tick t = Mining.tickMine(brain, target);
        return switch (t) {
            case BROKEN -> Result.SUCCESS;
            case GONE -> {
                target = null;
                yield fixed ? Result.SUCCESS : Result.RUNNING;
            }
            case UNBREAKABLE -> Result.FAIL;
            case WORKING -> Result.RUNNING;
        };
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
        brain.clearMineProgress();
        brain.player().level().destroyBlockProgress(brain.player().getId(), brain.player().blockPosition(), -1);
    }

    @Override
    public String name() {
        return "mine";
    }
}
