package dev.botcraft.ai.task;

import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;

import java.util.List;

/** Walks over the nearest dropped-item entities in range until none are left nearby. */
public final class CollectTask extends BaseTask {
    private final int radius;

    public CollectTask(int radius) {
        super(30, true);
        this.radius = radius;
    }

    public static ItemEntity nearestItem(ServerPlayer player, int radius) {
        AABB box = player.getBoundingBox().expandTowards(radius, radius, radius);
        List<ItemEntity> items = player.level().getEntitiesOfClass(ItemEntity.class, box,
                e -> e.isAlive() && !e.getItem().isEmpty());
        ItemEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (ItemEntity item : items) {
            double d = item.getEyePosition().distanceToSqr(player.getEyePosition());
            if (d < bestDist) {
                bestDist = d;
                best = item;
            }
        }
        return best;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        ItemEntity item = nearestItem(player, radius);
        if (item == null) {
            return Result.SUCCESS;
        }
        brain.setStatus("picking up " + item.getItem().getItem().toString());
        Navigator.Status status = brain.navigator().moveTo(item.blockPosition(), Navigator.Options.WALK, 0.8);
        if (status == Navigator.Status.FAILED) {
            return Result.FAIL;
        }
        return Result.RUNNING;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "collect";
    }
}
