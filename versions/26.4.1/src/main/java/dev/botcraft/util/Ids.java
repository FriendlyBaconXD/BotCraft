package dev.botcraft.util;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;

/** Registry lookups by string id (26.4.1: Identifier instead of ResourceLocation). */
public final class Ids {
    private Ids() {
    }

    public static Identifier rl(String id) {
        return Identifier.parse(id);
    }

    public static Item item(String id) {
        Item value = BuiltInRegistries.ITEM.getValue(rl(id));
        return value != null ? value : net.minecraft.world.item.Items.AIR;
    }

    public static Block block(String id) {
        Block value = BuiltInRegistries.BLOCK.getValue(rl(id));
        return value != null ? value : net.minecraft.world.level.block.Blocks.AIR;
    }

    public static Fluid fluid(String id) {
        Fluid value = BuiltInRegistries.FLUID.getValue(rl(id));
        return value != null ? value : net.minecraft.world.level.material.Fluids.EMPTY;
    }

    public static TagKey<Item> itemTag(String id) {
        return TagKey.create(Registries.ITEM, rl(id));
    }

    public static TagKey<Block> blockTag(String id) {
        return TagKey.create(Registries.BLOCK, rl(id));
    }

    public static String idOf(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    public static String idOf(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    public static ResourceKey<net.minecraft.world.level.Level> dimension(String id) {
        return ResourceKey.create(Registries.DIMENSION, rl(id));
    }

    public static String posToString(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    public static BlockPos posFromString(String s) {
        if (s == null) {
            return null;
        }
        String[] parts = s.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
