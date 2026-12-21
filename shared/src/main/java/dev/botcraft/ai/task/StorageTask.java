package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.BlockUtil;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.util.Ids;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.function.Predicate;

/**
 * Moves items between the bot's inventory and a world container (chest, or any
 * block entity implementing vanilla {@link Container} — which covers most
 * modded storage). The bot walks to the container first.
 */
public final class StorageTask extends BaseTask {
    public enum Mode {DEPOSIT_KEPT, WITHDRAW_ITEM, WITHDRAW_TAG}

    private final BlockPos containerPos;
    private final Mode mode;
    private final Item item;
    private final TagKey<Item> tag;
    private final int count;

    private StorageTask(BlockPos pos, Mode mode, Item item, TagKey<Item> tag, int count) {
        super(90, true);
        this.containerPos = pos.immutable();
        this.mode = mode;
        this.item = item;
        this.tag = tag;
        this.count = count;
    }

    public static StorageTask deposit(BlockPos pos) {
        return new StorageTask(pos, Mode.DEPOSIT_KEPT, null, null, 0);
    }

    public static StorageTask withdraw(BlockPos pos, String itemId, int count) {
        return new StorageTask(pos, Mode.WITHDRAW_ITEM, Ids.item(itemId), null, count);
    }

    public static StorageTask withdrawTag(BlockPos pos, TagKey<Item> tag, int count) {
        return new StorageTask(pos, Mode.WITHDRAW_TAG, null, tag, count);
    }

    /** Things a bot should never deposit (its working kit). */
    public static boolean isEssentialKeep(ItemStack stack) {
        return InventoryUtil.isWeapon(stack)
                || InventoryUtil.isPickaxe(stack)
                || InventoryUtil.isAxe(stack) || InventoryUtil.isHoe(stack) || InventoryUtil.isShovel(stack)
                || InventoryUtil.isBow(stack)
                || InventoryUtil.isArmor(stack)
                || stack.getItem() instanceof net.minecraft.world.item.ShieldItem
                || InventoryUtil.isFood(stack)
                || stack.is(dev.botcraft.util.Ids.itemTag("minecraft:beds"))
                || stack.is(net.minecraft.world.item.Items.TORCH)
                || stack.is(net.minecraft.world.item.Items.SHIELD);
    }

    public static boolean transferDeposit(ServerPlayer player, Container container) {
        boolean movedAny = false;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty() || isEssentialKeep(stack)) {
                continue;
            }
            ItemStack remaining = insertInto(container, stack.copy());
            if (remaining.getCount() < stack.getCount()) {
                movedAny = true;
            }
            inv.setItem(i, remaining);
        }
        return movedAny;
    }

    public static int transferWithdraw(ServerPlayer player, Container container, Predicate<ItemStack> pred, int wanted) {
        int taken = 0;
        for (int i = 0; i < container.getContainerSize() && taken < wanted; i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty() || !pred.test(stack)) {
                continue;
            }
            int take = Math.min(wanted - taken, stack.getCount());
            ItemStack moving = stack.copyWithCount(take);
            InventoryUtil.give(player, moving);
            stack.shrink(take);
            container.setItem(i, stack);
            taken += take;
        }
        return taken;
    }

    private static ItemStack insertInto(Container container, ItemStack stack) {
        ItemStack remaining = stack;
        for (int i = 0; i < container.getContainerSize() && !remaining.isEmpty(); i++) {
            ItemStack slot = container.getItem(i);
            if (slot.isEmpty()) {
                int put = Math.min(remaining.getCount(), Math.min(remaining.getMaxStackSize(), container.getMaxStackSize()));
                container.setItem(i, remaining.copyWithCount(put));
                remaining.shrink(put);
            } else if (ItemStack.isSameItemSameComponents(slot, remaining)) {
                int canAdd = Math.min(slot.getMaxStackSize(), container.getMaxStackSize()) - slot.getCount();
                if (canAdd > 0) {
                    int put = Math.min(canAdd, remaining.getCount());
                    slot.grow(put);
                    container.setItem(i, slot);
                    remaining.shrink(put);
                }
            }
        }
        return remaining;
    }

    private Container findContainer(ServerPlayer player) {
        BlockEntity be = player.level().getBlockEntity(containerPos);
        if (be instanceof Container c) {
            return c;
        }
        return null;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        var level = player.level();
        brain.setStatus(mode == Mode.DEPOSIT_KEPT ? "storing loot" : "fetching supplies");
        double dist = player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(containerPos));
        if (dist > 4.2) {
            BlockPos stand = BlockUtil.findStandPos(level, containerPos, true);
            if (stand == null) {
                return Result.FAIL;
            }
            var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        brain.navigator().stop();
        LookUtil.lookAtBlock(player, containerPos);
        Container container = findContainer(player);
        if (container == null) {
            return Result.FAIL;
        }
        WorldData.get().rememberStorage(Platform.get().dimensionIdString(level), containerPos);

        boolean ok;
        switch (mode) {
            case DEPOSIT_KEPT -> ok = transferDeposit(player, container);
            case WITHDRAW_ITEM -> ok = transferWithdraw(player, container, s -> s.is(item), count) > 0;
            case WITHDRAW_TAG -> ok = transferWithdraw(player, container, s -> s.is(tag), count) > 0;
            default -> ok = false;
        }
        if (container instanceof BlockEntity be) {
            be.setChanged();
        }
        return ok ? Result.SUCCESS : Result.FAIL;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "storage";
    }
}
