package dev.botcraft.command;

import dev.botcraft.platform.Platform;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.botcraft.BotCraft;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.bot.BotManager;
import dev.botcraft.config.BotConfig;
import dev.botcraft.modcompat.ModAdapters;
import dev.botcraft.world.WorldData;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/**
 * /botcraft administration: inspect bots, change how many there are, give a
 * bot a manual job, or just watch the team progression. Everything also works
 * hands-off from config/botcraft.json — these commands are for poking it.
 */
public final class BotCraftCommand {
    private BotCraftCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // NOTE: permission is enforced inside each handler (Platform.hasCommandPermission)
        // because 26.x rejects raw Brigadier predicates in .requires(...).
        var botcraftRoot = dispatcher.register(Commands.literal("botcraft")
                .then(Commands.literal("status").executes(BotCraftCommand::status))
                .then(Commands.literal("stage").executes(BotCraftCommand::stage))
                .then(Commands.literal("reload").executes(ctx -> {
                    if (!allowed(ctx)) return 0;
                    BotCraft.config = BotConfig.load();
                    BotManager.applyConfigPopulation();
                    return success(ctx, "config reloaded, botCount=" + BotCraft.config.botCount);
                }))
                .then(Commands.literal("setcount")
                        .then(Commands.argument("count", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> {
                                    if (!allowed(ctx)) return 0;
                                    int n = Math.max(0, Math.min(10, parseInt(ctx, "count", BotCraft.config.botCount)));
                                    BotCraft.config.botCount = n;
                                    BotCraft.config.save();
                                    BotManager.applyConfigPopulation();
                                    return success(ctx, "bot count set to " + n + " (saved to config)");
                                })))
                .then(Commands.literal("spawn")
                        .then(Commands.argument("name", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> {
                                    if (!allowed(ctx)) return 0;
                                    String name = ctx.getArgument("name", String.class);
                                    boolean added = BotManager.requestSpawn(name);
                                    return success(ctx, added ? "spawning " + name : name + " is already queued/alive");
                                }))
                        .executes(ctx -> {
                            if (!allowed(ctx)) return 0;
                            for (int i = 0; i < 10; i++) {
                                String name = BotCraft.config.nameForIndex(i);
                                if (BotManager.botByName(name) == null) {
                                    BotManager.requestSpawn(name);
                                    return success(ctx, "spawning " + name);
                                }
                            }
                            return success(ctx, "all configured bot names are in use");
                        }))
                .then(Commands.literal("despawn")
                        .then(Commands.argument("name", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> {
                                    if (!allowed(ctx)) return 0;
                                    String name = ctx.getArgument("name", String.class);
                                    if (name.equalsIgnoreCase("all")) {
                                        int n = 0;
                                        for (BotBrain b : BotManager.allBots()) {
                                            if (BotManager.despawn(b.id())) n++;
                                        }
                                        return success(ctx, "despawned " + n + " bots");
                                    }
                                    BotBrain brain = BotManager.botByName(name);
                                    if (brain == null) {
                                        return success(ctx, "no such bot: " + name);
                                    }
                                    BotManager.despawn(brain.id());
                                    return success(ctx, "despawned " + name);
                                })))
                .then(Commands.literal("task")
                        .then(Commands.argument("bot", dev.botcraft.platform.Platform.get().wordArgument())
                                .then(Commands.argument("task", dev.botcraft.platform.Platform.get().wordArgument())
                                        .executes(ctx -> setTask(ctx, null))
                                        .then(Commands.argument("x", dev.botcraft.platform.Platform.get().wordArgument())
                                                .then(Commands.argument("y", dev.botcraft.platform.Platform.get().wordArgument())
                                                        .then(Commands.argument("z", dev.botcraft.platform.Platform.get().wordArgument())
                                                                .executes(ctx -> setTask(ctx, null)))))))
                .then(Commands.literal("goto")
                        .then(Commands.argument("bot", dev.botcraft.platform.Platform.get().wordArgument())
                                .then(Commands.argument("x", dev.botcraft.platform.Platform.get().wordArgument())
                                        .then(Commands.argument("y", dev.botcraft.platform.Platform.get().wordArgument())
                                                .then(Commands.argument("z", dev.botcraft.platform.Platform.get().wordArgument())
                                                        .executes(ctx -> setTask(ctx, "goto")))))))
                .then(Commands.literal("clear")
                        .then(Commands.argument("bot", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> {
                                    if (!allowed(ctx)) return 0;
                                    BotBrain brain = BotManager.botByName(ctx.getArgument("bot", String.class));
                                    if (brain == null) return success(ctx, "no such bot");
                                    brain.clearManualTask();
                                    return success(ctx, brain.name() + " is autonomous again");
                                })))
                .then(Commands.literal("tp")
                        .then(Commands.argument("bot", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> {
                                    if (!allowed(ctx)) return 0;
                                    BotBrain brain = BotManager.botByName(ctx.getArgument("bot", String.class));
                                    if (brain == null) return success(ctx, "no such bot");
                                    if (!(ctx.getSource().getEntity() instanceof ServerPlayer sender)) {
                                        return success(ctx, "tp needs a player executor");
                                    }
                                    ServerPlayer bot = brain.player();
                                    dev.botcraft.platform.Platform.get().snapBot(bot, sender.getX(), sender.getY(), sender.getZ(), sender.getYRot(), sender.getXRot());
                                    bot.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                                    return success(ctx, brain.name() + " teleported to you");
                                })))));

        // /botcraft tell <bots> <task> [x y z]  and  /botcraft tell <bots> say <message...>
        // <bots> = name | name,name | all | * | count (3) | range (2-4, 1-based config order)
        // (nested under /botcraft because vanilla already owns bare /tell = whisper)
        botcraftRoot.addChild(Commands.literal("tell")
                .then(Commands.argument("bots", dev.botcraft.platform.Platform.get().stringArgument())
                        .then(Commands.literal("say")
                                .then(Commands.argument("message", dev.botcraft.platform.Platform.get().greedyStringArgument())
                                        .executes(BotCraftCommand::tellSay)))
                        .then(Commands.argument("task", dev.botcraft.platform.Platform.get().wordArgument())
                                .executes(ctx -> tell(ctx, null))
                                .then(Commands.argument("x", dev.botcraft.platform.Platform.get().wordArgument())
                                        .then(Commands.argument("y", dev.botcraft.platform.Platform.get().wordArgument())
                                                .then(Commands.argument("z", dev.botcraft.platform.Platform.get().wordArgument())
                                                        .executes(ctx -> tell(ctx, "goto")))))))
                .build());
    }

    /** /tell handler: assigns a manual task to every bot matched by the selector. */
    private static int tell(CommandContext<CommandSourceStack> ctx, String forcedTask) {
        if (!allowed(ctx)) return 0;
        String spec = ctx.getArgument("bots", String.class);
        String task = forcedTask != null ? forcedTask : ctx.getArgument("task", String.class);
        java.util.List<BotBrain> targets = BotManager.resolveBotSpec(spec);
        if (targets.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("[BotCraft] no alive bots match '" + spec
                    + "' (try: all, a name, Ada,Babbage, a count like 3, or a range like 2-4)"));
            return 0;
        }
        BlockPos target = null;
        if (task.equalsIgnoreCase("goto")) {
            BotBrain first = targets.get(0);
            int x = parseInt(ctx, "x", (int) first.player().getX());
            int y = parseInt(ctx, "y", (int) first.player().getY());
            int z = parseInt(ctx, "z", (int) first.player().getZ());
            target = new BlockPos(x, y, z);
        }
        StringBuilder names = new StringBuilder();
        for (BotBrain brain : targets) {
            if (task.equalsIgnoreCase("clear")) {
                brain.clearManualTask();
            } else {
                brain.forceManualTask(task, target);
            }
            if (!names.isEmpty()) names.append(", ");
            names.append(brain.name());
        }
        return success(ctx, "told " + targets.size() + " bot(s) [" + names + "] to "
                + (task.equalsIgnoreCase("clear") ? "be autonomous again" : task)
                + (target != null ? " @" + target.getX() + "," + target.getY() + "," + target.getZ() : ""));
    }

    /** /tell <bots> say <message>: the bots speak in chat. */
    private static int tellSay(CommandContext<CommandSourceStack> ctx) {
        if (!allowed(ctx)) return 0;
        String spec = ctx.getArgument("bots", String.class);
        String message = ctx.getArgument("message", String.class);
        java.util.List<BotBrain> targets = BotManager.resolveBotSpec(spec);
        if (targets.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("[BotCraft] no alive bots match '" + spec + "'"));
            return 0;
        }
        for (BotBrain brain : targets) {
            ctx.getSource().getServer().sendSystemMessage(
                    Component.literal("<" + brain.name() + "> " + message));
        }
        return success(ctx, targets.size() + " bot(s) said: " + message);
    }

    private static int parseInt(CommandContext<CommandSourceStack> ctx, String name, int fallback) {
        try {
            return Integer.parseInt(StringArgumentType.getString(ctx, name));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean allowed(CommandContext<CommandSourceStack> ctx) {
        if (dev.botcraft.platform.Platform.get().hasCommandPermission(ctx.getSource(), 2)) {
            return true;
        }
        ctx.getSource().sendFailure(Component.literal("[BotCraft] you need operator permission (level 2+) for this command"));
        return false;
    }

    private static int setTask(CommandContext<CommandSourceStack> ctx, String forcedTask) {
        if (!allowed(ctx)) return 0;
        String botName = ctx.getArgument("bot", String.class);
        BotBrain brain = BotManager.botByName(botName);
        if (brain == null) {
            return success(ctx, "no such bot: " + botName);
        }
        String task = forcedTask != null ? forcedTask : ctx.getArgument("task", String.class);
        BlockPos target = null;
        try {
            int x = parseInt(ctx, "x", (int) brain.player().getX());
            int y = parseInt(ctx, "y", (int) brain.player().getY());
            int z = parseInt(ctx, "z", (int) brain.player().getZ());
            target = new BlockPos(x, y, z);
        } catch (Exception ignored) {
        }
        brain.forceManualTask(task, target);
        return success(ctx, brain.name() + " -> " + task + (target != null ? " @" + target.getX() + "," + target.getY() + "," + target.getZ() : ""));
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        if (!allowed(ctx)) return 0;
        StringBuilder sb = new StringBuilder();
        sb.append("BotCraft: ").append(BotManager.aliveCount()).append(" bots alive, config count ")
                .append(BotCraft.config.botCount).append(", stage ").append(WorldData.stageName(WorldData.get().stage)).append("\n");
        for (BotBrain b : BotManager.allBots()) {
            ServerPlayer p = b.player();
            sb.append(" - ").append(b.name())
                    .append(" [").append(b.role().name().toLowerCase()).append("]")
                    .append(" hp=").append((int) p.getHealth()).append("/").append((int) p.getMaxHealth())
                    .append(" food=").append(p.getFoodData().getFoodLevel())
                    .append(" @").append(p.blockPosition().getX()).append(",")
                    .append(p.blockPosition().getY()).append(",")
                    .append(p.blockPosition().getZ())
                    .append(" (").append(Platform.get().dimensionIdString(p.level())).append(")")
                    .append(": ").append(b.status())
                    .append("\n");
        }
        return success(ctx, sb.toString());
    }

    private static int stage(CommandContext<CommandSourceStack> ctx) {
        if (!allowed(ctx)) return 0;
        WorldData d = WorldData.get();
        String msg = "stage=" + WorldData.stageName(d.stage)
                + ", houseBuilt=" + d.houseBuilt
                + ", farmBuilt=" + d.farmBuilt
                + ", animalPenBuilt=" + d.animalPenBuilt
                + ", createPowerBuilt=" + d.createPowerBuilt
                + ", dragonDefeated=" + d.dragonDefeated
                + ", witherDefeated=" + d.witherDefeated
                + ", adapters=" + ModAdapters.describeActive();
        return success(ctx, msg);
    }

    private static int success(CommandContext<CommandSourceStack> ctx, String msg) {
        ctx.getSource().sendSuccess(() -> Component.literal("[BotCraft] " + msg), false);
        return 1;
    }
}
