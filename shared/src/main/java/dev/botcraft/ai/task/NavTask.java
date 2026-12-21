package dev.botcraft.ai.task;

import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

import java.util.function.Supplier;

/** Travel to a fixed position, or follow a moving entity. */
public final class NavTask extends BaseTask {
    private final Supplier<BlockPos> targetSupplier;
    private final Navigator.Options options;
    private final double tolerance;
    private Entity followEntity;

    public NavTask(BlockPos target, Navigator.Options options) {
        this(() -> target, options, 1.4, 120);
    }

    private NavTask(Supplier<BlockPos> targetSupplier, Navigator.Options options, double tolerance, int timeoutSeconds) {
        super(timeoutSeconds, true);
        this.targetSupplier = targetSupplier;
        this.options = options;
        this.tolerance = tolerance;
    }

    public NavTask(BlockPos target, Navigator.Options options, double tolerance, int timeoutSeconds) {
        super(timeoutSeconds, true);
        this.targetSupplier = () -> target;
        this.options = options;
        this.tolerance = tolerance;
    }

    public NavTask(Supplier<Entity> entitySupplier, double tolerance, int timeoutSeconds) {
        super(timeoutSeconds, true);
        this.targetSupplier = () -> entitySupplier.get() == null ? null : entitySupplier.get().blockPosition();
        this.options = Navigator.Options.WALK;
        this.tolerance = tolerance;
        this.followEntity = entitySupplier.get();
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        BlockPos target = targetSupplier.get();
        if (target == null) {
            return Result.FAIL;
        }
        brain.setStatus("going to " + target.getX() + "," + target.getY() + "," + target.getZ());
        Navigator.Status status = brain.navigator().moveTo(target, options, tolerance);
        return switch (status) {
            case ARRIVED -> Result.SUCCESS;
            case FAILED -> Result.FAIL;
            case RUNNING -> Result.RUNNING;
        };
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return "travel";
    }
}
