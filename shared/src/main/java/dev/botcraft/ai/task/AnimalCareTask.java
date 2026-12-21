package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Tends penned animals: finds the nearest breedable animal, holds its food
 * item and feeds it (right-click), which puts it in love mode / grows babies —
 * exactly what a player does with wheat, carrots, seeds, etc.
 */
public final class AnimalCareTask extends BaseTask {
    private final BlockPos around;

    public AnimalCareTask(BlockPos around) {
        super(120, true);
        this.around = around;
    }

    /** entity type id -> breeding food item id (type ids survive entity class moves between versions). */
    public static final Map<String, String> FOODS = Map.of(
            "minecraft:cow", "minecraft:wheat",
            "minecraft:sheep", "minecraft:wheat",
            "minecraft:pig", "minecraft:carrot",
            "minecraft:chicken", "minecraft:wheat_seeds",
            "minecraft:goat", "minecraft:wheat",
            "minecraft:rabbit", "minecraft:carrot",
            "minecraft:fox", "minecraft:sweet_berries"
    );

    private Animal nearestBreedable(ServerPlayer player) {
        AABB box = player.getBoundingBox().expandTowards(20, 8, 20);
        List<Animal> animals = player.level().getEntitiesOfClass(Animal.class, box, a -> a.isAlive());
        return animals.stream()
                .filter(a -> !a.isBaby())
                .min(Comparator.comparingDouble(a -> a.distanceToSqr(player)))
                .orElse(null);
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        brain.setStatus("tending animals");
        Animal animal = nearestBreedable(player);
        if (animal == null) {
            return Result.SUCCESS;
        }
        String typeId = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).toString();
        String foodId = FOODS.get(typeId);
        if (foodId == null) {
            return Result.FAIL;
        }
        var foodItem = dev.botcraft.util.Ids.item(foodId);
        if (InventoryUtil.countItem(player, foodItem) <= 0) {
            return Result.FAIL;
        }
        double dist = Math.sqrt(player.distanceToSqr(animal));
        if (dist > 3.0) {
            var nav = brain.navigator().moveTo(animal.blockPosition(), Navigator.Options.WALK, 2.0);
            return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
        }
        brain.navigator().stop();
        InventoryUtil.holdItem(player, foodItem);
        LookUtil.lookAtEntity(player, animal);
        Platform.get().swingMainHand(player);
        player.getMainHandItem().interactLivingEntity(player, animal, InteractionHand.MAIN_HAND);
        return ticks > 40 ? Result.SUCCESS : Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "animals";
    }
}
