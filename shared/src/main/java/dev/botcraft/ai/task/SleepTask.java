package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/** Goes to a bed and sleeps through the night like a player. */
public final class SleepTask extends BaseTask {
    private final BlockPos bedPos;
    private boolean sleeping;

    public SleepTask(BlockPos bedPos) {
        super(400, true);
        this.bedPos = bedPos;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        Level level = player.level();
        brain.setStatus("sleeping");
        if (level.dimension() != Level.OVERWORLD) {
            return Result.FAIL; // beds explode elsewhere; just wait it out (caller idles)
        }
        BlockPos bed = bedPos != null ? bedPos : BlockUtil.findNearest(level, player.blockPosition(), 32, BlockUtil::isBed);
        if (bed == null) {
            return Result.FAIL;
        }
        if (!sleeping) {
            double dist = player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(bed));
            if (dist > 3.2) {
                BlockPos stand = BlockUtil.findStandPos(level, bed, true);
                if (stand == null) {
                    return Result.FAIL;
                }
                var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.0);
                return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
            }
            brain.navigator().stop();
            if (Platform.get().trySleepInBed(player, bed)) {
                sleeping = true;
            } else {
                // daytime / monsters nearby / already occupied: wait a while then give up
                return ticks > 100 ? Result.FAIL : Result.RUNNING;
            }
        }
        if (Platform.get().isDaytime(level) || !player.isSleeping()) {
            if (player.isSleeping()) {
                player.stopSleeping();
            }
            return Result.SUCCESS;
        }
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
        if (brain.player().isSleeping()) {
            brain.player().stopSleeping();
        }
    }

    @Override
    public String name() {
        return "sleep";
    }
}
