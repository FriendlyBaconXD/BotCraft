package dev.botcraft.modcompat;

import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.task.CollectTask;
import dev.botcraft.ai.task.InteractTask;
import dev.botcraft.ai.task.SequenceTask;
import dev.botcraft.ai.task.StorageTask;
import dev.botcraft.ai.task.Task;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.platform.Platform;
import dev.botcraft.util.Ids;
import dev.botcraft.world.Blueprint;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;

import java.util.List;

/**
 * Create integration. When Create is present, the builder extends the base
 * with a water-powered workshop on the east side of the house:
 * a trench with a water wheel, shafts and cogwheels running to a mechanical
 * press and a millstone. Farmers then use the millstone (feed it wheat with a
 * right-click, collect flour) whenever the periodic task fires. Everything is
 * placed/crafted through the generic registry-id + recipe systems, so no
 * compile-time dependency on Create is needed.
 */
public final class CreateAdapter implements ModAdapter {

    @Override
    public String modId() {
        return "create";
    }

    @Override
    public boolean available() {
        return Platform.get().isModLoaded("create");
    }

    private static Item createItem(String path) {
        return Ids.item("create:" + path);
    }

    @Override
    public void enhanceHouseBlueprint(List<Blueprint.Placement> plan, BlockPos origin) {
        if (!available()) {
            return;
        }
        // east-side power corner (offsets relative to house origin)
        // water wheel sits in a channel at x=7, shafts run west into the house wall
        plan.add(new Blueprint.Placement(new BlockPos(7, 1, -3), List.of(createItem("water_wheel"))));
        plan.add(new Blueprint.Placement(new BlockPos(7, 2, -3), List.of(createItem("water_wheel"))));
        plan.add(new Blueprint.Placement(new BlockPos(6, 2, -3), List.of(createItem("shaft"))));
        plan.add(new Blueprint.Placement(new BlockPos(5, 2, -3), List.of(createItem("shaft"))));
        plan.add(new Blueprint.Placement(new BlockPos(5, 2, -2), List.of(createItem("cogwheel"))));
        plan.add(new Blueprint.Placement(new BlockPos(5, 1, -2), List.of(createItem("mechanical_press"))));
        plan.add(new Blueprint.Placement(new BlockPos(6, 1, -2), List.of(createItem("millstone"))));
        plan.add(new Blueprint.Placement(new BlockPos(6, 1, -1), List.of(createItem("depot"))));
        // stone basin rim around the channel (cosmetic, keeps water in)
        List<Item> stone = List.of(Ids.item("minecraft:stone_bricks"), Ids.item("minecraft:cobblestone"));
        plan.add(new Blueprint.Placement(new BlockPos(8, 1, -4), stone));
        plan.add(new Blueprint.Placement(new BlockPos(8, 1, -2), stone));
        plan.add(new Blueprint.Placement(new BlockPos(7, 1, -4), stone));
        plan.add(new Blueprint.Placement(new BlockPos(7, 1, -2), stone));
    }

    /** Task sequence to craft the Create power-train pieces (best-effort, skips failures). */
    public Task powerTrainTask(BotBrain brain) {
        return new SequenceTask(List.of(
                new dev.botcraft.ai.task.CraftTask(createItem("andesite_alloy"), 4),
                new dev.botcraft.ai.task.CraftTask(createItem("shaft"), 4),
                new dev.botcraft.ai.task.CraftTask(createItem("cogwheel"), 2),
                new dev.botcraft.ai.task.CraftTask(createItem("large_cogwheel"), 1),
                new dev.botcraft.ai.task.CraftTask(createItem("water_wheel"), 2),
                new dev.botcraft.ai.task.CraftTask(createItem("mechanical_press"), 1),
                new dev.botcraft.ai.task.CraftTask(createItem("millstone"), 1),
                new dev.botcraft.ai.task.CraftTask(createItem("depot"), 1)
        ), false);
    }

    @Override
    public Task periodicTask(BotBrain brain) {
        WorldData data = WorldData.get();
        if (!data.createPowerBuilt || data.farmPos() == null) {
            return null;
        }
        // millstone sits east of the house; feed it wheat when we carry some
        if (InventoryUtil.countItem(brain.player(), Ids.item("minecraft:wheat")) <= 0) {
            return null;
        }
        BlockPos base = data.basePos();
        if (base == null) {
            return null;
        }
        BlockPos millstone = base.offset(6, 1, -2);
        return new SequenceTask(List.of(
                new InteractTask(millstone, "minecraft:wheat", Direction.UP, null),
                new dev.botcraft.ai.task.CollectTask(6)
        ), false);
    }

    // referenced to keep imports honest for future storage integration
    @SuppressWarnings("unused")
    private static final Class<?>[] UNUSED = {StorageTask.class, CollectTask.class};
}
