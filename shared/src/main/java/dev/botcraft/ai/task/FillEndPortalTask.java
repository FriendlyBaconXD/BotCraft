package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Explores a stronghold area around {@code centre}, looking for the end portal
 * room. When an empty portal frame block is found nearby, the bot inserts an
 * Eye of Ender. Succeeds once all 12 frames hold eyes (portal activates).
 */
public final class FillEndPortalTask extends BaseTask {
    private final BlockPos centre;
    private int wanderIndex;

    public FillEndPortalTask(BlockPos centre) {
        super(1800, true);
        this.centre = centre.immutable();
    }

    private List<BlockPos> findEmptyFrames(ServerPlayer player) {
        var level = player.level();
        BlockPos found = BlockUtil.findNearest(level, player.blockPosition(), 18, state ->
                state.getBlock() instanceof EndPortalFrameBlock
                        && !state.getValue(BlockStateProperties.EYE));
        return found == null ? List.of() : List.of(found);
    }

    private int filledFrames(ServerPlayer player) {
        var level = player.level();
        int count = 0;
        for (int x = -16; x <= 16; x += 2) {
            for (int y = -4; y <= 4; y += 2) {
                for (int z = -16; z <= 16; z += 2) {
                    BlockState st = level.getBlockState(centre.offset(x, y, z));
                    if (st.getBlock() instanceof EndPortalFrameBlock && st.getValue(BlockStateProperties.EYE)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("searching for the end portal");

        if (filledFrames(player) >= 12) {
            // remember where the portal is for future trips
            BlockPos frame = BlockUtil.findNearest(level, player.blockPosition(), 18,
                    s -> s.getBlock() instanceof EndPortalFrameBlock);
            if (frame != null) {
                dev.botcraft.world.WorldData.get().endPortalPos =
                        dev.botcraft.util.Ids.posToString(frame);
                dev.botcraft.world.WorldData.get().touch();
            }
            return Result.SUCCESS;
        }
        List<BlockPos> empty = findEmptyFrames(player);
        if (!empty.isEmpty()) {
            BlockPos frame = empty.get(0);
            if (!InventoryUtil.holdItem(player, Items.ENDER_EYE)) {
                return Result.FAIL;
            }
            double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(frame));
            if (dist > 4.2) {
                BlockPos stand = BlockUtil.findStandPos(level, frame, true);
                if (stand == null) {
                    return Result.FAIL;
                }
                var nav = brain.navigator().moveTo(stand, Navigator.Options.DIG, 1.2);
                return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
            }
            brain.navigator().stop();
            LookUtil.lookAtBlock(player, frame);
            Platform.get().swingMainHand(player);
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(frame).add(0, 0.5, 0), Direction.UP, frame, false);
            player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
            return Result.RUNNING;
        }

        // wander the stronghold neighbourhood in expanding rings
        wanderIndex++;
        double ang = wanderIndex * 2.4;
        int r = 8 + (wanderIndex % 5) * 7;
        BlockPos target = new BlockPos(
                centre.getX() + (int) (Math.cos(ang) * r),
                centre.getY(),
                centre.getZ() + (int) (Math.sin(ang) * r));
        BlockPos stand = BlockUtil.findStandPos(level, target, false);
        if (stand == null) {
            return Result.RUNNING;
        }
        brain.navigator().moveTo(stand, Navigator.Options.DIG, 2.0);
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "end-portal";
    }
}
