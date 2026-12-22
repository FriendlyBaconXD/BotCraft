package dev.botcraft.ai.task;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Mining;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Digging workhorse for miners: sinks a staircase to the target depth, then
 * digs a 2-high horizontal tunnel, mining out ore/gems spotted in the walls
 * along the way. Length/depth come from the planner's stage goals.
 */
public final class StripMineTask extends BaseTask {
    private final int targetDepthY;
    private final int length;
    private final Direction direction;

    private BlockPos tunnelStart;
    private int minedForward;
    private BlockPos sideTarget;
    private boolean descending = true;
    private int startY = Integer.MIN_VALUE;

    public StripMineTask(int targetDepthY, int length, Direction direction) {
        super(3600, true);
        this.targetDepthY = targetDepthY;
        this.length = length;
        this.direction = direction;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("strip mining (depth " + player.blockPosition().getY() + ", tunnel " + minedForward + "/" + length + ")");

        if (tunnelStart == null) {
            tunnelStart = player.blockPosition().immutable();
        }

        // occasionally check walls for ores worth diverting for
        if (sideTarget == null && ticks % 40 == 0) {
            BlockPos feet = player.blockPosition();
            BlockPos ore = BlockUtil.findNearest(level, feet, 3, BlockUtil::isOre);
            if (ore != null && !ore.equals(feet) && !ore.equals(feet.above())) {
                sideTarget = ore.immutable();
            }
        }
        if (sideTarget != null) {
            double d = player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(sideTarget));
            if (d > 4.4) {
                var nav = brain.navigator().moveTo(sideTarget, Navigator.Options.DIG, 2.5);
                if (nav == Navigator.Status.FAILED) {
                    sideTarget = null;
                }
                return Result.RUNNING;
            }
            brain.navigator().stop();
            Mining.Tick t = Mining.tickMine(brain, sideTarget);
            if (t == Mining.Tick.BROKEN || t == Mining.Tick.GONE || t == Mining.Tick.UNBREAKABLE) {
                sideTarget = null;
            }
            return Result.RUNNING;
        }

        BlockPos feet = player.blockPosition();

        if (startY == Integer.MIN_VALUE) {
            startY = feet.getY();
        }
        // phase 1: descend a staircase (mine below-forward, step down) until deep enough.
        // Cap the descent per run: from a mountain spawn the absolute target could be
        // 150+ blocks down; tunnel at a shallower depth instead and deepen on later runs.
        int descendFloor = Math.max(targetDepthY + 2, startY - 34);
        if (descending && feet.getY() > descendFloor) {
            BlockPos belowFwd = feet.relative(direction).below();
            BlockPos fwdFeet = feet.relative(direction);
            BlockState belowState = level.getBlockState(belowFwd);
            if (!belowState.isAir() && !BlockUtil.isUnbreakable(level, belowFwd, belowState)) {
                if (player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(belowFwd)) <= 4.4) {
                    brain.navigator().stop();
                    Mining.tickMine(brain, belowFwd);
                    return Result.RUNNING;
                }
            }
            BlockState fwdState = level.getBlockState(fwdFeet);
            if (!fwdState.isAir() && !BlockUtil.isUnbreakable(level, fwdFeet, fwdState)) {
                if (player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(fwdFeet)) <= 4.4) {
                    brain.navigator().stop();
                    Mining.tickMine(brain, fwdFeet);
                    return Result.RUNNING;
                }
            }
            var nav = brain.navigator().moveTo(fwdFeet.below(), Navigator.Options.DIG, 0.9);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        descending = false;

        // phase 2: horizontal tunnel, 2 high
        BlockPos expected = tunnelStart.relative(direction, minedForward);
        // re-anchor tunnelStart Y to current depth once descending finishes
        if (minedForward == 0) {
            tunnelStart = feet.immutable();
            expected = feet;
        }
        BlockPos nextFeet = expected.relative(direction);
        if (minedForward >= length) {
            return Result.SUCCESS;
        }
        // mine feet/head of next cell if solid
        for (BlockPos cell : new BlockPos[]{nextFeet, nextFeet.above()}) {
            BlockState st = level.getBlockState(cell);
            if (!st.isAir() && !st.getCollisionShape(level, cell).isEmpty()
                    && !BlockUtil.isWater(level, cell)
                    && !BlockUtil.isUnbreakable(level, cell, st)) {
                if (player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(cell)) <= 4.4) {
                    brain.navigator().stop();
                    LookUtil.lookAtBlock(player, cell);
                    Mining.tickMine(brain, cell);
                    return Result.RUNNING;
                }
                break;
            }
        }
        var nav2 = brain.navigator().moveTo(nextFeet, Navigator.Options.DIG, 0.9);
        if (nav2 == Navigator.Status.ARRIVED) {
            minedForward++;
        } else if (nav2 == Navigator.Status.FAILED) {
            return Result.FAIL;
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
        return "strip-mine";
    }
}
