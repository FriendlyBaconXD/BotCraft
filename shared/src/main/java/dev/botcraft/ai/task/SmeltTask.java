package dev.botcraft.ai.task;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.List;

/**
 * Smelts items in a furnace the way a player would via its GUI slots: load
 * input + fuel through the block entity's container, wait for the vanilla
 * furnace tick to cook, then take the results. Uses (or finds) a placed
 * furnace; placing one is the caller's job (see Goals.ensureFurnace).
 */
public final class SmeltTask extends BaseTask {
    private final BlockPos furnacePos; // nullable: find nearest
    private final Item inputItem;
    private final int count;
    private boolean loaded;
    private AbstractFurnaceBlockEntity furnace;

    public SmeltTask(BlockPos furnacePos, String inputItemId, int count) {
        super(300, true);
        this.furnacePos = furnacePos;
        this.inputItem = Ids.item(inputItemId);
        this.count = count;
    }

    public SmeltTask(String inputItemId, int count) {
        this(null, inputItemId, count);
    }

    private static final List<String> FUEL_PREFERENCE = List.of(
            "minecraft:coal_block", "minecraft:coal", "minecraft:charcoal",
            "minecraft:lava_bucket", "minecraft:blaze_rod", "minecraft:dried_kelp_block");

    private ItemStack findFuel(ServerPlayer player) {
        var inv = player.getInventory();
        for (String id : FUEL_PREFERENCE) {
            int slot = InventoryUtil.findSlot(player, s -> s.is(Ids.item(id)));
            if (slot >= 0) {
                return inv.getItem(slot).copy();
            }
        }
        // any log, then any planks, then any taggable burnable by id heuristic
        int slot = InventoryUtil.findSlot(player, s -> s.is(Ids.itemTag("minecraft:logs")));
        if (slot >= 0) return inv.getItem(slot).copy();
        slot = InventoryUtil.findSlot(player, s -> s.is(Ids.itemTag("minecraft:planks")));
        if (slot >= 0) return inv.getItem(slot).copy();
        slot = InventoryUtil.findSlot(player, s -> {
            String id = Ids.idOf(s.getItem());
            return id.contains("coal") || id.contains("fuel") || id.endsWith("_log");
        });
        return slot >= 0 ? inv.getItem(slot).copy() : ItemStack.EMPTY;
    }

    private AbstractFurnaceBlockEntity locate(ServerPlayer player) {
        if (furnacePos != null) {
            BlockEntity be = player.level().getBlockEntity(furnacePos);
            return be instanceof AbstractFurnaceBlockEntity f ? f : null;
        }
        BlockPos found = BlockUtil.findNearest(player.level(), player.blockPosition(), 14,
                state -> state.getBlock() == Blocks.FURNACE || state.getBlock() instanceof net.minecraft.world.level.block.FurnaceBlock);
        if (found == null) {
            return null;
        }
        BlockEntity be = player.level().getBlockEntity(found);
        return be instanceof AbstractFurnaceBlockEntity f ? f : null;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        if (furnace == null) {
            furnace = locate(player);
            if (furnace == null) {
                return Result.FAIL;
            }
        }
        BlockPos pos = furnace.getBlockPos();
        brain.setStatus("smelting");
        double dist = player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(pos));
        if (dist > 4.2) {
            BlockPos stand = BlockUtil.findStandPos(level, pos, true);
            if (stand == null) return Result.FAIL;
            var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        brain.navigator().stop();
        LookUtil.lookAtBlock(player, pos);

        if (!loaded) {
            int haveInput = InventoryUtil.countItem(player, inputItem);
            if (haveInput <= 0) {
                return Result.FAIL;
            }
            int toLoad = Math.min(haveInput, furnace.getMaxStackSize());
            toLoad = Math.min(toLoad, 64);
            // slot 0 = input (merge with existing)
            ItemStack slot0 = furnace.getItem(0);
            int room = Math.min(64, furnace.getMaxStackSize()) - slot0.getCount();
            if (room > 0) {
                int take = Math.min(room, toLoad);
                InventoryUtil.consumeItem(player, inputItem, take);
                if (slot0.isEmpty()) {
                    furnace.setItem(0, new ItemStack(inputItem, take));
                } else {
                    slot0.grow(take);
                    furnace.setItem(0, slot0);
                }
            }
            // slot 1 = fuel
            if (furnace.getItem(1).isEmpty()) {
                ItemStack fuel = findFuel(player);
                if (!fuel.isEmpty()) {
                    int takeF = Math.min(64, fuel.getCount());
                    InventoryUtil.consumeItem(player, fuel.getItem(), takeF);
                    furnace.setItem(1, new ItemStack(fuel.getItem(), takeF));
                }
            }
            furnace.setChanged();
            loaded = true;
            return Result.RUNNING;
        }

        // cooking happens server-side in the furnace tick; just monitor slots
        ItemStack input = furnace.getItem(0);
        ItemStack result = furnace.getItem(2);
        boolean lit = level.getBlockState(pos).getValue(BlockStateProperties.LIT);
        if (!result.isEmpty()) {
            InventoryUtil.give(player, result.copy());
            furnace.setItem(2, ItemStack.EMPTY);
            furnace.setChanged();
        }
        if (input.isEmpty() && !lit) {
            return Result.SUCCESS;
        }
        if (ticks % 100 == 0 && input.isEmpty() && !lit) {
            return Result.SUCCESS;
        }
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "smelt";
    }
}
