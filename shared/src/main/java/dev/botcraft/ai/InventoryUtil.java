package dev.botcraft.ai;

import dev.botcraft.util.Ids;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.state.BlockState;

import java.util.function.Predicate;

/**
 * Inventory helpers shared by every task. Classification is deliberately
 * structural (item class / data component / tag) rather than a hard-coded
 * item list, so tools, armour and food from other mods are recognised too:
 * modded pickaxes extend the vanilla classes, modded food carries the
 * vanilla food component, modded ores match vanilla mining tags, etc.
 */
public final class InventoryUtil {
    private InventoryUtil() {
    }

    public static Inventory inv(ServerPlayer player) {
        return player.getInventory();
    }

    public static int countItem(ServerPlayer player, Item item) {
        int total = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static int countTag(ServerPlayer player, TagKey<Item> tag) {
        int total = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.is(tag)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static int countMatching(ServerPlayer player, Predicate<ItemStack> pred) {
        int total = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && pred.test(stack)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static boolean hasItem(ServerPlayer player, Item item) {
        return countItem(player, item) > 0;
    }

    public static boolean hasTag(ServerPlayer player, TagKey<Item> tag) {
        return countTag(player, tag) > 0;
    }

    public static boolean hasId(ServerPlayer player, String id) {
        return hasItem(player, Ids.item(id));
    }

    public static int freeSlots(ServerPlayer player) {
        int free = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) {
                free++;
            }
        }
        return free;
    }

    /** Removes up to {@code count} of {@code item}; returns how many were removed. */
    public static int consumeItem(ServerPlayer player, Item item, int count) {
        return consumeMatching(player, s -> s.is(item), count);
    }

    public static int consumeTag(ServerPlayer player, TagKey<Item> tag, int count) {
        return consumeMatching(player, s -> s.is(tag), count);
    }

    public static int consumeId(ServerPlayer player, String id, int count) {
        return consumeItem(player, Ids.item(id), count);
    }

    public static int consumeMatching(ServerPlayer player, Predicate<ItemStack> pred, int count) {
        int remaining = count;
        int removed = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty() || !pred.test(stack)) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            stack.shrink(take);
            removed += take;
            remaining -= take;
        }
        return removed;
    }

    /** Adds a stack to the inventory, dropping the remainder at the player's feet. */
    public static void give(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        boolean added = inv(player).add(stack.copy());
        if (!added || !stack.isEmpty()) {
            // inventory.add returns false when nothing fit; leftovers stay in the passed stack
            if (added && stack.isEmpty()) {
                return;
            }
            var entity = new net.minecraft.world.entity.item.ItemEntity(
                    player.level(), player.getX(), player.getY() + 0.5, player.getZ(), stack.copy());
            player.level().addFreshEntity(entity);
        }
    }

    public static void giveItem(ServerPlayer player, Item item, int count) {
        give(player, new ItemStack(item, count));
    }

    /** Finds the first slot (main storage + hotbar) whose stack matches, or -1. */
    public static int findSlot(ServerPlayer player, Predicate<ItemStack> pred) {
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && pred.test(stack)) {
                return i;
            }
        }
        return -1;
    }

    /** Moves the given inventory slot into the selected hotbar slot and selects it. */
    public static boolean holdSlot(ServerPlayer player, int slot) {
        if (slot < 0) {
            return false;
        }
        Inventory inv = inv(player);
        if (slot >= 9) {
            int target = dev.botcraft.platform.Platform.get().selectedSlot(inv);
            ItemStack tmp = inv.getItem(target);
            inv.setItem(target, inv.getItem(slot));
            inv.setItem(slot, tmp);
            slot = target;
        }
        dev.botcraft.platform.Platform.get().selectSlot(inv, slot);
        return true;
    }

    public static boolean holdItem(ServerPlayer player, Item item) {
        return holdSlot(player, findSlot(player, s -> s.is(item)));
    }

    public static boolean holdMatching(ServerPlayer player, Predicate<ItemStack> pred) {
        return holdSlot(player, findSlot(player, pred));
    }

    // ---------- tools / weapons / gear selection ----------

    /** Heuristic power score so better-tier (incl. modded) gear wins over worse. */
    public static float toolScore(ItemStack stack) {
        if (stack.isEmpty()) {
            return -1f;
        }
        Item item = stack.getItem();
        float score = 0f;
        // tag-based class bonus (works for vanilla + modded tools on every version; 26.x dropped tool classes)
        if (isWeapon(stack)) score += 9f;
        else if (isAxe(stack)) score += 7f;
        else if (isPickaxe(stack)) score += 5f;
        String id = Ids.idOf(item);
        if (id.contains("netherite")) score += 30f;
        else if (id.contains("diamond")) score += 24f;
        else if (id.contains("emerald") || id.contains("obsidian")) score += 20f;
        else if (id.contains("iron") || id.contains("steel")) score += 14f;
        else if (id.contains("gold")) score += 10f;
        else if (id.contains("copper") || id.contains("zinc") || id.contains("brass")) score += 8f;
        else if (id.contains("stone")) score += 4f;
        else if (id.contains("wooden") || id.contains("wood")) score += 1f;
        return score;
    }

    public static boolean isWeapon(ItemStack stack) {
        return !stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.SWORDS);
    }

    public static boolean isPickaxe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.PICKAXES);
    }

    public static boolean isAxe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.AXES);
    }

    public static boolean isHoe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.HOES);
    }

    public static boolean isShovel(ItemStack stack) {
        return !stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.SHOVELS);
    }

    public static boolean isBow(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.getItem() instanceof BowItem) return true;
        String id = Ids.idOf(stack.getItem());
        return id.endsWith("_bow") || id.endsWith(":bow");
    }

    public static boolean isArmor(ItemStack stack) {
        return armorSlotOf(stack) != null;
    }

    /** Equipment slot an armour stack belongs to, by tag (version-independent). */
    public static EquipmentSlot armorSlotOf(ItemStack stack) {
        if (stack.isEmpty()) return null;
        if (stack.is(net.minecraft.tags.ItemTags.HEAD_ARMOR)) return EquipmentSlot.HEAD;
        if (stack.is(net.minecraft.tags.ItemTags.CHEST_ARMOR)) return EquipmentSlot.CHEST;
        if (stack.is(net.minecraft.tags.ItemTags.LEG_ARMOR)) return EquipmentSlot.LEGS;
        if (stack.is(net.minecraft.tags.ItemTags.FOOT_ARMOR)) return EquipmentSlot.FEET;
        return null;
    }

    /** Holds the best tool for a block state in the main hand. Returns true if something usable is held. */
    public static boolean equipBestToolFor(ServerPlayer player, BlockState state) {
        int bestSlot = findSlot(player, s -> true);
        float bestScore = -1f;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            float speed = stack.getDestroySpeed(state);
            if (speed <= 0) {
                speed = 1f;
            }
            boolean correct = stack.isCorrectToolForDrops(state);
            float score = speed * (correct ? 4f : 1f) + toolScore(stack) * 0.05f;
            // never prefer a random block/item over a real tool class
            if (correct && (isPickaxe(stack) || isAxe(stack) || isShovel(stack) || isHoe(stack))) {
                score += 100f;
            }
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot >= 0 && holdSlot(player, bestSlot);
    }

    public static boolean equipBestWeapon(ServerPlayer player) {
        int bestSlot = -1;
        float bestScore = -1f;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!isWeapon(stack)) {
                continue;
            }
            float score = toolScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        if (bestSlot < 0) {
            // fallback: best axe as a melee weapon
            float axeScore = -1f;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (isAxe(stack)) {
                    float s = toolScore(stack);
                    if (s > axeScore) {
                        axeScore = s;
                        bestSlot = i;
                    }
                }
            }
        }
        return bestSlot >= 0 && holdSlot(player, bestSlot);
    }

    /** Equips the best armour piece found for each slot. */
    public static void equipBestArmor(ServerPlayer player) {
        Inventory inv = inv(player);
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack current = player.getItemBySlot(slot);
            int bestSlot = -1;
            float bestScore = scoreArmor(current);
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (armorSlotOf(stack) != slot) {
                    continue;
                }
                float score = scoreArmor(stack);
                if (score > bestScore) {
                    bestScore = score;
                    bestSlot = i;
                }
            }
            if (bestSlot >= 0) {
                ItemStack best = inv.getItem(bestSlot);
                inv.setItem(bestSlot, current.copy());
                player.setItemSlot(slot, best.copy());
            }
        }
    }

    private static float scoreArmor(ItemStack stack) {
        if (!isArmor(stack)) {
            return -1f;
        }
        // material tier dominates armour value; chestplate > leggings > helmet/boots within a tier
        float base = toolScore(stack);
        EquipmentSlot slot = armorSlotOf(stack);
        if (slot == EquipmentSlot.CHEST) base += 6f;
        else if (slot == EquipmentSlot.LEGS) base += 4f;
        else if (slot == EquipmentSlot.HEAD) base += 3f;
        return base;
    }

    /** Puts a shield in the offhand if one is carried and the offhand is free/empty-ish. */
    public static void equipShieldIfAvailable(ServerPlayer player) {
        int slot = findSlot(player, s -> s.getItem() instanceof ShieldItem);
        if (slot < 0) {
            return;
        }
        ItemStack off = player.getOffhandItem();
        if (!off.isEmpty() && !(off.getItem() instanceof ShieldItem)) {
            return;
        }
        ItemStack shield = inv(player).getItem(slot).copy();
        inv(player).setItem(slot, off.copy());
        player.setItemSlot(EquipmentSlot.OFFHAND, shield);
    }

    // ---------- food ----------

    public static boolean isFood(ItemStack stack) {
        return !stack.isEmpty() && stack.has(DataComponents.FOOD);
    }

    public static float foodScore(ItemStack stack) {
        var food = stack.get(DataComponents.FOOD);
        if (food == null) {
            return -1f;
        }
        String id = Ids.idOf(stack.getItem());
        if (id.contains("puffer") || id.contains("poison") || id.contains("raw")) {
            return -0.5f; // only in desperation
        }
        float score = food.nutrition() * 2f + food.saturation();
        if (id.contains("golden") || id.contains("enchanted")) {
            score += 20f;
        }
        if (id.contains("rotten") || id.contains("spider") || id.contains("eye")) {
            score -= 3f;
        }
        return score;
    }

    /** Eats the best food in the inventory. Returns true if something was eaten. */
    public static boolean eatBestFood(ServerPlayer player) {
        int bestSlot = -1;
        float bestScore = -1f;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!isFood(stack)) {
                continue;
            }
            float score = foodScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        if (bestSlot < 0) {
            return false;
        }
        holdSlot(player, bestSlot);
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) {
            return false;
        }
        stack.finishUsingItem(player.level(), player);
        return true;
    }

    public static boolean hasFood(ServerPlayer player) {
        return findSlot(player, InventoryUtil::isFood) >= 0;
    }

    /** Total nutrition+flood value of all food carried (rough "how fed am I" gauge). */
    public static int totalFoodValue(ServerPlayer player) {
        int total = 0;
        Inventory inv = inv(player);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (isFood(stack)) {
                var food = stack.get(DataComponents.FOOD);
                if (food != null) {
                    total += (food.nutrition() + 1) * stack.getCount();
                }
            }
        }
        return total;
    }
}
