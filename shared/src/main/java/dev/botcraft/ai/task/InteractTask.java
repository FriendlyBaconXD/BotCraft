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
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.function.Supplier;

/**
 * Right-clicks a block with a held item (or empty hand): lighting portals with
 * flint &amp; steel, feeding a Create millstone, opening doors, etc.
 */
public final class InteractTask extends BaseTask {
    private final BlockPos target;
    private final Item heldItem; // nullable = empty hand preferred
    private final Direction face;
    private final Supplier<Boolean> doneChecker;
    private boolean used;

    public InteractTask(BlockPos target, String heldItemId, Direction face) {
        this(target, heldItemId == null ? null : Ids.item(heldItemId), face, null);
    }

    public InteractTask(BlockPos target, String heldItemId, Direction face, Supplier<Boolean> doneChecker) {
        this(target, heldItemId == null ? null : Ids.item(heldItemId), face, doneChecker);
    }

    public InteractTask(BlockPos target, Item heldItem, Direction face, Supplier<Boolean> doneChecker) {
        super(60, true);
        this.target = target.immutable();
        this.heldItem = heldItem;
        this.face = face;
        this.doneChecker = doneChecker;
    }

    /** Opens a door/fence-gate if it is closed and in reach. Used by the navigator. */
    public static boolean openDoorIfClosed(BotBrain brain, BlockPos pos) {
        ServerPlayer player = brain.player();
        BlockState state = player.level().getBlockState(pos);
        if (!BlockUtil.isDoor(state) && !BlockUtil.isFenceGate(state)) {
            return false;
        }
        boolean open = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN);
        if (open) {
            return false;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        if (dist > 4.4) {
            return false;
        }
        // empty hand click
        int emptySlot = InventoryUtil.findSlot(player, s -> s.isEmpty());
        if (emptySlot >= 0) {
            InventoryUtil.holdSlot(player, emptySlot);
        }
        LookUtil.lookAtBlock(player, pos);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        player.gameMode.useItemOn(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        return true;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("using " + target.getX() + "," + target.getY() + "," + target.getZ());
        if (doneChecker != null && Boolean.TRUE.equals(doneChecker.get())) {
            return Result.SUCCESS;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(target));
        if (dist > 4.4) {
            BlockPos stand = BlockUtil.findStandPos(level, target, true);
            if (stand == null) {
                return Result.FAIL;
            }
            var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        brain.navigator().stop();
        if (heldItem != null) {
            if (!InventoryUtil.holdItem(player, heldItem)) {
                return Result.FAIL;
            }
        }
        LookUtil.lookAtBlock(player, target);
        Platform.get().swingMainHand(player);
        BlockHitResult hit = new BlockHitResult(new Vec3(target.getX() + 0.5 + face.getStepX() * 0.5,
                target.getY() + 0.5 + face.getStepY() * 0.5,
                target.getZ() + 0.5 + face.getStepZ() * 0.5), face, target, false);
        var result = player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        used = true;
        if (doneChecker != null) {
            return Boolean.TRUE.equals(doneChecker.get()) ? Result.SUCCESS : Result.RUNNING;
        }
        return result.consumesAction() ? Result.SUCCESS : (used ? Result.FAIL : Result.RUNNING);
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "interact";
    }
}
