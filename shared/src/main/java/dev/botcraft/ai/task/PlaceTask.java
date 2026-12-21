package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Mining;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Places a block at a position the way a player would: walk next to it, aim at
 * the support block's face, and use the held item. Accepts a list of equivalent
 * items (e.g. any planks) so modded variants work too.
 */
public final class PlaceTask extends BaseTask {
    private final BlockPos target;
    private final List<Item> acceptable;
    private int standTries;

    public PlaceTask(BlockPos target, String itemId) {
        super(90, true);
        this.target = target.immutable();
        this.acceptable = List.of(Ids.item(itemId));
    }

    public PlaceTask(BlockPos target, List<Item> acceptable) {
        super(90, true);
        this.target = target.immutable();
        this.acceptable = acceptable;
    }

    public PlaceTask(BlockPos target, Item item) {
        super(90, true);
        this.target = target.immutable();
        this.acceptable = List.of(item);
    }

    public static boolean isDesired(ServerPlayer player, BlockPos pos, List<Item> acceptable) {
        BlockState state = player.level().getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        Item placed = state.getBlock().asItem();
        return acceptable.contains(placed);
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("placing " + target.getX() + "," + target.getY() + "," + target.getZ());

        if (isDesired(player, target, acceptable)) {
            return Result.SUCCESS;
        }
        BlockState existing = level.getBlockState(target);
        // clear soft obstruction (grass plants, snow layers, wrong block the blueprint wants gone)
        if (!existing.isAir() && !BlockUtil.isReplaceablePlant(level, target)) {
            double eyeDist0 = player.getEyePosition().distanceTo(Vec3.atCenterOf(target));
            if (eyeDist0 > 4.4) {
                BlockPos stand = BlockUtil.findStandPos(level, target, true);
                if (stand == null) return Result.FAIL;
                if (brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2) == Navigator.Status.FAILED) {
                    return Result.FAIL;
                }
                return Result.RUNNING;
            }
            Mining.Tick t = Mining.tickMine(brain, target);
            return t == Mining.Tick.BROKEN || t == Mining.Tick.GONE ? Result.RUNNING : (t == Mining.Tick.UNBREAKABLE ? Result.FAIL : Result.RUNNING);
        }

        // pick a stand position in reach
        double eyeDist = player.getEyePosition().distanceTo(Vec3.atCenterOf(target));
        if (eyeDist > 4.4) {
            List<BlockPos> stands = standCandidates(level, target);
            if (stands.isEmpty()) {
                return Result.FAIL;
            }
            BlockPos stand = stands.get(Math.min(standTries, stands.size() - 1));
            Navigator.Status nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            if (nav == Navigator.Status.FAILED) {
                standTries++;
                if (standTries >= stands.size()) {
                    return Result.FAIL;
                }
            }
            return Result.RUNNING;
        }
        brain.navigator().stop();

        // choose item
        int slot = -1;
        for (Item item : acceptable) {
            int s = InventoryUtil.findSlot(player, st -> st.is(item));
            if (s >= 0) {
                slot = s;
                break;
            }
        }
        if (slot < 0) {
            return Result.FAIL;
        }
        InventoryUtil.holdSlot(player, slot);
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !(held.getItem() instanceof BlockItem)) {
            return Result.FAIL;
        }

        // find a support face
        for (Direction dir : Direction.values()) {
            BlockPos support = target.relative(dir.getOpposite());
            BlockState supportState = level.getBlockState(support);
            if (supportState.isAir() || supportState.getCollisionShape(level, support).isEmpty()) {
                continue;
            }
            Vec3 hitPos = new Vec3(support.getX() + 0.5 + dir.getStepX() * 0.5,
                    support.getY() + 0.5 + dir.getStepY() * 0.5,
                    support.getZ() + 0.5 + dir.getStepZ() * 0.5);
            LookUtil.lookAt(player, hitPos);
            Platform.get().swingMainHand(player);
            BlockHitResult hit = new BlockHitResult(hitPos, dir, support, false);
            var result = player.gameMode.useItemOn(player, level, held, InteractionHand.MAIN_HAND, hit);
            if (result.consumesAction() && isDesired(player, target, acceptable)) {
                return Result.SUCCESS;
            }
            if (isDesired(player, target, acceptable)) {
                return Result.SUCCESS;
            }
        }
        // placed but with different orientation/block (e.g. slab states) still counts if solid & occupied
        if (!level.getBlockState(target).isAir() && level.getBlockState(target).isSolid()) {
            return Result.SUCCESS;
        }
        return Result.RUNNING;
    }

    private List<BlockPos> standCandidates(net.minecraft.world.level.Level level, BlockPos target) {
        List<BlockPos> out = new ArrayList<>();
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos c = target.relative(dir);
            if (BlockUtil.isStandable(level, c)) {
                out.add(c.immutable());
            }
        }
        BlockPos top = target.above();
        if (BlockUtil.isStandable(level, top)) {
            out.add(top.immutable());
        }
        // also spots one block further out (reach around corners)
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos c = target.relative(dir).relative(dir);
            if (BlockUtil.isStandable(level, c) && c.distSqr(target) <= 16) {
                out.add(c.immutable());
            }
        }
        // closest stand spots first (nav tries them in order on failure)
        out.sort(java.util.Comparator.comparingDouble(p -> p.distSqr(target)));
        return out;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "place";
    }
}
