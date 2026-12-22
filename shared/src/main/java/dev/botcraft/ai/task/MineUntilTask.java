package dev.botcraft.ai.task;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.Mining;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.function.Supplier;

/**
 * Mines matching blocks one after another (re-finding the next each time)
 * until {@code done} reports the goal met or no more blocks are found nearby.
 */
public final class MineUntilTask extends BaseTask {
    private final Supplier<BlockPos> finder;
    private final Supplier<Boolean> done;
    private final int maxBlocks;
    private BlockPos target;
    private int mined;
    private int failedFinds;
    private final java.util.Map<BlockPos, Integer> blacklist = new java.util.HashMap<>();
    private net.minecraft.world.entity.item.ItemEntity collectTarget;

    public MineUntilTask(Supplier<BlockPos> finder, Supplier<Boolean> done, int maxBlocks) {
        super(900, true);
        this.finder = finder;
        this.done = done;
        this.maxBlocks = maxBlocks;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("gathering (x" + mined + ")");
        if (Boolean.TRUE.equals(done.get())) {
            return Result.SUCCESS;
        }
        if (mined >= maxBlocks) {
            return Result.SUCCESS;
        }
        // collect drops from the last block before hunting the next one
        if (collectTarget != null) {
            if (!collectTarget.isAlive() || collectTarget.getItem().isEmpty()) {
                collectTarget = null;
            } else {
                var nav = brain.navigator().moveTo(collectTarget.blockPosition(), Navigator.Options.WALK, 0.7);
                if (nav == Navigator.Status.FAILED) {
                    collectTarget = null;
                } else {
                    return Result.RUNNING;
                }
            }
        }
        if (target == null || level.getBlockState(target).isAir()) {
            target = finder.get();
            if (target != null && blacklist.getOrDefault(target, -1000) > player.tickCount - 400) {
                // recently unreachable (e.g. canopy log): skip it for a while and look elsewhere
                target = null;
                if (++failedFinds >= 3) {
                    return Boolean.TRUE.equals(done.get()) ? Result.SUCCESS : Result.FAIL;
                }
                BlockPos nearby2 = player.blockPosition().offset(
                        (int) (Math.random() * 17) - 8, 0, (int) (Math.random() * 17) - 8);
                brain.navigator().moveTo(nearby2, Navigator.Options.WALK, 2.0);
                return Result.RUNNING;
            }
            if (target == null) {
                if (++failedFinds >= 3) {
                    return Boolean.TRUE.equals(done.get()) ? Result.SUCCESS : Result.FAIL;
                }
                // wander a little and look again
                BlockPos nearby = player.blockPosition().offset(
                        (int) (Math.random() * 17) - 8, 0, (int) (Math.random() * 17) - 8);
                brain.navigator().moveTo(nearby, Navigator.Options.WALK, 2.0);
                return Result.RUNNING;
            }
            failedFinds = 0;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(target));
        if (dist > 4.4) {
            BlockPos stand = BlockUtil.findStandPos(level, target, true);
            if (stand == null) {
                blacklist.put(target.immutable(), player.tickCount);
                target = null;
                return Result.RUNNING;
            }
            var nav = brain.navigator().moveTo(stand, Navigator.Options.DIG, 1.2);
            if (nav == Navigator.Status.FAILED) {
                blacklist.put(target.immutable(), player.tickCount);
                target = null;
            }
            return Result.RUNNING;
        }
        brain.navigator().stop();
        Mining.Tick t = Mining.tickMine(brain, target);
        if (t == Mining.Tick.BROKEN || t == Mining.Tick.GONE) {
            mined++;
            // walk over the drops before hunting the next block
            collectTarget = CollectTask.nearestItem(player, 7);
            target = null;
            return Result.RUNNING;
        }
        if (t == Mining.Tick.UNBREAKABLE) {
            target = null;
        }
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
        brain.clearMineProgress();
    }

    @Override
    public String name() {
        return "gather";
    }
}
