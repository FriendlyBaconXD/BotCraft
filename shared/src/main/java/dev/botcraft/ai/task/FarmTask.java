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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Tends a rectangular farm plot (origin = north-west soil corner at surface level):
 * rows of soil at z = 0,2,4 (9 long), water channels in between. SETUP tills and
 * plants, HARVEST cuts mature crops and replants, TEND fills gaps.
 */
public final class FarmTask extends BaseTask {
    public enum Mode {SETUP, HARVEST, TEND}

    private final BlockPos origin;
    private final Mode mode;
    private final String seedItemId;
    private int cursor;
    private BlockPos miningTarget;

    public FarmTask(BlockPos origin, Mode mode, String seedItemId) {
        super(1800, true);
        this.origin = origin.immutable();
        this.mode = mode;
        this.seedItemId = seedItemId;
    }

    public static List<BlockPos> soilPositions(BlockPos origin) {
        List<BlockPos> out = new ArrayList<>();
        for (int x = 0; x <= 8; x++) {
            for (int z : new int[]{0, 2, 4}) {
                out.add(origin.offset(x, 0, z));
            }
        }
        return out;
    }

    public static List<BlockPos> channelPositions(BlockPos origin) {
        List<BlockPos> out = new ArrayList<>();
        for (int x = 0; x <= 8; x++) {
            for (int z : new int[]{1, 3}) {
                out.add(origin.offset(x, 0, z));
            }
        }
        return out;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        return switch (mode) {
            case SETUP -> tickSetup(brain);
            case HARVEST -> tickHarvest(brain);
            case TEND -> tickTend(brain);
        };
    }

    private Result tickSetup(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("setting up farm");
        List<BlockPos> soils = soilPositions(origin);
        // 1) water channels first: dig the trench block out, then pour water in
        for (BlockPos channel : channelPositions(origin)) {
            BlockState st = level.getBlockState(channel);
            if (!BlockUtil.isWater(level, channel)) {
                if (!st.getCollisionShape(level, channel).isEmpty() && !st.isAir()) {
                    double d = player.getEyePosition().distanceTo(Vec3.atCenterOf(channel));
                    if (d > 4.2) {
                        BlockPos stand = BlockUtil.findStandPos(level, channel, true);
                        if (stand != null) {
                            brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
                            return Result.RUNNING;
                        }
                    } else {
                        brain.navigator().stop();
                        Mining.tickMine(brain, channel);
                        return Result.RUNNING;
                    }
                } else if (interactWithHeld(brain, channel, "minecraft:water_bucket", Direction.UP)) {
                    return Result.RUNNING;
                }
                // if we have no bucket, channels can wait; keep going with tilling
                break;
            }
        }
        // 2) till + plant row by row
        while (cursor < soils.size()) {
            BlockPos soil = soils.get(cursor);
            BlockState st = level.getBlockState(soil);
            boolean tilled = st.getBlock() == Blocks.FARMLAND;
            boolean hasCrop = !st.isAir() && st.getBlock() != Blocks.FARMLAND && st.getBlock() != Blocks.DIRT && st.getBlock() != Blocks.GRASS_BLOCK;
            if (hasCrop) {
                cursor++;
                continue;
            }
            if (!tilled) {
                if (!isTillable(st)) {
                    cursor++;
                    continue;
                }
                if (tillBlock(brain, soil)) {
                    return Result.RUNNING;
                }
                cursor++;
                continue;
            }
            // tilled: plant if empty
            if (st.getBlock() == Blocks.FARMLAND && level.getBlockState(soil.above()).isAir()) {
                if (plantSeed(brain, soil)) {
                    return Result.RUNNING;
                }
            }
            cursor++;
        }
        return Result.SUCCESS;
    }

    private Result tickHarvest(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus("harvesting");
        // find next mature crop in the plot
        BlockPos mature = null;
        for (BlockPos soil : soilPositions(origin)) {
            BlockPos crop = soil.above();
            if (BlockUtil.isMatureCrop(level.getBlockState(crop))) {
                mature = crop;
                break;
            }
        }
        if (mature == null) {
            return Result.SUCCESS;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(mature));
        if (dist > 4.4) {
            miningTarget = mature.immutable();
            BlockPos stand = BlockUtil.findStandPos(level, mature, true);
            if (stand == null) return Result.FAIL;
            var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        brain.navigator().stop();
        Mining.Tick t = Mining.tickMine(brain, mature);
        if (t == Mining.Tick.BROKEN || t == Mining.Tick.GONE) {
            // replant on the farmland below if we carry seeds
            BlockPos soil = mature.below();
            if (level.getBlockState(soil).getBlock() == Blocks.FARMLAND) {
                plantSeed(brain, soil);
            }
            miningTarget = null;
            return Result.RUNNING;
        }
        return t == Mining.Tick.UNBREAKABLE ? Result.FAIL : Result.RUNNING;
    }

    private Result tickTend(BotBrain brain) {
        // tend = harvest anything ripe, otherwise fill empty farmland with seeds
        Result h = tickHarvest(brain);
        if (h != Result.SUCCESS) {
            return h;
        }
        ServerPlayer player = brain.player();
        var level = player.level();
        for (BlockPos soil : soilPositions(origin)) {
            BlockState st = level.getBlockState(soil);
            if (st.getBlock() == Blocks.FARMLAND && level.getBlockState(soil.above()).isAir()) {
                if (plantSeed(brain, soil)) {
                    return Result.RUNNING;
                }
            }
        }
        return Result.SUCCESS;
    }

    private boolean isTillable(BlockState state) {
        return state.getBlock() == Blocks.GRASS_BLOCK
                || state.getBlock() == Blocks.DIRT
                || state.getBlock() == Blocks.COARSE_DIRT
                || state.getBlock() == Blocks.ROOTED_DIRT;
    }

    /** Tills one block. Returns true if the bot is busy this tick (navigating/using). */
    private boolean tillBlock(BotBrain brain, BlockPos soil) {
        ServerPlayer player = brain.player();
        var level = player.level();
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(soil));
        if (dist > 3.4) {
            BlockPos stand = BlockUtil.findStandPos(level, soil, true);
            if (stand == null || stand.equals(soil)) {
                stand = soil.above().immutable();
            }
            brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return true;
        }
        brain.navigator().stop();
        int hoeSlot = InventoryUtil.findSlot(player, InventoryUtil::isHoe);
        if (hoeSlot < 0) {
            return false;
        }
        InventoryUtil.holdSlot(player, hoeSlot);
        ItemStack hoe = player.getMainHandItem();
        LookUtil.lookAtBlock(player, soil);
        Platform.get().swingMainHand(player);
        {
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(soil).add(0, 0.5, 0), Direction.UP, soil, false);
            hoe.getItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        }
        return true;
    }

    /** Plants the configured seed on farmland. Returns true if busy this tick. */
    private boolean plantSeed(BotBrain brain, BlockPos soil) {
        ServerPlayer player = brain.player();
        var level = player.level();
        Item seed = Ids.item(seedItemId);
        if (!InventoryUtil.hasItem(player, seed)) {
            return false;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(soil));
        if (dist > 3.4) {
            BlockPos stand = BlockUtil.findStandPos(level, soil, true);
            if (stand == null || stand.equals(soil)) {
                stand = soil.above().immutable();
            }
            brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return true;
        }
        brain.navigator().stop();
        InventoryUtil.holdItem(player, seed);
        LookUtil.lookAt(player, Vec3.atCenterOf(soil).add(0, 0.5, 0));
        Platform.get().swingMainHand(player);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(soil).add(0, 0.5, 0), Direction.UP, soil, false);
        player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        return true;
    }

    /** Right-clicks {@code pos} holding {@code itemId}; used for water buckets. Returns true if busy. */
    private boolean interactWithHeld(BotBrain brain, BlockPos pos, String itemId, Direction face) {
        ServerPlayer player = brain.player();
        var level = player.level();
        Item item = Ids.item(itemId);
        if (!InventoryUtil.hasItem(player, item)) {
            return false;
        }
        double dist = player.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        if (dist > 3.4) {
            BlockPos stand = BlockUtil.findStandPos(level, pos, true);
            if (stand == null) return false;
            brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return true;
        }
        brain.navigator().stop();
        InventoryUtil.holdItem(player, item);
        LookUtil.lookAtBlock(player, pos);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), face, pos, false);
        player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        return true;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
        brain.clearMineProgress();
    }

    @Override
    public String name() {
        return "farm-" + mode.name().toLowerCase();
    }
}
