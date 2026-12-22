package dev.botcraft.ai.task;

import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.platform.Platform;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.util.List;

/**
 * Crafts until the inventory holds {@code wanted} of {@code countingTag},
 * trying every alternative result item (e.g. any colour of bed, any planks).
 * This is how tag-based goals ("any planks", "a bed") work across variants
 * and modded items.
 */
public final class CraftAnyTask extends BaseTask {
    private final List<Item> alternatives;
    private final TagKey<Item> countingTag;
    private final int wanted;
    private Item preferred;

    public CraftAnyTask(List<Item> alternatives, TagKey<Item> countingTag, int wanted) {
        super(60, true);
        this.alternatives = alternatives;
        this.countingTag = countingTag;
        this.wanted = wanted;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        brain.navigator().stop();
        int have = InventoryUtil.countTag(brain.player(), countingTag);
        brain.setStatus("crafting (" + have + "/" + wanted + ")");
        if (have >= wanted) {
            return Result.SUCCESS;
        }
        int crafted = 0;
        // Try the last successful alternative first, and stop at the first one that
        // crafts anything: rescanning every alternative (2100+ recipes each) per tick
        // would spam the recipe manager for no benefit.
        java.util.List<Item> ordered = new java.util.ArrayList<>();
        if (preferred != null) ordered.add(preferred);
        for (Item item : alternatives) {
            if (item != preferred) ordered.add(item);
        }
        for (Item item : ordered) {
            int made = Platform.get().craftItem(brain.player(), item, wanted - have);
            crafted += made;
            if (made > 0) {
                preferred = item;
                break;
            }
            if (InventoryUtil.countTag(brain.player(), countingTag) >= wanted) {
                preferred = item;
                break;
            }
        }
        return InventoryUtil.countTag(brain.player(), countingTag) >= wanted
                ? Result.SUCCESS
                : (crafted > 0 ? Result.RUNNING : Result.FAIL);
    }

    @Override
    public String name() {
        return "craft";
    }
}
