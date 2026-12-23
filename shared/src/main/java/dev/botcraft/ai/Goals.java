package dev.botcraft.ai;

import dev.botcraft.BotCraft;
import dev.botcraft.ai.task.*;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.bot.BotManager;
import dev.botcraft.config.BotConfig;
import dev.botcraft.modcompat.CreateAdapter;
import dev.botcraft.modcompat.ModAdapters;
import dev.botcraft.platform.Platform;
import dev.botcraft.util.Ids;
import dev.botcraft.world.Blueprint;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.*;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.function.Supplier;

/**
 * The planner. Every time a bot is idle it asks Goals for the next task:
 * personal survival basics first, then the team progression stage objective,
 * then role work. Tasks are composed from the shared task library; gathering
 * and crafting goals are expressed with tags so modded variants count too.
 */
public final class Goals {
    private Goals() {
    }

    // ---------- entry point ----------

    public static Task plan(BotBrain brain) {
        ServerPlayer player = brain.player();

        if (brain.manualTaskName() != null) {
            Task manual = manualTask(brain, brain.manualTaskName(), brain.manualTarget());
            if (manual != null) {
                return manual;
            }
        }

        checkStageAdvancement(brain);

        // night-time: go to bed if we have one (and are not mid-expedition in another dimension)
        if (shouldSleep(brain)) {
            BlockPos bed = brainBedPos(brain);
            if (bed != null) {
                return new SleepTask(bed);
            }
        }

        // inventory bursting? take loot home
        if (needsDeposit(brain)) {
            Task deposit = depositTask(brain);
            if (deposit != null) {
                return deposit;
            }
        }

        if (brain.failStreak() >= 3) {
            brain.logDebug("fail streak " + brain.failStreak() + ": exploring to break the loop");
            return exploreTask(brain);
        }

        Task basics = personalBasics(brain);
        if (basics != null) {
            return basics;
        }

        // "work with you" mode: stay with the nearest player and help them
        if (isAssist(brain)) {
            return assistWork(brain);
        }

        Task objective = stageObjective(brain);
        if (objective != null) {
            return objective;
        }

        return roleWork(brain);
    }

    // ---------- assist mode ("work with you") ----------

    public static boolean isAssist(BotBrain brain) {
        return BotCraft.config != null && BotConfig.MODE_ASSIST.equals(BotCraft.config.modeForName(brain.name()));
    }

    /**
     * Works alongside the nearest real player: defends them, picks up their
     * drops, helps mine whatever block they are aiming at and stays close.
     * Falls back to normal team work when no player is around.
     */
    static Task assistWork(BotBrain brain) {
        ServerPlayer player = brain.player();
        ServerPlayer friend = nearestHumanPlayer(player, 64);
        if (friend == null) {
            return roleWork(brain); // nobody to assist: keep helping the team
        }

        if (BotCraft.config.allowCombat) {
            Entity hostile = CombatTask.nearestHostile(friend, 10);
            if (hostile != null) {
                Entity target = hostile;
                return new CombatTask(() -> target, false);
            }
        }

        if (CollectTask.nearestItem(player, 10) != null) {
            return new CollectTask(10);
        }

        BlockPos aimed = aimedBlock(friend, 5.0);
        if (aimed != null && player.level().hasChunkAt(aimed)
                && !player.level().getBlockState(aimed).isAir()
                && player.getEyePosition().distanceToSqr(Vec3.atCenterOf(aimed)) < 100) {
            return new MineTask(aimed);
        }

        if (player.distanceToSqr(friend) > 9) {
            ServerPlayer follow = friend;
            brain.setStatus("working with " + follow.getScoreboardName());
            return new NavTask(() -> follow, 3.0, 120);
        }

        if (InventoryUtil.freeSlots(player) <= 2) {
            Task deposit = depositTask(brain);
            if (deposit != null) {
                return deposit;
            }
        }
        return new IdleTask(10);
    }

    /** Nearest online player who is not one of our bots (same dimension). */
    static ServerPlayer nearestHumanPlayer(ServerPlayer bot, double range) {
        if (!(bot.level() instanceof ServerLevel level)) {
            return null;
        }
        ServerPlayer best = null;
        double bestDist = range * range;
        for (ServerPlayer other : level.players()) {
            if (other == bot || other.isSpectator() || other.isDeadOrDying()) {
                continue;
            }
            if (BotManager.botByUuid(other.getUUID()) != null) {
                continue; // another BotCraft bot, not a human
            }
            double d = other.distanceToSqr(bot);
            if (d < bestDist) {
                bestDist = d;
                best = other;
            }
        }
        return best;
    }

    /** Block a player is looking at within reach, or null. */
    static BlockPos aimedBlock(ServerPlayer player, double reach) {
        var hit = player.pick(reach, 1.0f, false);
        if (hit instanceof net.minecraft.world.phys.BlockHitResult blockHit
                && blockHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            return blockHit.getBlockPos();
        }
        return null;
    }

    // ---------- manual tasks (from /botcraft task) ----------

    public static Task manualTask(BotBrain brain, String name, BlockPos target) {
        ServerPlayer player = brain.player();
        if (name.startsWith("craft:")) {
            // /botcraft tell <bots> craft "<item id>" — generic recipe crafting incl. modded items
            return new CraftTask(name.substring("craft:".length()), 1);
        }
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "idle" -> new IdleTask(30);
            case "gather", "wood" -> ensurePlanks(brain, 16);
            case "mine" -> stripMineFor(brain);
            case "farm" -> farmTask(brain, FarmTask.Mode.TEND);
            case "build" -> builderHouseTask(brain);
            case "explore" -> exploreTask(brain);
            case "sleep" -> {
                BlockPos bed = brainBedPos(brain);
                yield bed != null ? new SleepTask(bed) : new IdleTask(30);
            }
            case "deposit" -> {
                Task t = depositTask(brain);
                yield t != null ? t : new IdleTask(5);
            }
            case "goto" -> target != null ? new NavTask(target, Navigator.Options.DIG, 1.2, 300) : new IdleTask(5);
            case "combat", "fight" -> CombatTask.huntNearest(24);
            case "eat" -> new EatTask();
            case "colony", "minecolonies" -> {
                dev.botcraft.modcompat.MineColoniesAdapter mc = ModAdapters.mineColonies();
                yield mc != null ? mc.new SetupColonyTask() : new IdleTask(5);
            }
            default -> new IdleTask(5);
        };
    }

    // ---------- sleep / deposit ----------

    private static boolean shouldSleep(BotBrain brain) {
        ServerPlayer player = brain.player();
        if (player.level().dimension() != Level.OVERWORLD) {
            return false;
        }
        if (Platform.get().isDaytime(player.level())) {
            return false;
        }
        if (player.getHealth() < player.getMaxHealth() * 0.5f) {
            return false; // heal/eat first
        }
        // only sleep if a bed is known (recorded or placed at base)
        return brainBedPos(brain) != null;
    }

    static BlockPos brainBedPos(BotBrain brain) {
        WorldData.BotRecord record = brain.record();
        BlockPos bed = Ids.posFromString(record.bedPos);
        if (bed != null) {
            ServerPlayer player = brain.player();
            if (player.level().dimension() == Level.OVERWORLD) {
                BlockState state = player.level().getBlockState(bed);
                if (BlockUtil.isBed(state)) {
                    return bed;
                }
            }
        }
        // fall back to any bed near the base
        BlockPos base = WorldData.get().basePos();
        if (base != null && brain.player().level().dimension() == Level.OVERWORLD) {
            BlockPos found = BlockUtil.findNearest(brain.player().level(), base, 10, BlockUtil::isBed);
            if (found != null) {
                record.bedPos = Ids.posToString(found);
                WorldData.get().touch();
                return found;
            }
        }
        return null;
    }

    private static boolean needsDeposit(BotBrain brain) {
        return InventoryUtil.freeSlots(brain.player()) <= 2;
    }

    private static Task depositTask(BotBrain brain) {
        ServerPlayer player = brain.player();
        WorldData data = WorldData.get();
        // nearest known storage in this dimension
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        String dim = Platform.get().dimensionIdString(player.level());
        for (String entry : data.storages) {
            int at = entry.indexOf('@');
            if (at < 0 || !entry.substring(0, at).equals(dim)) continue;
            BlockPos pos = Ids.posFromString(entry.substring(at + 1));
            if (pos == null) continue;
            if (!player.level().hasChunkAt(pos)) continue;
            double d = pos.distSqr(player.blockPosition());
            if (d < bestDist) {
                bestDist = d;
                best = pos;
            }
        }
        if (best == null && data.basePos() != null) {
            // storage chest is part of the house blueprint (west wall interior)
            best = data.basePos().offset(-4, 1, -1);
            if (!player.level().hasChunkAt(best)) {
                best = null;
            }
        }
        return best == null ? null : StorageTask.deposit(best);
    }

    // ---------- personal basics (every bot, in order) ----------

    private static Task personalBasics(BotBrain brain) {
        ServerPlayer player = brain.player();

        if (InventoryUtil.countTag(player, Ids.itemTag("minecraft:planks")) < 8) {
            return ensurePlanks(brain, 16);
        }
        if (InventoryUtil.countItem(player, Items.STICK) < 4) {
            return new SequenceTask(List.of(ensurePlanks(brain, 6), new CraftTask("minecraft:stick", 4)));
        }
        if (InventoryUtil.countItem(player, Items.CRAFTING_TABLE) == 0 && !nearbyCraftingTable(brain)) {
            BlockPos spot = player.blockPosition().relative(Direction.fromYRot(player.getYRot()));
            return new SequenceTask(List.of(
                    ensurePlanks(brain, 4),
                    new CraftTask("minecraft:crafting_table", 1),
                    new PlaceTask(spot, "minecraft:crafting_table")));
        }
        if (!hasAnyPickaxe(player)) {
            return new SequenceTask(List.of(
                    ensurePlanks(brain, 3),
                    new CraftTask("minecraft:stick", 2),
                    new CraftTask("minecraft:wooden_pickaxe", 1)));
        }
        if (!hasStoneOrBetterPickaxe(player)) {
            return new SequenceTask(List.of(
                    ensureCobble(brain, 3),
                    new CraftTask("minecraft:stick", 2),
                    new CraftTask("minecraft:stone_pickaxe", 1)));
        }
        if (WorldData.get().stage >= WorldData.STAGE_SETTLE && brainBedPos(brain) == null
                && !DepositOrInventoryHasBed(player) && BotCraft.config.allowBuilding) {
            return ensureBed(brain);
        }
        if (InventoryUtil.countItem(player, Items.TORCH) < 6) {
            return ensureTorches(brain);
        }
        if (InventoryUtil.totalFoodValue(player) < 18) {
            return ensureFood(brain);
        }
        return null;
    }

    private static boolean DepositOrInventoryHasBed(ServerPlayer player) {
        return InventoryUtil.countTag(player, Ids.itemTag("minecraft:beds")) > 0;
    }

    private static boolean nearbyCraftingTable(BotBrain brain) {
        ServerPlayer player = brain.player();
        return BlockUtil.findNearest(player.level(), player.blockPosition(), 6,
                s -> s.getBlock() == Blocks.CRAFTING_TABLE) != null;
    }

    static boolean hasAnyPickaxe(ServerPlayer player) {
        return InventoryUtil.findSlot(player, InventoryUtil::isPickaxe) >= 0;
    }

    static boolean hasStoneOrBetterPickaxe(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            var stack = player.getInventory().getItem(i);
            if (!InventoryUtil.isPickaxe(stack)) continue;
            String id = Ids.idOf(stack.getItem());
            if (id.contains("stone") || id.contains("iron") || id.contains("diamond")
                    || id.contains("netherite") || id.contains("gold") || id.contains("emerald")
                    || id.contains("obsidian") || id.contains("steel") || id.contains("copper")
                    || id.contains("zinc") || id.contains("brass") || id.contains("crimson")
                    || id.contains("sculk") || id.contains("prismarine")) {
                return true;
            }
            if (InventoryUtil.toolScore(stack) >= 8f) {
                return true;
            }
        }
        return false;
    }

    // ---------- ensure-* builders ----------

    static Task ensurePlanks(BotBrain brain, int wanted) {
        ServerPlayer player = brain.player();
        return new SequenceTask(List.of(
                new MineUntilTask(
                        () -> BlockUtil.findLowest(player.level(), player.blockPosition(), 28, BlockUtil::isLog),
                        () -> InventoryUtil.countTag(player, Ids.itemTag("minecraft:logs")) >= 2
                                || InventoryUtil.countTag(player, Ids.itemTag("minecraft:planks")) >= wanted,
                        14),
                new CraftAnyTask(Blueprint.itemsByTag("minecraft:planks"), Ids.itemTag("minecraft:planks"), wanted)
        ));
    }

    static Task ensureCobble(BotBrain brain, int wanted) {
        ServerPlayer player = brain.player();
        Supplier<BlockPos> stoneFinder = () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                s -> BlockUtil.isStoneLike(s) || s.is(Blocks.COBBLESTONE) || s.is(Blocks.DEEPSLATE) || s.is(Blocks.GRAVEL));
        BlockPos seen = stoneFinder.get();
        List<Task> steps = new ArrayList<>();
        if (seen == null) {
            // nothing exposed: dig a short staircase to reach stone
            steps.add(new StripMineTask(player.blockPosition().getY() - 8, 3, Direction.fromYRot(player.getYRot())));
        }
        steps.add(new MineUntilTask(stoneFinder,
                () -> InventoryUtil.countItem(player, Items.COBBLESTONE) >= wanted
                        || InventoryUtil.countTag(player, Ids.itemTag("minecraft:stone_crafting_materials")) >= wanted,
                wanted + 6));
        steps.add(new CollectTask(10));
        return new SequenceTask(steps);
    }

    static Task ensureFurnacePlaced(BotBrain brain) {
        ServerPlayer player = brain.player();
        BlockPos near = BlockUtil.findNearest(player.level(), player.blockPosition(), 10,
                s -> s.getBlock() == Blocks.FURNACE);
        if (near != null) {
            return new IdleTask(1);
        }
        BlockPos base = WorldData.get().basePos();
        BlockPos spot;
        if (base != null && player.level().dimension() == Level.OVERWORLD
                && WorldData.get().houseBuilt) {
            spot = base.offset(4, 1, -1);
        } else {
            spot = player.blockPosition().relative(Direction.fromYRot(player.getYRot()));
        }
        return new SequenceTask(List.of(
                ensureCobble(brain, 8),
                new CraftTask("minecraft:furnace", 1),
                new PlaceTask(spot, "minecraft:furnace")));
    }

    static Task ensureTorches(BotBrain brain) {
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        steps.add(ensurePlanks(brain, 2));
        steps.add(new CraftTask("minecraft:stick", 4));
        boolean haveCoal = InventoryUtil.countItem(player, Items.COAL) + InventoryUtil.countItem(player, Items.CHARCOAL) > 0;
        if (!haveCoal) {
            // mine coal ore if visible, else make charcoal at the furnace
            BlockPos coal = BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                    s -> BlockUtil.blockId(s).contains("coal_ore"));
            if (coal != null) {
                steps.add(new MineUntilTask(
                        () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                                s -> BlockUtil.blockId(s).contains("coal_ore")),
                        () -> InventoryUtil.countItem(player, Items.COAL) >= 2, 4));
            } else {
                steps.add(new SequenceTask(List.of(
                        ensureFurnacePlaced(brain),
                        new MineUntilTask(
                                () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24, BlockUtil::isLog),
                                () -> InventoryUtil.countTag(player, Ids.itemTag("minecraft:logs")) >= 4, 6),
                        new SmeltTask("minecraft:oak_log", 4))));
            }
        }
        steps.add(new CraftTask("minecraft:torch", 8));
        return new SequenceTask(steps);
    }

    static Task ensureFood(BotBrain brain) {
        ServerPlayer player = brain.player();
        WorldData data = WorldData.get();
        if (data.farmPos() != null && data.farmBuilt) {
            BlockPos mature = BlockUtil.findNearest(player.level(), data.farmPos(), 12, BlockUtil::isMatureCrop);
            if (mature != null) {
                return new FarmTask(data.farmPos(), FarmTask.Mode.HARVEST, "minecraft:wheat_seeds");
            }
        }
        // hunt farm animals
        Entity prey = findEntityNearest(player, 28, "minecraft:cow", "minecraft:pig", "minecraft:sheep", "minecraft:chicken", "minecraft:rabbit");
        if (prey != null) {
            Entity target = prey;
            return new CombatTask(() -> target, false);
        }
        // berries / apples fallback
        return new SequenceTask(List.of(
                new MineUntilTask(
                        () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 20,
                                s -> BlockUtil.blockId(s).contains("berry_bush") || BlockUtil.isLeaves(s)),
                        () -> InventoryUtil.totalFoodValue(player) >= 18, 8),
                CombatTask.huntNearest(20)), false);
    }

    static Task ensureBed(BotBrain brain) {
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        steps.add(new CombatTask(
                () -> findEntityNearest(player, 32, "minecraft:sheep"), false));
        steps.add(new CraftAnyTask(Blueprint.itemsByTag("minecraft:beds"), Ids.itemTag("minecraft:beds"), 1));
        return new SequenceTask(steps, false);
    }

    static Task ensureIronIngots(BotBrain brain, int wanted) {
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        steps.add(ensureFurnacePlaced(brain));
        Supplier<BlockPos> ironFinder = () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 28,
                s -> BlockUtil.blockId(s).contains("iron_ore"));
        if (ironFinder.get() == null) {
            // go strip-mining hill/cave country for a while
            steps.add(new StripMineTask(Math.max(16, player.blockPosition().getY() - 24), 14, Direction.fromYRot(player.getYRot())));
        }
        steps.add(new MineUntilTask(ironFinder,
                () -> InventoryUtil.countItem(player, Items.RAW_IRON) >= wanted
                        || InventoryUtil.countItem(player, Items.IRON_ORE) >= wanted, wanted + 4));
        steps.add(new SmeltTask("minecraft:raw_iron", wanted + 2));
        steps.add(new CollectTask(8));
        return new SequenceTask(steps);
    }

    static Task ensureDiamondPickaxe(BotBrain brain) {
        ServerPlayer player = brain.player();
        if (hasDiamondPickaxe(player)) {
            return new IdleTask(1);
        }
        return new SequenceTask(List.of(
                new StripMineTask(-52, 12, Direction.fromYRot(player.getYRot())),
                new MineUntilTask(
                        () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 20,
                                s -> BlockUtil.blockId(s).contains("diamond")),
                        () -> InventoryUtil.countItem(player, Items.DIAMOND) >= 3, 4),
                new CraftTask("minecraft:stick", 2),
                new CraftTask("minecraft:diamond_pickaxe", 1)));
    }

    static boolean hasDiamondPickaxe(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            var stack = player.getInventory().getItem(i);
            if (InventoryUtil.isPickaxe(stack) && Ids.idOf(stack.getItem()).contains("diamond")) {
                return true;
            }
        }
        return false;
    }

    static Task ensureBucket(BotBrain brain) {
        return new SequenceTask(List.of(
                ensureIronIngots(brain, 3),
                new CraftTask("minecraft:bucket", 1)));
    }

    static Task ensureObsidian(BotBrain brain, int wanted) {
        return new SequenceTask(List.of(
                ensureDiamondPickaxe(brain),
                ensureBucket(brain),
                new MakeObsidianTask(wanted)));
    }

    /** Creates obsidian by pouring water on lava, then mines it with a diamond-class pick. */
    static final class MakeObsidianTask extends BaseTask {
        private final int wanted;
        private BlockPos lavaPos;
        private int phase;

        MakeObsidianTask(int wanted) {
            super(900, true);
            this.wanted = wanted;
        }

        @Override
        protected Result tickInternal(BotBrain brain) {
            ServerPlayer player = brain.player();
            var level = player.level();
            brain.setStatus("making obsidian (" + InventoryUtil.countItem(player, Items.OBSIDIAN) + "/" + wanted + ")");
            if (InventoryUtil.countItem(player, Items.OBSIDIAN) >= wanted) {
                return Result.SUCCESS;
            }
            if (phase == 0) {
                // fill bucket at nearest visible water
                BlockPos water = BlockUtil.findNearest(level, player.blockPosition(), 24,
                        s -> s.getFluidState().is(net.minecraft.world.level.material.Fluids.WATER));
                if (water == null) return Result.FAIL;
                double d = player.getEyePosition().distanceTo(Vec3.atCenterOf(water));
                if (d > 4.2) {
                    BlockPos stand = BlockUtil.findStandPos(level, water, true);
                    if (stand == null) return Result.FAIL;
                    var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
                    return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
                }
                brain.navigator().stop();
                InventoryUtil.holdItem(player, Items.BUCKET);
                LookUtil.lookAtBlock(player, water);
                Platform.get().swingMainHand(player);
                BlockUtilHotUseOn(player, water);
                phase = 1;
                return Result.RUNNING;
            }
            if (phase == 1) {
                lavaPos = BlockUtil.findNearest(level, player.blockPosition(), 40,
                        s -> s.getFluidState().is(net.minecraft.world.level.material.Fluids.LAVA));
                if (lavaPos == null) return Result.FAIL;
                double d = player.getEyePosition().distanceTo(Vec3.atCenterOf(lavaPos));
                if (d > 4.2) {
                    BlockPos stand = BlockUtil.findStandPos(level, lavaPos, true);
                    if (stand == null) return Result.FAIL;
                    var nav = brain.navigator().moveTo(stand, Navigator.Options.WALK, 1.2);
                    return nav == Navigator.Status.ARRIVED ? Result.RUNNING : Result.RUNNING;
                }
                brain.navigator().stop();
                if (!InventoryUtil.holdItem(player, Items.WATER_BUCKET)) {
                    phase = 0;
                    return Result.RUNNING;
                }
                LookUtil.lookAtBlock(player, lavaPos);
                Platform.get().swingMainHand(player);
                BlockUtilHotUseOn(player, lavaPos);
                phase = 2;
                return Result.RUNNING;
            }
            // mine the fresh obsidian
            BlockPos obs = BlockUtil.findNearest(level, lavaPos != null ? lavaPos : player.blockPosition(), 6,
                    s -> s.getBlock() == Blocks.OBSIDIAN);
            if (obs == null) {
                phase = 0;
                return Result.RUNNING;
            }
            double d = player.getEyePosition().distanceTo(Vec3.atCenterOf(obs));
            if (d > 4.4) {
                BlockPos stand = BlockUtil.findStandPos(level, obs, true);
                if (stand == null) return Result.FAIL;
                var nav = brain.navigator().moveTo(stand, Navigator.Options.DIG, 1.2);
                return nav == Navigator.Status.FAILED ? Result.FAIL : Result.RUNNING;
            }
            brain.navigator().stop();
            Mining.Tick t = Mining.tickMine(brain, obs);
            if (t == Mining.Tick.BROKEN) {
                phase = 0;
            }
            return t == Mining.Tick.UNBREAKABLE ? Result.FAIL : Result.RUNNING;
        }

        private void BlockUtilHotUseOn(ServerPlayer player, BlockPos pos) {
            net.minecraft.world.phys.BlockHitResult hit = new net.minecraft.world.phys.BlockHitResult(
                    Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
            player.gameMode.useItemOn(player, player.level(), player.getMainHandItem(),
                    net.minecraft.world.InteractionHand.MAIN_HAND, hit);
        }

        @Override
        public void stop(BotBrain brain) {
            brain.navigator().stop();
            brain.clearMineProgress();
        }

        @Override
        public String name() {
            return "obsidian";
        }
    }

    // ---------- stage advancement ----------

    private static void checkStageAdvancement(BotBrain brain) {
        WorldData data = WorldData.get();
        int stage = data.stage;
        if (stage == WorldData.STAGE_BOOTSTRAP) {
            boolean allHavePick = true;
            boolean anyBot = false;
            for (BotBrain b : BotManager.allBots()) {
                anyBot = true;
                if (!hasAnyPickaxe(b.player()) && !b.player().isDeadOrDying()) {
                    allHavePick = false;
                    break;
                }
            }
            if (anyBot && allHavePick) {
                data.advanceStage(WorldData.STAGE_SETTLE, "every bot has a pickaxe");
            }
        } else if (stage == WorldData.STAGE_SETTLE) {
            if (data.houseBuilt) {
                data.advanceStage(WorldData.STAGE_BASE, "base house built");
            }
        } else if (stage == WorldData.STAGE_BASE) {
            int ironTools = 0;
            for (BotBrain b : BotManager.allBots()) {
                ServerPlayer p = b.player();
                String inv = "";
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    var s = p.getInventory().getItem(i);
                    if (!s.isEmpty()) inv += Ids.idOf(s.getItem()) + " ";
                }
                if (inv.contains("iron_pickaxe") || inv.contains("iron_sword")) {
                    ironTools++;
                }
                if (inv.contains("iron_chestplate") && inv.contains("iron_helmet")) {
                    ironTools++;
                }
            }
            if (ironTools >= 2) {
                data.advanceStage(WorldData.STAGE_IRON, "team is equipping iron gear");
            }
        } else if (stage == WorldData.STAGE_IRON) {
            if (data.netherPortalPos != null) {
                data.advanceStage(WorldData.STAGE_NETHER, "nether portal built");
            }
        } else if (stage == WorldData.STAGE_NETHER) {
            int rods = 0;
            int pearls = 0;
            for (BotBrain b : BotManager.allBots()) {
                rods += InventoryUtil.countItem(b.player(), Items.BLAZE_ROD)
                        + InventoryUtil.countItem(b.player(), Items.BLAZE_POWDER);
                pearls += InventoryUtil.countItem(b.player(), Items.ENDER_PEARL);
            }
            if (rods >= 10 && pearls >= 12) {
                data.advanceStage(WorldData.STAGE_END, "eyes of ender materials ready");
            }
        } else if (stage == WorldData.STAGE_END) {
            if (data.dragonDefeated) {
                data.advanceStage(WorldData.STAGE_AUTOMATION, "ender dragon defeated");
            }
        } else if (stage == WorldData.STAGE_AUTOMATION) {
            if (data.witherDefeated) {
                data.advanceStage(WorldData.STAGE_WITHER, "wither defeated");
            }
        }
    }

    // ---------- stage objectives ----------

    private static Task stageObjective(BotBrain brain) {
        WorldData data = WorldData.get();
        ServerPlayer player = brain.player();
        int stage = data.stage;

        // end dimension: boss fight
        if (player.level().dimension() == Level.END) {
            if (!data.dragonDefeated) {
                return new CombatTask(() -> findEntityNearest(player, 128, "minecraft:ender_dragon"), true);
            }
            return null; // step through the exit portal via role work (adventurer)
        }
        // wither present nearby: everyone helps
        if (BotCraft.config.allowCombat) {
            Entity wither = findEntityNearest(player, 48, "minecraft:wither");
            if (wither != null) {
                Entity target = wither;
                return new CombatTask(() -> target, true);
            }
        }

        // MineColonies: establish a colony once the team has settled (lead bot only).
        if (BotCraft.config.allowMineColonies && stage >= WorldData.STAGE_SETTLE
                && player.level().dimension() == Level.OVERWORLD && isDesignated(brain, 0)) {
            dev.botcraft.modcompat.MineColoniesAdapter mc = ModAdapters.mineColonies();
            if (mc != null && mc.available() && !mc.hasOwnedColony(player)) {
                return mc.new SetupColonyTask();
            }
        }

        if (stage == WorldData.STAGE_BASE || stage == WorldData.STAGE_IRON) {
            // gear up with iron
            if (!hasIronTool(player)) {
                return ensureIronGear(brain);
            }
            // diamond pick for portal work
            if (stage == WorldData.STAGE_IRON && BotCraft.config.allowNether
                    && !hasDiamondPickaxe(player)
                    && (brain.role() == BotBrain.Role.MINER || brain.role() == BotBrain.Role.BUILDER || isDesignated(brain, 0))) {
                return ensureDiamondPickaxe(brain);
            }
        }

        if (stage == WorldData.STAGE_IRON && BotCraft.config.allowNether && isDesignated(brain, 0)) {
            // builder builds + lights the nether portal once someone has a diamond pick
            boolean someoneDiamond = BotManager.allBots().stream().anyMatch(b -> hasDiamondPickaxe(b.player()));
            if (someoneDiamond && data.netherPortalPos == null) {
                BlockPos base = data.basePos();
                if (base != null) {
                    BlockPos origin = base.offset(8, 0, 4);
                    List<Task> steps = new ArrayList<>();
                    steps.add(ensureObsidian(brain, 12));
                    steps.add(new BuildTask(origin, Blueprint.netherPortal()));
                    steps.add(new InteractTask(origin, "minecraft:flint_and_steel", Direction.UP,
                            () -> player.level().getBlockState(origin.offset(1, 1, 0)).getBlock() == Blocks.NETHER_PORTAL
                                    || player.level().getBlockState(origin.offset(2, 1, 0)).getBlock() == Blocks.NETHER_PORTAL));
                    steps.add(new PortalEnterTask(origin.offset(1, 1, 0)));
                    Task seq = new SequenceTask(steps);
                    return new SequenceTask(List.of(seq, new RecordPortalTask(origin.offset(1, 1, 0))));
                }
            }
        }

        if (stage == WorldData.STAGE_NETHER && BotCraft.config.allowNether) {
            // gather blaze rods + ender pearls (+ eyes)
            int rods = InventoryUtil.countItem(player, Items.BLAZE_ROD) + InventoryUtil.countItem(player, Items.BLAZE_POWDER);
            int pearls = InventoryUtil.countItem(player, Items.ENDER_PEARL);
            if (brain.role() == BotBrain.Role.ADVENTURER || brain.role() == BotBrain.Role.MINER || isDesignated(brain, 1)) {
                if (rods < 6 && player.level().dimension() != Level.NETHER) {
                    return netherTrip(brain, () -> new CombatTask(
                            () -> findEntityNearest(player, 32, "minecraft:blaze"), false));
                }
                if (pearls < 12) {
                    // endermen: hunt in the nether or overworld night
                    Entity man = findEntityNearest(player, 32, "minecraft:enderman");
                    if (man != null) {
                        Entity t = man;
                        return new CombatTask(() -> t, false);
                    }
                    return new CombatTask(
                            () -> findEntityNearest(player, 40, "minecraft:enderman"), false);
                }
            }
        }

        if (stage == WorldData.STAGE_END && BotCraft.config.allowEnd) {
            return endExpedition(brain);
        }

        if (stage == WorldData.STAGE_AUTOMATION) {
            // mod bridges get first claim on automation time
            Task modTask = ModAdapters.periodicTask(brain);
            if (modTask != null) {
                return modTask;
            }
            // wither hunt prep for adventurers
            if (brain.role() == BotBrain.Role.ADVENTURER && BotCraft.config.allowNether && !data.witherDefeated) {
                int skulls = InventoryUtil.countItem(player, Items.WITHER_SKELETON_SKULL);
                int soulSand = InventoryUtil.countItem(player, Items.SOUL_SAND);
                if (player.level().dimension() == Level.NETHER && skulls < 3) {
                    return new CombatTask(
                            () -> findEntityNearest(player, 32, "minecraft:wither_skeleton"), false);
                }
                if (soulSand < 4 && player.level().dimension() == Level.NETHER) {
                    return new MineUntilTask(
                            () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                                    s -> s.getBlock() == Blocks.SOUL_SAND),
                            () -> InventoryUtil.countItem(player, Items.SOUL_SAND) >= 4, 6);
                }
            }
        }

        if (stage == WorldData.STAGE_WITHER && brain.role() == BotBrain.Role.ADVENTURER) {
            int skulls = InventoryUtil.countItem(player, Items.WITHER_SKELETON_SKULL);
            int soulSand = InventoryUtil.countItem(player, Items.SOUL_SAND);
            if (skulls >= 3 && soulSand >= 4 && data.basePos() != null) {
                // build the wither at an arena spot east of the base, then fight
                BlockPos arena = data.basePos().offset(14, 0, 8);
                List<Task> steps = new ArrayList<>();
                steps.add(new NavTask(arena, Navigator.Options.WALK, 1.5, 180));
                steps.add(new PlaceTask(arena, "minecraft:soul_sand"));
                steps.add(new PlaceTask(arena.offset(-1, 0, 0), "minecraft:soul_sand"));
                steps.add(new PlaceTask(arena.offset(1, 0, 0), "minecraft:soul_sand"));
                steps.add(new PlaceTask(arena.above(), "minecraft:soul_sand"));
                steps.add(new PlaceTask(arena.above().offset(-1, 1, 0), "minecraft:wither_skeleton_skull"));
                steps.add(new PlaceTask(arena.above().offset(0, 1, 0), "minecraft:wither_skeleton_skull"));
                steps.add(new PlaceTask(arena.above().offset(1, 1, 0), "minecraft:wither_skeleton_skull"));
                steps.add(new NavTask(arena.offset(8, 0, 0), Navigator.Options.WALK, 1.5, 120));
                steps.add(new CombatTask(() -> findEntityNearest(player, 64, "minecraft:wither"), true));
                return new SequenceTask(steps);
            }
        }

        return null;
    }

    private static boolean hasIronTool(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            var stack = player.getInventory().getItem(i);
            if (stack.isEmpty()) continue;
            String id = Ids.idOf(stack.getItem());
            if (id.contains("iron_pickaxe") || id.contains("iron_sword") || id.contains("iron_axe")) {
                return true;
            }
        }
        return false;
    }

    private static Task ensureIronGear(BotBrain brain) {
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        steps.add(ensureIronIngots(brain, 4));
        steps.add(new CraftTask("minecraft:stick", 2));
        if (!hasIronTool(player)) {
            steps.add(new CraftTask("minecraft:iron_pickaxe", 1));
            steps.add(new CraftTask("minecraft:iron_sword", 1));
        }
        if (InventoryUtil.countItem(player, Items.IRON_INGOT) >= 5
                && !hasIronArmor(player)) {
            steps.add(new CraftTask("minecraft:iron_chestplate", 1));
            steps.add(new CraftTask("minecraft:iron_helmet", 1));
        }
        return new SequenceTask(steps);
    }

    private static boolean hasIronArmor(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            var stack = player.getInventory().getItem(i);
            if (InventoryUtil.isArmor(stack) && Ids.idOf(stack.getItem()).contains("iron")) {
                return true;
            }
        }
        return false;
    }

    /** Records portal position after the builder's sequence succeeds. */
    static final class RecordPortalTask extends BaseTask {
        private final BlockPos insidePos;

        RecordPortalTask(BlockPos insidePos) {
            super(5, true);
            this.insidePos = insidePos.immutable();
        }

        @Override
        protected Result tickInternal(BotBrain brain) {
            WorldData data = WorldData.get();
            data.netherPortalPos = Ids.posToString(insidePos);
            data.touch();
            return Result.SUCCESS;
        }

        @Override
        public String name() {
            return "record-portal";
        }
    }

    private static Task netherTrip(BotBrain brain, Supplier<Task> work) {
        WorldData data = WorldData.get();
        BlockPos inside = Ids.posFromString(data.netherPortalPos);
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        if (player.level().dimension() != Level.NETHER) {
            steps.add(new FindPortalAndEnterTask(Level.NETHER, inside));
        }
        steps.add(work.get());
        steps.add(new FindPortalAndEnterTask(Level.OVERWORLD, null));
        return new SequenceTask(steps, false);
    }

    private static Task endExpedition(BotBrain brain) {
        WorldData data = WorldData.get();
        ServerPlayer player = brain.player();
        if (player.level().dimension() == Level.END) {
            return null; // handled by boss branch above
        }
        if (!isDesignated(brain, 0) && brain.role() != BotBrain.Role.ADVENTURER) {
            return null;
        }
        if (!hasIronTool(player)) {
            return ensureIronGear(brain);
        }
        List<Task> steps = new ArrayList<>();
        int eyes = InventoryUtil.countItem(player, Items.ENDER_EYE);
        if (eyes < 12) {
            steps.add(ensureEyes(brain, 12 - eyes));
            steps.add(new CraftTask("minecraft:ender_eye", 12));
        }
        BlockPos portalRoom = Ids.posFromString(data.endPortalPos);
        if (portalRoom == null) {
            Optional<BlockPos> stronghold = Platform.get().locateStructure(
                    (ServerLevel) player.level(), "minecraft:stronghold", player.blockPosition());
            if (stronghold.isEmpty()) {
                return exploreTask(brain);
            }
            steps.add(new NavTask(stronghold.get(), Navigator.Options.DIG, 2.0, 900));
            steps.add(new FillEndPortalTask(stronghold.get()));
            return new SequenceTask(steps, false);
        }
        steps.add(new NavTask(portalRoom, Navigator.Options.DIG, 2.0, 900));
        steps.add(new PortalEnterTask(portalRoom));
        return new SequenceTask(steps, false);
    }

    private static Task ensureEyes(BotBrain brain, int wanted) {
        ServerPlayer player = brain.player();
        List<Task> steps = new ArrayList<>();
        int powder = InventoryUtil.countItem(player, Items.BLAZE_POWDER);
        int rods = InventoryUtil.countItem(player, Items.BLAZE_ROD);
        if (powder + rods * 2 < wanted) {
            steps.add(netherTrip(brain, () -> new CombatTask(
                    () -> findEntityNearest(player, 32, "minecraft:blaze"), false)));
        }
        steps.add(new CraftTask("minecraft:blaze_powder", wanted));
        int pearls = InventoryUtil.countItem(player, Items.ENDER_PEARL);
        if (pearls < wanted) {
            steps.add(new CombatTask(
                    () -> findEntityNearest(player, 40, "minecraft:enderman"), false));
        }
        steps.add(new CraftTask("minecraft:ender_eye", wanted));
        return new SequenceTask(steps, false);
    }

    // ---------- role work ----------

    private static Task roleWork(BotBrain brain) {
        return switch (brain.role()) {
            case BUILDER -> builderWork(brain);
            case FARMER -> farmerWork(brain);
            case MINER -> new SequenceTask(List.of(
                    navToMineEntrance(brain), stripMineFor(brain)), false);
            case GATHERER -> gathererWork(brain);
            case ADVENTURER -> adventurerWork(brain);
        };
    }

    private static Task stripMineFor(BotBrain brain) {
        WorldData.BotRecord record = brain.record();
        BlockPos minePos = Ids.posFromString(record.minePos);
        int depth = switch (WorldData.get().stage) {
            case WorldData.STAGE_IRON -> -40;
            case WorldData.STAGE_NETHER, WorldData.STAGE_END -> -30;
            default -> -16;
        };
        Direction dir = directionForBot(brain);
        int length = 16 + (Math.abs(brain.name().hashCode()) % 12);
        return new StripMineTask(depth, length, dir);
    }

    private static Task navToMineEntrance(BotBrain brain) {
        WorldData.BotRecord record = brain.record();
        BlockPos minePos = Ids.posFromString(record.minePos);
        if (minePos == null) {
            // establish a mine entrance near the base (or near spawn)
            BlockPos base = WorldData.get().basePos();
            BlockPos origin = base != null ? base.offset(-12, 0, 0) : brain.player().blockPosition();
            record.minePos = Ids.posToString(origin);
            WorldData.get().touch();
            minePos = origin;
        }
        if (brain.player().level().dimension() != Level.OVERWORLD) {
            return new FindPortalAndEnterTask(Level.OVERWORLD, null);
        }
        BlockPos feet = brain.player().blockPosition();
        if (feet.distSqr(minePos) < 100) {
            return new IdleTask(1);
        }
        return new NavTask(minePos, Navigator.Options.WALK);
    }

    private static Direction directionForBot(BotBrain brain) {
        int h = Math.abs(brain.name().hashCode()) % 4;
        return Direction.Plane.HORIZONTAL.stream().skip(h).findFirst().orElse(Direction.NORTH);
    }

    private static Task builderWork(BotBrain brain) {
        WorldData data = WorldData.get();
        if (!BotCraft.config.allowBuilding) {
            return builderGatherFallback(brain);
        }
        if (data.basePos() == null) {
            return new SearchBaseTask();
        }
        if (!data.houseBuilt) {
            return builderHouseTask(brain);
        }
        // house done: farm dressing + animal pen, then Create workshop
        if (BotCraft.config.allowFarming && !data.farmBuilt && data.farmPos() != null) {
            return new BuildTask(data.farmPos(), Blueprint.farmDressing());
        }
        if (!data.animalPenBuilt && data.farmPos() != null) {
            BlockPos pen = data.farmPos().offset(-2, 0, 12);
            return new SequenceTask(List.of(
                    new BuildTask(pen, Blueprint.animalPen()),
                    new RecordWorldTask(() -> {
                        WorldData.get().animalPenBuilt = true;
                        WorldData.get().touch();
                    })));
        }
        if (ModAdapters.isPresent("create") && !data.createPowerBuilt
                && WorldData.get().stage >= WorldData.STAGE_IRON) {
            // craft then place the Create power corner pieces already added by the adapter blueprint pass.
            // (House blueprint includes them when built with Create present; here for late installs.)
            return new SequenceTask(List.of(
                    new CreateAdapter().powerTrainTask(brain),
                    new BuildTask(data.basePos(), createPowerPlacements(data.basePos()))), false);
        }
        return builderGatherFallback(brain);
    }

    private static List<Blueprint.Placement> createPowerPlacements(BlockPos origin) {
        List<Blueprint.Placement> plan = new ArrayList<>();
        ModAdapters.enhanceHouseBlueprint(plan, origin);
        return plan;
    }

    static Task builderHouseTask(BotBrain brain) {
        WorldData data = WorldData.get();
        if (data.basePos() == null) {
            return new SearchBaseTask();
        }
        List<Blueprint.Placement> blueprint = new ArrayList<>(Blueprint.house(BotManager.aliveCount() + 2));
        ModAdapters.enhanceHouseBlueprint(blueprint, data.basePos());

        // pre-flight: if any material is short, go gather that first (BuildTask is resumable)
        Task shortfall = materialsShortfallTask(brain, blueprint);
        if (shortfall != null) {
            return shortfall;
        }

        BuildTask build = new BuildTask(data.basePos(), blueprint);
        return new SequenceTask(List.of(
                build,
                new RecordWorldTask(() -> {
                    if (buildMissingCount(brain, data.basePos(), blueprint) == 0) {
                        WorldData.get().houseBuilt = true;
                        WorldData.get().touch();
                    }
                })));
    }

    /** Estimates material needs vs inventory (plus base storage); returns a gather task for the biggest gap. */
    private static Task materialsShortfallTask(BotBrain brain, List<Blueprint.Placement> blueprint) {
        ServerPlayer player = brain.player();
        Map<String, Integer> needed = new LinkedHashMap<>();
        Map<String, List<Item>> acceptableByKey = new LinkedHashMap<>();
        for (Blueprint.Placement p : blueprint) {
            if (p.scaffold()) continue;
            // pick the acceptable item we already hold most of (or the first)
            Item chosen = null;
            int chosenCount = -1;
            for (Item item : p.acceptable()) {
                int c = InventoryUtil.countItem(player, item);
                if (c > chosenCount) {
                    chosenCount = c;
                    chosen = item;
                }
            }
            if (chosen == null) continue;
            String id = Ids.idOf(chosen);
            needed.merge(id, 1, Integer::sum);
            acceptableByKey.putIfAbsent(id, p.acceptable());
        }
        String worstId = null;
        int worstGap = 0;
        for (Map.Entry<String, Integer> e : needed.entrySet()) {
            int have = InventoryUtil.countItem(player, Ids.item(e.getKey()));
            int gap = e.getValue() - have;
            if (gap > worstGap) {
                worstGap = gap;
                worstId = e.getKey();
            }
        }
        if (worstId == null) {
            return null;
        }
        brain.logDebug("build shortfall: need +" + worstGap + " " + worstId + " before building");
        return gatherMissingTask(brain, worstId, worstGap);
    }

    static Task gatherMissingTask(BotBrain brain, String itemId, int gap) {
        ServerPlayer player = brain.player();
        String path = itemId.contains(":") ? itemId.substring(itemId.indexOf(':') + 1) : itemId;
        if (path.contains("planks") || itemsByTagContains("minecraft:planks", itemId)) {
            return ensurePlanks(brain, Math.min(64, gap + 8));
        }
        if (path.contains("log") || path.contains("wood")) {
            return new MineUntilTask(
                    () -> BlockUtil.findLowest(player.level(), player.blockPosition(), 28, BlockUtil::isLog),
                    () -> InventoryUtil.countTag(player, Ids.itemTag("minecraft:logs")) >= gap, gap + 4);
        }
        if (path.contains("cobble") || path.contains("stone")) {
            return ensureCobble(brain, Math.min(64, gap));
        }
        if (path.contains("glass")) {
            return new SequenceTask(List.of(
                    new MineUntilTask(
                            () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                                    s -> s.getBlock() == Blocks.SAND || s.getBlock() == Blocks.RED_SAND),
                            () -> InventoryUtil.countItem(player, Items.SAND) + InventoryUtil.countItem(player, Items.RED_SAND) >= gap, gap + 4),
                    ensureFurnacePlaced(brain),
                    new SmeltTask("minecraft:sand", Math.min(64, gap))));
        }
        if (path.contains("dirt")) {
            return new MineUntilTask(
                    () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 20,
                            s -> s.getBlock() == Blocks.DIRT || s.getBlock() == Blocks.GRASS_BLOCK || s.getBlock() == Blocks.COARSE_DIRT),
                    () -> InventoryUtil.countItem(player, Items.DIRT) >= gap, gap + 4);
        }
        if (path.contains("bed")) {
            return ensureBed(brain);
        }
        if (path.contains("torch")) {
            return ensureTorches(brain);
        }
        if (path.contains("chest")) {
            return new SequenceTask(List.of(ensurePlanks(brain, 8), new CraftTask("minecraft:chest", 2)));
        }
        if (path.contains("furnace")) {
            return ensureFurnacePlaced(brain);
        }
        if (path.contains("door")) {
            return new SequenceTask(List.of(ensurePlanks(brain, 4), new CraftTask(itemId, 1)));
        }
        if (path.contains("slab")) {
            String plankId = path.replace("_slab", "");
            return new SequenceTask(List.of(
                    ensurePlanks(brain, Math.min(64, (gap + 1) / 2 + 2)),
                    new CraftTask(itemId.equals("minecraft:oak_slab") ? itemId : "minecraft:" + plankId + "_slab", Math.min(64, gap))));
        }
        // generic fallback: mine that block type if it exists in the world, else try crafting it
        final String wantedId = itemId;
        return new SequenceTask(List.of(
                new MineUntilTask(
                        () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 28,
                                s -> dev.botcraft.ai.BlockUtil.blockId(s).equals(wantedId)),
                        () -> InventoryUtil.countItem(player, Ids.item(wantedId)) >= Math.min(64, gap), Math.min(64, gap) + 4),
                new CraftTask(itemId, Math.min(64, gap))), false);
    }

    private static boolean itemsByTagContains(String tagId, String itemId) {
        return Blueprint.itemsByTag(tagId).stream().anyMatch(i -> Ids.idOf(i).equals(itemId));
    }

    private static int buildMissingCount(BotBrain brain, BlockPos origin, List<Blueprint.Placement> blueprint) {
        int missing = 0;
        for (Blueprint.Placement p : blueprint) {
            if (p.scaffold()) continue;
            if (!PlaceTask.isDesired(brain.player(), origin.offset(p.rel()), p.acceptable())) {
                missing++;
            }
        }
        return missing;
    }

    /** Tiny task that runs a world-state mutation once. */
    static final class RecordWorldTask extends BaseTask {
        private final Runnable action;

        RecordWorldTask(Runnable action) {
            super(5, true);
            this.action = action;
        }

        @Override
        protected Result tickInternal(BotBrain brain) {
            action.run();
            return Result.SUCCESS;
        }
    }

    private static Task builderGatherFallback(BotBrain brain) {
        // help keep the team stocked
        return ensurePlanks(brain, 24);
    }

    private static Task farmerWork(BotBrain brain) {
        WorldData data = WorldData.get();
        if (!BotCraft.config.allowFarming) {
            return ensureFood(brain);
        }
        if (data.basePos() != null && data.farmPos() == null) {
            BlockPos farm = data.basePos().offset(9, 0, -2);
            data.farmPos = Ids.posToString(farm);
            data.touch();
        }
        if (data.farmPos() == null) {
            return ensureFood(brain);
        }
        BlockPos farm = data.farmPos();
        if (!data.farmBuilt) {
            return new SequenceTask(List.of(
                    ensureSeeds(brain, 16),
                    ensureHoe(brain),
                    new FarmTask(farm, FarmTask.Mode.SETUP, bestSeedItem(brain)),
                    new RecordWorldTask(() -> {
                        WorldData.get().farmBuilt = true;
                        WorldData.get().touch();
                    })), false);
        }
        // loop: harvest ripe crops, tend gaps, tend animals, top up food stores
        List<Task> cycle = new ArrayList<>();
        cycle.add(new FarmTask(farm, FarmTask.Mode.HARVEST, bestSeedItem(brain)));
        cycle.add(new AnimalCareTask(farm));
        cycle.add(new FarmTask(farm, FarmTask.Mode.TEND, bestSeedItem(brain)));
        Task periodic = ModAdapters.periodicTask(brain);
        if (periodic != null) {
            cycle.add(0, periodic);
        }
        return new SequenceTask(cycle, false);
    }

    private static Task farmTask(BotBrain brain, FarmTask.Mode mode) {
        BlockPos farm = WorldData.get().farmPos();
        if (farm == null) {
            return ensureFood(brain);
        }
        return new FarmTask(farm, mode, bestSeedItem(brain));
    }

    private static String bestSeedItem(BotBrain brain) {
        ServerPlayer player = brain.player();
        String[] seeds = {"minecraft:wheat_seeds", "minecraft:beetroot_seeds", "minecraft:melon_seeds",
                "minecraft:pumpkin_seeds", "minecraft:carrot", "minecraft:potato"};
        String best = "minecraft:wheat_seeds";
        int bestCount = -1;
        for (String id : seeds) {
            int c = InventoryUtil.countItem(player, Ids.item(id));
            if (c > bestCount) {
                bestCount = c;
                best = id;
            }
        }
        return best;
    }

    private static Task ensureSeeds(BotBrain brain, int wanted) {
        ServerPlayer player = brain.player();
        return new MineUntilTask(
                () -> BlockUtil.findNearest(player.level(), player.blockPosition(), 24,
                        s -> BlockUtil.blockId(s).contains("short_grass")
                                || BlockUtil.blockId(s).contains("tall_grass")
                                || s.getBlock() instanceof net.minecraft.world.level.block.BushBlock),
                () -> {
                    int total = 0;
                    for (String id : List.of("minecraft:wheat_seeds", "minecraft:beetroot_seeds",
                            "minecraft:melon_seeds", "minecraft:pumpkin_seeds", "minecraft:carrot", "minecraft:potato")) {
                        total += InventoryUtil.countItem(player, Ids.item(id));
                    }
                    return total >= wanted;
                }, wanted + 8);
    }

    private static Task ensureHoe(BotBrain brain) {
        ServerPlayer player = brain.player();
        if (InventoryUtil.findSlot(player, InventoryUtil::isHoe) >= 0) {
            return new IdleTask(1);
        }
        return new SequenceTask(List.of(
                ensurePlanks(brain, 2),
                new CraftTask("minecraft:stick", 2),
                new CraftTask("minecraft:wooden_hoe", 1)));
    }

    private static Task gathererWork(BotBrain brain) {
        ServerPlayer player = brain.player();
        int free = InventoryUtil.freeSlots(player);
        Task deposit = (free < 7) ? depositTask(brain) : null;
        if (deposit != null) {
            return deposit;
        }
        // rotate: wood -> stone -> food -> wood...
        long cycle = (brain.player().tickCount / 7200) % 3;
        return switch ((int) cycle) {
            case 0 -> ensurePlanks(brain, 24);
            case 1 -> ensureCobble(brain, 32);
            default -> ensureFood(brain);
        };
    }

    private static Task adventurerWork(BotBrain brain) {
        // periodic mod work first
        Task periodic = ModAdapters.periodicTask(brain);
        if (periodic != null && brain.player().tickCount % 3 == 0) {
            return periodic;
        }
        // opportunistic village loot once in a while
        if (WorldData.get().stage >= WorldData.STAGE_SETTLE && brain.player().tickCount % 14400 < 20) {
            BlockPos village = Platform.get().locateStructure((ServerLevel) brain.player().level(),
                    "minecraft:village_plains", brain.player().blockPosition()).orElse(null);
            if (village != null) {
                return new SequenceTask(List.of(
                        new NavTask(village, Navigator.Options.WALK, 3.0, 600),
                        new IdleTask(20)), false);
            }
        }
        return exploreTask(brain);
    }

    static Task exploreTask(BotBrain brain) {
        ServerPlayer player = brain.player();
        WorldData.BotRecord record = brain.record();
        record.exploreRadius = Math.min(400, record.exploreRadius + 20);
        WorldData.get().touch();
        BlockPos centre = WorldData.get().basePos();
        if (centre == null) {
            centre = Platform.get().sharedSpawnPos(player.level().getServer().overworld());
        }
        double ang = (brain.player().tickCount * 0.0007) + Math.abs(brain.name().hashCode()) % 628 / 100.0;
        int tx = centre.getX() + (int) (Math.cos(ang) * record.exploreRadius);
        int tz = centre.getZ() + (int) (Math.sin(ang) * record.exploreRadius);
        // NOTE: groundY on an ungenerated chunk returns the world bottom; the
        // navigator snaps Y to standable ground anyway, so aim at feet level.
        int ty = player.blockPosition().getY();
        if (player.level().hasChunkAt(tx, tz)) {
            int gy = BlockUtil.groundY(player.level(), tx, tz);
            if (gy > ty - 24 && gy < ty + 24) {
                ty = gy;
            }
        }
        BlockPos target = new BlockPos(tx, ty, tz);
        return new NavTask(target, Navigator.Options.WALK, 3.0, 600);
    }

    // ---------- helpers ----------

    static boolean isDesignated(BotBrain brain, int configIndex) {
        if (BotCraft.config == null) {
            return false;
        }
        return brain.name().equals(BotCraft.config.nameForIndex(configIndex));
    }

    /**
     * Finds the nearest living entity whose type id is in {@code typeIds}
     * (e.g. "minecraft:blaze"). Type ids — not entity classes — so this works
     * unchanged when entity classes move packages between versions.
     */
    static Entity findEntityNearest(ServerPlayer player, double range, String... typeIds) {
        java.util.Set<String> wanted = java.util.Set.of(typeIds);
        AABB box = player.getBoundingBox().expandTowards(range, range * 0.7, range);
        List<LivingEntity> found = player.level().getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && wanted.contains(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()));
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : found) {
            double d = e.distanceToSqr(player);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }
}
