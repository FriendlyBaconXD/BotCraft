package dev.botcraft.ai.task;

import dev.botcraft.platform.Platform;

import dev.botcraft.BotCraft;
import dev.botcraft.ai.InventoryUtil;
import dev.botcraft.ai.LookUtil;
import dev.botcraft.ai.Navigator;
import dev.botcraft.bot.BotBrain;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/**
 * Fights a target (nearest hostile, a specific boss, or End crystals first):
 * equips weapon/shield, closes distance, aims, swings with real cooldowns,
 * shoots bows at range, and backs off to eat when hurt (brain interrupts).
 */
public final class CombatTask extends BaseTask {
    private final Supplier<Entity> targetSupplier;
    private final boolean bossMode;

    public CombatTask(Supplier<Entity> targetSupplier, boolean bossMode) {
        super(600, true);
        this.targetSupplier = targetSupplier;
        this.bossMode = bossMode;
    }

    /** Nearest hostile mob within range (not other bots/players). */
    public static Entity nearestHostile(ServerPlayer player, double range) {
        AABB box = player.getBoundingBox().expandTowards(range, range * 0.6, range);
        List<Monster> monsters = player.level().getEntitiesOfClass(Monster.class, box,
                e -> e.isAlive() && !e.isSpectator());
        // ignore monsters that are not hostile to this bot's team situation: simple nearest wins
        return monsters.stream()
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                .map(e -> (Entity) e)
                .orElse(null);
    }

    private double huntRange = -1;

    public static CombatTask huntNearest(double range) {
        CombatTask task = new CombatTask(null, false);
        task.huntRange = range;
        return task;
    }

    @Override
    protected Result tickInternal(BotBrain brain) {
        ServerPlayer player = brain.player();
        Supplier<Entity> supplier = targetSupplier;
        if (supplier == null && huntRange > 0) {
            supplier = () -> nearestHostile(player, huntRange);
        }
        if (supplier == null) {
            return Result.FAIL;
        }
        Entity target = supplier.get();
        // In boss mode, destroy End crystals first when the dragon is flying.
        if (bossMode) {
            Entity crystal = nearestCrystal(player, 48);
            if (crystal != null && player.distanceToSqr(crystal) > 9) {
                target = crystal;
            }
        }
        if (target == null || !target.isAlive()) {
            return Result.SUCCESS;
        }
        brain.setStatus("fighting " + target.getType().getDescriptionId());

        InventoryUtil.equipBestArmor(player);
        InventoryUtil.equipShieldIfAvailable(player);

        double dist = Math.sqrt(player.distanceToSqr(target));

        // Bow at range
        if (dist > 9 && dist < 40 && shootBow(brain, target)) {
            return Result.RUNNING;
        }

        // melee: close in
        if (dist > 2.6) {
            InventoryUtil.equipBestWeapon(player);
            var nav = brain.navigator().moveTo(target.blockPosition(), Navigator.Options.WALK, 1.8);
            if (nav == Navigator.Status.FAILED && dist > 4) {
                // try jumping/swimming toward it anyway for a while
                if (ticks % 60 == 0) {
                    brain.navigator().stop();
                }
            }
            LookUtil.lookAtEntity(player, target);
            return Result.RUNNING;
        }

        brain.navigator().stop();
        InventoryUtil.equipBestWeapon(player);
        LookUtil.lookAtEntity(player, target);
        float cooldown = player.getAttackStrengthScale(0.5f);
        if (cooldown >= 0.92f) {
            player.attack(target);
        } else {
            Platform.get().swingMainHand(player);
        }
        if (target instanceof LivingEntity living && living.isDeadOrDying()) {
            return Result.SUCCESS;
        }
        return Result.RUNNING;
    }

    private Entity cachedCrystal;
    private long lastCrystalCheck;

    private Entity nearestCrystal(ServerPlayer player, double range) {
        long now = player.tickCount;
        if (now - lastCrystalCheck < 20 && cachedCrystal != null && cachedCrystal.isAlive()) {
            return cachedCrystal;
        }
        lastCrystalCheck = now;
        AABB box = player.getBoundingBox().expandTowards(range, range, range);
        List<Entity> crystals = player.level().getEntitiesOfClass(Entity.class, box,
                e -> e.isAlive() && net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals("minecraft:end_crystal"));
        cachedCrystal = crystals.stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);
        return cachedCrystal;
    }

    private boolean shootBow(BotBrain brain, Entity targetEntity) {
        ServerPlayer player = brain.player();
        int bowSlot = InventoryUtil.findSlot(player, InventoryUtil::isBow);
        if (bowSlot < 0) {
            return false;
        }
        boolean hasArrow = InventoryUtil.countItem(player, Items.ARROW) > 0
                || InventoryUtil.countTag(player, dev.botcraft.util.Ids.itemTag("minecraft:arrows")) > 0;
        if (!hasArrow) {
            return false;
        }
        InventoryUtil.holdSlot(player, bowSlot);
        ItemStack bow = player.getMainHandItem();
        LookUtil.lookAtEntity(player, targetEntity);
        // aim a little high to compensate for gravity
        double dist = Math.sqrt(player.distanceToSqr(targetEntity));
        float pitchUp = (float) Math.min(18.0, dist * 0.55);
        player.setXRot(player.getXRot() - pitchUp);
        // add slight leading for moving targets
        var vel = targetEntity.getDeltaMovement();
        player.setYRot(player.getYRot());
        if (bow.getItem() instanceof BowItem bowItem) {
            bowItem.releaseUsing(bow, player.level(), player, 18);
            return true;
        }
        return false;
    }

    @Override
    public void stop(BotBrain brain) {
        brain.navigator().stop();
    }

    @Override
    public String name() {
        return bossMode ? "boss fight" : "combat";
    }
}
