package dev.botcraft.bot;

import dev.botcraft.BotCraft;
import dev.botcraft.ai.*;
import dev.botcraft.ai.task.*;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One bot's brain: owns its current task, urgent interrupts (eat / fight /
 * flee), anti-loop bookkeeping, and asks {@link Goals} for the next task
 * whenever it has nothing to do. Ticked from {@link BotPlayer#tick()} before
 * vanilla physics (doTick) runs later in the same server tick.
 */
public final class BotBrain {
    public enum Role {GATHERER, MINER, BUILDER, FARMER, ADVENTURER}

    private ServerPlayer player;
    private final BotControl control;
    private final Navigator navigator;
    private final Role role;

    private Task current;
    private String status = "spawning";
    private String manualTaskName;
    private BlockPos manualTarget;

    private long lastDecisionTick;
    private int failStreak;
    private String lastFailedTask;

    // mining scratch state (Mining util)
    private BlockPos minePos;
    private float mineProgress;
    private int mineTicks;

    private long urgentCooldownUntil;

    // ---- chat personality ----
    private String lastSpokenCategory;
    private int lastSpokeTick = -100000;
    private int sayCounter;

    private static final Map<String, List<String>> PHRASES = Map.ofEntries(
            Map.entry("mining", List.of("Mining some blocks", "Digging away", "Working on this rock")),
            Map.entry("gathering", List.of("Gathering supplies", "Chopping wood and picking things up", "Stocking up on resources")),
            Map.entry("crafting", List.of("Crafting some gear", "Putting the crafting table to work", "Making something useful")),
            Map.entry("building", List.of("Building at the base", "Working on the house", "Raising some walls")),
            Map.entry("strip mining", List.of("Digging a tunnel, eyes open for ore", "Strip mining for valuables", "Tunnelling deep")),
            Map.entry("farming", List.of("Tending the farm", "Checking the crops", "Farm work time")),
            Map.entry("animals", List.of("Looking after the animals", "Feeding the livestock")),
            Map.entry("fighting", List.of("Fighting!", "Hostiles nearby — engaging", "Defending the area")),
            Map.entry("travelling", List.of("Heading out to explore", "On my way", "Travelling to check something out")),
            Map.entry("sleeping", List.of("Heading to bed", "Time to sleep", "Calling it a night")),
            Map.entry("storing loot", List.of("Storing loot at the base", "Dropping off what I found")),
            Map.entry("smelting", List.of("Smelting ore", "Working the furnace")),
            Map.entry("eating", List.of("Grabbing a bite", "Time for a snack")),
            Map.entry("taking a breather", List.of("Taking a breather", "Catching my breath")),
            Map.entry("making obsidian", List.of("Making obsidian", "Careful with the lava...")),
            Map.entry("scouting for a base spot", List.of("Scouting for a good base spot")),
            Map.entry("searching for the end portal", List.of("Searching the stronghold for the portal", "Hunting for the end portal room")),
            Map.entry("working", List.of("Working on something", "On it"))
    );

    /** Broadcasts a chat line as this bot (subject to caller throttling). */
    public void say(String text) {
        BotManager.broadcastBotChat(name(), text);
    }

    private void announceTask(Task task) {
        if (BotCraft.config == null || !BotCraft.config.chattyBots || task == null) {
            return;
        }
        String category = categoryOf(task);
        int now = player.tickCount;
        if (category.equals(lastSpokenCategory) || now - lastSpokeTick < 900) {
            return;
        }
        List<String> options = PHRASES.getOrDefault(category, PHRASES.get("working"));
        String phrase = options.get(Math.floorMod(name().hashCode() + sayCounter++ * 31, options.size()));
        say(phrase);
        lastSpokenCategory = category;
        lastSpokeTick = now;
    }

    private static String categoryOf(Task task) {
        String name = task instanceof SequenceTask seq ? seq.currentStepName() : task.name();
        return switch (name) {
            case "mine" -> "mining";
            case "gather", "collect" -> "gathering";
            case "craft" -> "crafting";
            case "build", "place" -> "building";
            case "strip-mine" -> "strip mining";
            case "farm-setup", "farm-harvest", "farm-tend" -> "farming";
            case "animals" -> "animals";
            case "combat", "boss fight" -> "fighting";
            case "travel", "portal", "dimension-travel" -> "travelling";
            case "sleep" -> "sleeping";
            case "storage" -> "storing loot";
            case "smelt" -> "smelting";
            case "eat" -> "eating";
            case "idle" -> "taking a breather";
            case "obsidian" -> "making obsidian";
            case "find-base" -> "scouting for a base spot";
            case "end-portal" -> "searching for the end portal";
            default -> "working";
        };
    }

    public BotBrain(ServerPlayer player, Role role) {
        this.player = player;
        this.role = role;
        this.control = (BotControl) player;
        this.navigator = new Navigator(this);
    }

    public ServerPlayer player() {
        return player;
    }

    public BotControl control() {
        return control;
    }

    public Navigator navigator() {
        return navigator;
    }

    public Role role() {
        return role;
    }

    public UUID id() {
        return player.getUUID();
    }

    public String name() {
        return player.getScoreboardName();
    }

    public WorldData.BotRecord record() {
        return WorldData.get().recordFor(player.getUUID(), name());
    }

    public String status() {
        return current == null ? status : current.name() + ": " + status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Task currentTask() {
        return current;
    }

    public int failStreak() {
        return failStreak;
    }

    public void logDebug(String msg) {
        if (BotCraft.config != null && BotCraft.config.debug) {
            BotCraft.LOGGER.info("[BotCraft] {}: {}", name(), msg);
        }
    }

    // ---- mining scratch (used by Mining util) ----

    public boolean minePosEquals(BlockPos pos) {
        return minePos != null && minePos.equals(pos);
    }

    public void setMinePos(BlockPos pos) {
        this.minePos = pos.immutable();
    }

    public int mineTicks() {
        return mineTicks;
    }

    public void incMineTicks() {
        mineTicks++;
    }

    public float addMineProgress(float delta) {
        mineProgress += delta;
        return mineProgress;
    }

    public void clearMineProgress() {
        minePos = null;
        mineProgress = 0f;
        mineTicks = 0;
    }

    public void recordMined() {
        WorldData.BotRecord r = record();
        r.blocksMined++;
        if (r.blocksMined % 25 == 0) {
            WorldData.get().touch();
        }
    }

    // ---- task control ----

    public void setPlayer(ServerPlayer newPlayer) {
        this.player = newPlayer;
        navigator.stop();
        current = null;
        clearMineProgress();
    }

    public void setTask(Task task) {
        if (current != null) {
            try {
                current.stop(this);
            } catch (Throwable ignored) {
            }
        }
        current = task;
        navigator.stop();
        clearMineProgress();
        if (task != null) {
            logDebug("new task: " + task.name());
            announceTask(task);
        }
    }

    public void forceManualTask(String taskName, BlockPos target) {
        this.manualTaskName = taskName;
        this.manualTarget = target;
        // brain.decide() will pick it up on next cycle; force immediate re-decide
        this.lastDecisionTick = 0;
        if (current != null) {
            setTask(null);
        }
    }

    public void clearManualTask() {
        this.manualTaskName = null;
        this.manualTarget = null;
        if (current != null) {
            setTask(null);
        }
    }

    public String manualTaskName() {
        return manualTaskName;
    }

    public BlockPos manualTarget() {
        return manualTarget;
    }

    /** Called every server tick from BotPlayer.tick (before physics). */
    public void tick() {
        if (player.isDeadOrDying() || player.isRemoved()) {
            return;
        }
        long now = player.tickCount;
        handleUrgents(now);
        if (current != null) {
            Task.Result r;
            try {
                r = current.tick(this);
            } catch (Throwable t) {
                BotCraft.LOGGER.error("[BotCraft] {} task {} errored: {}", name(), current.name(), t.toString());
                r = Task.Result.FAIL;
            }
            if (r == Task.Result.FAIL) {
                if (current.name().equals(lastFailedTask)) {
                    failStreak++;
                } else {
                    failStreak = 1;
                    lastFailedTask = current.name();
                }
                setTask(null);
            } else if (r == Task.Result.SUCCESS) {
                failStreak = 0;
                lastFailedTask = null;
                setTask(null);
            }
        }
        if (current == null && now - lastDecisionTick >= decisionDelay()) {
            lastDecisionTick = now;
            try {
                Task next = Goals.plan(this);
                setTask(next != null ? next : new IdleTask(5));
            } catch (Throwable t) {
                BotCraft.LOGGER.error("[BotCraft] {} planner errored: {}", name(), t.toString());
                setTask(new IdleTask(10));
            }
        }
    }

    private int decisionDelay() {
        // stagger decisions so 10 bots never scan the world on the same tick
        return 15 + (Math.abs(name().hashCode()) % 25);
    }

    private void handleUrgents(long now) {
        if (now < urgentCooldownUntil || player.isSleeping()) {
            return;
        }
        int hunger = player.getFoodData().getFoodLevel();
        float health = player.getHealth();
        float maxHealth = player.getMaxHealth();

        // hostile right on top of us?
        Entity hostile = CombatTask.nearestHostile(player, 3.5);
        boolean wantsFight = hostile != null && BotCraft.config.allowCombat;
        if (wantsFight && health < maxHealth * 0.35f && InventoryUtil.hasFood(player) && hunger <= 10) {
            // hurt and hungry: eat first, fight after (unless about to die)
            urgentCooldownUntil = now + 40;
            setTask(new SequenceTask(java.util.List.of(new EatTask(), CombatTask.huntNearest(18))));
            return;
        }
        if (wantsFight && !(current instanceof CombatTask) && !(current instanceof SleepTask)) {
            boolean armed = InventoryUtil.findSlot(player, InventoryUtil::isWeapon) >= 0
                    || InventoryUtil.findSlot(player, InventoryUtil::isAxe) >= 0;
            if (armed && health > 6) {
                urgentCooldownUntil = now + 30;
                setTask(CombatTask.huntNearest(14));
                return;
            }
            if (health <= 6) {
                // flee: run away from the hostile
                urgentCooldownUntil = now + 60;
                BlockPos away = player.blockPosition().offset(
                        (int) Math.signum(player.getX() - hostile.getX()) * 10,
                        0,
                        (int) Math.signum(player.getZ() - hostile.getZ()) * 10);
                setTask(new NavTask(away, Navigator.Options.WALK));
                return;
            }
        }
        if (hunger <= 6 && InventoryUtil.hasFood(player) && !(current instanceof EatTask) && !(current instanceof CombatTask)) {
            urgentCooldownUntil = now + 40;
            setTask(new EatTask());
        }
    }
}
