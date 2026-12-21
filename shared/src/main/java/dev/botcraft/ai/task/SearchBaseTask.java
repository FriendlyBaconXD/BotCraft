package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.util.Ids;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Searches for a flat, dry building site near world spawn (or near the bot):
 * an 11x11 area with height variance &lt;= 2, solid ground, no water/lava.
 * On success it records base + farm positions in the world state.
 */
public final class SearchBaseTask extends BaseTask {
    private int angleStep;
    private int radiusStep = 24;

    public SearchBaseTask() {
        super(600, true);
    }

    private boolean isFlat(ServerPlayer player, int cx, int cz) {
        var level = player.level();
        int y0 = BlockUtil.groundY(level, cx, cz);
        if (y0 <= 1) {
            return false;
        }
        for (int dx = -5; dx <= 5; dx += 2) {
            for (int dz = -5; dz <= 5; dz += 2) {
                int x = cx + dx;
                int z = cz + dz;
                if (!level.hasChunkAt(x, z)) {
                    return false;
                }
                int gy = BlockUtil.groundY(level, x, z);
                if (Math.abs(gy - y0) > 2) {
                    return false;
                }
                int surfY = gy - 1;
                BlockState surf = level.getBlockState(new BlockPos(x, surfY, z));
                BlockState above = level.getBlockState(new BlockPos(x, surfY + 1, z));
                if (surf.getBlock() == Blocks.WATER || surf.getBlock() == Blocks.LAVA
                        || above.getBlock() == Blocks.WATER || above.getBlock() == Blocks.LAVA
                        || surf.is(net.minecraft.tags.BlockTags.LEAVES) || surf.getBlock() == Blocks.SNOW) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var overworld = player.level().getServer().overworld();
        BlockPos spawn = Platform.get().sharedSpawnPos(overworld);

        brain.setStatus("searching for a base site");
        // probe candidates in a spiral; walk toward promising areas between probes
        for (int attempt = 0; attempt < 40; attempt++) {
            angleStep++;
            if (angleStep % 8 == 0) {
                radiusStep = Math.min(220, radiusStep + 16);
            }
            double ang = angleStep * 2.39996; // golden angle spiral
            int cx = spawn.getX() + (int) (Math.cos(ang) * radiusStep);
            int cz = spawn.getZ() + (int) (Math.sin(ang) * radiusStep);
            if (!overworld.hasChunkAt(cx, cz)) {
                continue;
            }
            if (isFlat(player, cx, cz)) {
                int gy = BlockUtil.groundY(overworld, cx, cz) - 1;
                BlockPos base = new BlockPos(cx, gy, cz);
                WorldData data = WorldData.get();
                data.basePos = Ids.posToString(base);
                // farm plot: 10 blocks east of the house, same ground level band
                data.farmPos = Ids.posToString(base.offset(9, 0, -2));
                data.touch();
                brain.logDebug("base site chosen at " + base);
                return Result.SUCCESS;
            }
            if (attempt == 0) {
                // head toward the probe area so chunks load around the bot
                BlockPos probe = new BlockPos(cx, BlockUtil.groundY(overworld, cx, cz), cz);
                brain.navigator().moveTo(probe, Navigator.Options.WALK, 8.0);
                return Result.RUNNING;
            }
        }
        return Result.FAIL;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "find-base";
    }
}
