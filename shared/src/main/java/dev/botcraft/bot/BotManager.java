package dev.botcraft.bot;

import com.mojang.authlib.GameProfile;
import dev.botcraft.BotCraft;
import dev.botcraft.ai.Goals;
import dev.botcraft.config.BotConfig;
import dev.botcraft.modcompat.ModAdapters;
import dev.botcraft.platform.Platform;
import dev.botcraft.util.Ids;
import dev.botcraft.util.SkinService;
import dev.botcraft.world.WorldData;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Owns the bot population: spawning (as real ServerPlayers in the PlayerList),
 * death/respawn, despawn, population reconciliation against the config, the
 * shared pathfinding budget, and periodic world-state flushing.
 */
public final class BotManager {
    private BotManager() {
    }

    private static MinecraftServer server;
    private static final Map<UUID, BotBrain> brains = new LinkedHashMap<>();
    private static final Set<UUID> keepInvRespawns = new HashSet<>();
    private static final Map<UUID, Long> errorLogAt = new HashMap<>();
    private static final Set<UUID> pendingRespawn = new LinkedHashSet<>();
    private static final Map<UUID, BlockPos> pendingSnaps = new HashMap<>();
    private static final Map<UUID, BlockPos> pendingExactSnaps = new HashMap<>();
    private static final Map<UUID, Long> respawnDueAt = new HashMap<>();
    private static final Deque<String> spawnQueue = new ArrayDeque<>();

    private static long tickCounter;
    private static int pathBudget;
    private static boolean shuttingDown;
    private static List<String> lastAppliedNames = new ArrayList<>();

    /** Deterministic UUID per bot name, stable across restarts (playerdata matches). */
    public static UUID uuidForName(String name) {
        return UUID.nameUUIDFromBytes(("BotCraft:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> snapshotNames() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            out.add(BotCraft.config.nameForIndex(i));
        }
        return out;
    }

    /** Broadcasts a chat line spoken by a bot ("<Ada> ..."). */
    public static void broadcastBotChat(String botName, String text) {
        if (server == null || text == null || text.isBlank()) {
            return;
        }
        try {
            server.getPlayerList().broadcastSystemMessage(Component.literal("<" + botName + "> " + text), false);
        } catch (Throwable t) {
            BotCraft.LOGGER.debug("[BotCraft] bot chat failed: {}", t.getMessage());
        }
    }

    /** Applies configured name colours via per-slot scoreboard teams (tab list + nameplates). */
    public static void applyNameColors() {
        if (server == null) {
            return;
        }
        try {
            var scoreboard = server.overworld().getScoreboard();
            for (BotBrain brain : brains.values()) {
                int idx = BotCraft.config.botNames.indexOf(brain.name());
                if (idx < 0) continue;
                String teamName = "bc" + idx;
                var team = scoreboard.getPlayerTeam(teamName);
                if (team == null) {
                    team = scoreboard.addPlayerTeam(teamName);
                }
                Platform.get().setTeamColor(team, BotCraft.config.colorNameForIndex(idx));
                if (!team.getPlayers().contains(brain.name())) {
                    scoreboard.addPlayerToTeam(brain.name(), team);
                }
            }
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] applying name colours failed: {}", t.getMessage());
        }
    }

    /**
     * Re-applies the current config to the living population: bot renames
     * (with playerdata migration), name colours, skin prefetch, population.
     * Used by /botcraft reload and by the pause-menu settings screen.
     */
    public static void applyFromConfig() {
        if (server == null) {
            return;
        }
        for (int i = 0; i < 10; i++) {
            String oldName = i < lastAppliedNames.size() ? lastAppliedNames.get(i) : null;
            String newName = BotCraft.config.nameForIndex(i);
            if (oldName == null || oldName.equals(newName)) {
                continue;
            }
            BotBrain oldBrain = botByName(oldName);
            if (oldBrain == null) {
                continue;
            }
            UUID oldId = oldBrain.id();
            UUID newId = uuidForName(newName);
            String role = oldBrain.role().name();
            String bed = oldBrain.record().bedPos;
            despawn(oldId); // saves playerdata
            Platform.get().copyPlayerData(server, oldId, newId);
            var rec = WorldData.get().recordFor(newId, newName);
            rec.role = role;
            rec.bedPos = bed;
            requestSpawn(newName);
            BotCraft.LOGGER.info("[BotCraft] renamed bot {} -> {} (playerdata migrated)", oldName, newName);
        }
        lastAppliedNames = snapshotNames();
        SkinService.prefetch(BotCraft.config.botSkins);
        applyNameColors();
        reconcilePopulation(false);
    }

    /** Loader-independent lifecycle entry points (wired up by each platform). */
    public static void handleServerStarted(MinecraftServer startedServer) {
        onServerStarted(startedServer);
    }

    public static void handleServerTick(MinecraftServer tickServer) {
        onServerTick(tickServer);
    }

    public static void handleServerStopping(MinecraftServer stoppingServer) {
        shutdown(stoppingServer);
    }

    private static void onServerStarted(MinecraftServer startedServer) {
        server = startedServer;
        shuttingDown = false;
        brains.clear();
        pendingRespawn.clear();
        respawnDueAt.clear();
        keepInvRespawns.clear();
        spawnQueue.clear();
        ModAdapters.reset();
        WorldData.load(startedServer);
        lastAppliedNames = snapshotNames();
        SkinService.prefetch(BotCraft.config.botSkins);
        BotCraft.LOGGER.info("[BotCraft] world loaded (stage: {}), mods present: {}",
                WorldData.stageName(WorldData.get().stage), Platform.get().detectedModCount());
        if (BotCraft.config.autoSpawn) {
            reconcilePopulation(true);
        }
    }

    private static void onServerTick(MinecraftServer tickServer) {
        if (shuttingDown || server == null) {
            return;
        }
        tickCounter++;
        pathBudget = BotCraft.config.pathfindingBudgetPerTick;

        processSpawns();
        processRespawns();
        processPendingSnaps();
        if (tickCounter % 100 == 0) {
            rescueVoidFalls();
        }

        // reconcile desired population every ~5 seconds (cheap)
        if (tickCounter % 100 == 0 && BotCraft.config.autoSpawn) {
            reconcilePopulation(false);
        }
        // flush world state every ~60 seconds if dirty
        if (tickCounter % 1200 == 0) {
            WorldData.get().flushIfDirty();
            persistPositions();
        }
    }

    private static void persistPositions() {
        for (BotBrain brain : brains.values()) {
            ServerPlayer p = brain.player();
            if (p == null || p.isRemoved()) continue;
            WorldData.BotRecord r = brain.record();
            r.lastKnownPos = Ids.posToString(p.blockPosition());
            r.lastDimension = Platform.get().dimensionIdString(p.level());
        }
        WorldData.get().touch();
    }

    /** Snaps freshly spawned bots to the surface once their chunk exists. */
    private static void processPendingSnaps() {
        if (pendingSnaps.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, BlockPos>> it = pendingSnaps.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, BlockPos> e = it.next();
            BotBrain brain = brains.get(e.getKey());
            if (brain == null || brain.player() == null || brain.player().isRemoved()) {
                it.remove();
                continue;
            }
            ServerPlayer player = brain.player();
            if (player.level() != server.overworld()) {
                it.remove();
                continue;
            }
            BlockPos target = e.getValue();
            if (!server.overworld().hasChunkAt(target)) {
                continue; // chunk still generating; try again next tick
            }
            int y = server.overworld().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                    target.getX(), target.getZ());
            if (y <= -60) {
                continue; // heightmap not meaningful yet
            }
            Platform.get().snapBot(player, target.getX() + 0.5, y + 0.1, target.getZ() + 0.5,
                    player.getYRot(), player.getXRot());
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            it.remove();
        }
        // exact-position snaps (respawns): retry until the target chunk exists.
        // This covers teleport-to-unloaded-chunk failures that leave a bot at (0,0,0).
        Iterator<Map.Entry<UUID, BlockPos>> it2 = pendingExactSnaps.entrySet().iterator();
        while (it2.hasNext()) {
            Map.Entry<UUID, BlockPos> e = it2.next();
            BotBrain brain = brains.get(e.getKey());
            if (brain == null || brain.player() == null || brain.player().isRemoved()) {
                it2.remove();
                continue;
            }
            ServerPlayer player = brain.player();
            BlockPos target = e.getValue();
            if (player.level() != server.overworld()) {
                continue; // dimension move still in flight
            }
            if (!server.overworld().hasChunkAt(target)) {
                continue;
            }
            Platform.get().snapBot(player, target.getX() + 0.5, target.getY() + 0.1, target.getZ() + 0.5,
                    player.getYRot(), player.getXRot());
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            it2.remove();
        }
    }

    /** Safety net: a bot that somehow ends up below bedrock gets lifted back to spawn. */
    private static void rescueVoidFalls() {
        for (BotBrain brain : brains.values()) {
            ServerPlayer p = brain.player();
            if (p == null || p.isRemoved() || p.isDeadOrDying()) {
                continue;
            }
            boolean atOrigin = p.blockPosition().equals(BlockPos.ZERO);
            boolean suffocating = false;
            if (!atOrigin && p.level() == server.overworld()) {
                var level = p.level();
                BlockPos feet = p.blockPosition();
                var feetState = level.getBlockState(feet);
                var headState = level.getBlockState(feet.above());
                suffocating = !feetState.getCollisionShape(level, feet).isEmpty()
                        && !headState.getCollisionShape(level, feet.above()).isEmpty()
                        && !dev.botcraft.ai.BlockUtil.isWater(level, feet);
            }
            if (atOrigin || suffocating || (p.level() == server.overworld() && p.getY() < -62)) {
                BlockPos spawn = Platform.get().sharedSpawnPos(server.overworld());
                BotCraft.LOGGER.warn("[BotCraft] {} is stuck at origin/inside blocks (y={}); rescuing to spawn", brain.name(), (int) p.getY());
                Platform.get().moveBot(p, server.overworld(), spawn.getX() + 0.5, spawn.getY() + 2.0, spawn.getZ() + 0.5, p.getYRot(), 0f);
                p.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                pendingSnaps.put(p.getUUID(), new BlockPos(spawn.getX(), 0, spawn.getZ()));
            }
        }
    }

    public static boolean consumePathBudget(int nodes) {
        if (pathBudget >= nodes) {
            pathBudget -= nodes;
            return true;
        }
        return false;
    }

    // ---- population ----

    private static void reconcilePopulation(boolean initial) {
        int wanted = Math.max(0, Math.min(10, BotCraft.config.botCount));
        // spawn missing
        for (int i = 0; i < wanted; i++) {
            String name = BotCraft.config.nameForIndex(i);
            UUID id = uuidForName(name);
            if (!brains.containsKey(id) && !pendingRespawn.contains(id) && !spawnQueue.contains(name)) {
                spawnQueue.add(name);
            }
        }
        // despawn extras (only when config shrank at runtime)
        if (!initial) {
            List<UUID> extras = new ArrayList<>();
            for (UUID id : brains.keySet()) {
                String name = nameForUuid(id);
                int idx = BotCraft.config.botNames.indexOf(name);
                if (idx < 0 || idx >= wanted) {
                    extras.add(id);
                }
            }
            for (UUID id : extras) {
                despawn(id);
            }
        }
    }

    private static String nameForUuid(UUID id) {
        BotBrain brain = brains.get(id);
        if (brain != null) {
            return brain.name();
        }
        for (String n : BotCraft.config.botNames) {
            if (uuidForName(n).equals(id)) {
                return n;
            }
        }
        // Bot_N names
        for (int i = 0; i < 64; i++) {
            String n = BotCraft.config.nameForIndex(i);
            if (uuidForName(n).equals(id)) {
                return n;
            }
        }
        return null;
    }

    private static void processSpawns() {
        if (spawnQueue.isEmpty()) {
            return;
        }
        // one spawn per 10 ticks keeps chunk loading spikes sane
        if (tickCounter % 10 != 0 && !spawnQueue.isEmpty() && brains.size() > 0) {
            return;
        }
        String name = spawnQueue.poll();
        if (name == null) {
            return;
        }
        UUID id = uuidForName(name);
        if (brains.containsKey(id)) {
            return;
        }
        try {
            spawnBot(name, id, false);
        } catch (Throwable t) {
            BotCraft.LOGGER.error("[BotCraft] failed to spawn bot {}: {}", name, t.toString());
        }
    }

    /** Applies the configured imported skin (if fetched) to a profile about to spawn. */
    private static void applyConfiguredSkin(GameProfile profile, String botName) {
        int slotIdx = BotCraft.config.botNames.indexOf(botName);
        String skinUser = BotCraft.config.skinForIndex(slotIdx);
        if (skinUser.isEmpty()) {
            return;
        }
        var tex = SkinService.textureValueFor(skinUser);
        if (tex.isPresent()) {
            try {
                Platform.get().applySkinTexture(profile, tex.get());
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] applying skin for {} failed: {}", botName, t.getMessage());
            }
        } else {
            SkinService.prefetch(List.of(skinUser));
        }
    }

    static BotBrain spawnBot(String name, UUID id, boolean isRespawn) {
        GameProfile profile = new GameProfile(id, name);
        applyConfiguredSkin(profile, name);
        ServerLevel overworld = server.overworld();
        boolean hadData = Platform.get().savedPlayerDataExists(server, id);
        ServerPlayer player = Platform.get().createBotPlayer(server, overworld, profile);
        Platform.get().placeBotPlayer(server, profile, player);

        BotBrain.Role role = roleForName(name);
        BotBrain brain = brains.get(id);
        if (brain == null) {
            brain = new BotBrain(player, role);
            brains.put(id, brain);
        } else {
            brain.setPlayer(player);
        }

        if (!hadData || player.blockPosition().equals(BlockPos.ZERO)) {
            // brand-new bot (or data failed to restore position): stand near world spawn,
            // spread out by index. Deferred: spawn chunks may not be generated yet at
            // SERVER_STARTED, and getHeight on an ungenerated chunk returns the world bottom.
            BlockPos spawn = Platform.get().sharedSpawnPos(overworld);
            int idx = Math.max(0, BotCraft.config.botNames.indexOf(name));
            int x = spawn.getX() + (idx % 5) * 2;
            int z = spawn.getZ() + (idx / 5) * 2;
            pendingSnaps.put(id, new BlockPos(x, 0, z));
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        }
        brain.record().name = name;
        WorldData.get().touch();
        applyNameColors();
        BotCraft.LOGGER.info("[BotCraft] {} joined the game as {} ({})", name, role.name().toLowerCase(), isRespawn ? "respawn" : "new");
        if (BotCraft.config.chattyBots) {
            brain.say("Hi! I'm here to help out.");
        }
        return brain;
    }

    private static BotBrain.Role roleForName(String name) {
        WorldData.BotRecord existing = WorldData.get().bots.get(uuidForName(name).toString());
        if (existing != null && existing.role != null) {
            try {
                return BotBrain.Role.valueOf(existing.role);
            } catch (Exception ignored) {
            }
        }
        int idx = Math.max(0, BotCraft.config.botNames.indexOf(name));
        BotBrain.Role role = switch (idx) {
            case 0 -> BotBrain.Role.BUILDER;
            case 1 -> BotBrain.Role.GATHERER;
            case 2 -> BotBrain.Role.MINER;
            case 3 -> BotBrain.Role.FARMER;
            default -> switch (idx % 4) {
                case 0 -> BotBrain.Role.GATHERER;
                case 1 -> BotBrain.Role.MINER;
                case 2 -> BotBrain.Role.FARMER;
                default -> BotBrain.Role.ADVENTURER;
            };
        };
        WorldData.get().recordFor(uuidForName(name), name).role = role.name();
        return role;
    }

    // ---- death / respawn ----

    /** Called from BotPlayer.die(). */
    public static void onBotDeath(ServerPlayer player) {
        UUID id = player.getUUID();
        BotBrain brain = brains.get(id);
        if (brain != null) {
            brain.record().deaths++;
            brain.setTask(null);
        }
        ModAdapters.onBotDeath(player);
        boolean keepInv = false;
        try {
            keepInv = Platform.get().keepInventoryEnabled((ServerLevel) player.level());
        } catch (Throwable ignored) {
        }
        if (keepInv) {
            keepInvRespawns.add(id);
        } else {
            keepInvRespawns.remove(id);
        }
        pendingRespawn.add(id);
        respawnDueAt.put(id, tickCounter + 40);
        if (brain != null) {
            BotCraft.LOGGER.info("[BotCraft] {} died ({} total deaths), respawning soon", brain.name(), brain.record().deaths);
            if (BotCraft.config.chattyBots) {
                broadcastBotChat(brain.name(), "Died! Respawning soon...");
            }
        }
    }

    private static void processRespawns() {
        if (pendingRespawn.isEmpty()) {
            return;
        }
        Iterator<UUID> it = pendingRespawn.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            long due = respawnDueAt.getOrDefault(id, 0L);
            if (tickCounter < due) {
                continue;
            }
            it.remove();
            respawnDueAt.remove(id);
            try {
                respawnBot(id);
            } catch (Throwable t) {
                BotCraft.LOGGER.error("[BotCraft] respawn failed for {}: {}", id, t.toString());
                // retry soon
                pendingRespawn.add(id);
                respawnDueAt.put(id, tickCounter + 100);
            }
        }
    }

    private static void respawnBot(UUID id) {
        BotBrain brain = brains.get(id);
        String name = brain != null ? brain.name() : nameForUuid(id);
        if (name == null) {
            return;
        }
        ServerPlayer old = brain != null ? brain.player() : server.getPlayerList().getPlayer(id);
        boolean keepInv = keepInvRespawns.remove(id);

        if (old != null) {
            try {
                server.getPlayerList().remove(old); // saves playerdata (inventory etc.)
            } catch (Throwable t) {
                BotCraft.LOGGER.warn("[BotCraft] removing dead bot {} failed: {}", name, t.getMessage());
            }
        }
        if (!keepInv) {
            // fresh playerdata: placeNewPlayer must not resurrect the corpse's save
            Platform.get().deleteSavedPlayerData(server, id);
        }
        // with keepInventory on, placeNewPlayer below loads the saved data back
        // (inventory/XP/hunger), and we heal before the first tick runs.

        GameProfile profile = new GameProfile(id, name);
        applyConfiguredSkin(profile, name);
        ServerPlayer fresh = Platform.get().createBotPlayer(server, server.overworld(), profile);
        Platform.get().placeBotPlayer(server, profile, fresh);
        if (brain == null) {
            brain = new BotBrain(fresh, roleForName(name));
            brains.put(id, brain);
        } else {
            brain.setPlayer(fresh);
        }

        fresh.setHealth(fresh.getMaxHealth());
        fresh.getFoodData().setFoodLevel(Math.max(10, fresh.getFoodData().getFoodLevel()));
        fresh.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        fresh.fallDistance = 0;

        // respawn at bed if one is recorded and still exists, else base, else world spawn
        BlockPos respawnPos = null;
        WorldData.BotRecord record = brain.record();
        BlockPos bed = Ids.posFromString(record.bedPos);
        if (bed != null && dev.botcraft.ai.BlockUtil.isBed(server.overworld().getBlockState(bed))) {
            respawnPos = bed.above();
        }
        if (respawnPos == null) {
            respawnPos = WorldData.get().basePos();
            if (respawnPos != null) respawnPos = respawnPos.above().above();
        }
        if (respawnPos == null) {
            respawnPos = Platform.get().sharedSpawnPos(server.overworld());
        }
        Platform.get().moveBot(fresh, server.overworld(),
                respawnPos.getX() + 0.5, respawnPos.getY() + 0.1, respawnPos.getZ() + 0.5, fresh.getYRot(), 0f);
        // belt-and-braces: keep retrying the exact snap until the chunk exists
        pendingExactSnaps.put(id, respawnPos.immutable());
        ModAdapters.onBotRespawn(fresh);
        applyNameColors();
        if (BotCraft.config.chattyBots) {
            brain.say("Back again!");
        }
        BotCraft.LOGGER.info("[BotCraft] {} respawned at {},{},{})", name, respawnPos.getX(), respawnPos.getY(), respawnPos.getZ());
    }

    // ---- despawn / shutdown ----

    public static boolean despawn(UUID id) {
        BotBrain brain = brains.remove(id);
        pendingRespawn.remove(id);
        respawnDueAt.remove(id);
        keepInvRespawns.remove(id);
        if (brain == null) {
            return false;
        }
        brain.setTask(null);
        ServerPlayer player = brain.player();
        if (player != null && server != null) {
            try {
                server.getPlayerList().remove(player);
            } catch (Throwable t) {
                // player may already be gone (death in progress)
            }
        }
        WorldData.get().touch();
        return true;
    }

    public static void shutdown(MinecraftServer stoppingServer) {
        shuttingDown = true;
        try {
            persistPositions();
            WorldData.get().save();
            // PlayerList.remove saves each bot's playerdata so inventories persist
            for (UUID id : new ArrayList<>(brains.keySet())) {
                despawn(id);
            }
        } catch (Throwable t) {
            BotCraft.LOGGER.error("[BotCraft] shutdown save failed: {}", t.toString());
        }
        brains.clear();
        ModAdapters.reset();
    }

    // ---- per-bot tick (called from BotPlayer.tick) ----

    public static void tickBot(ServerPlayer player) {
        if (shuttingDown || server == null) {
            return;
        }
        BotBrain brain = brains.get(player.getUUID());
        if (brain == null || brain.player() != player) {
            return;
        }
        brain.tick();
    }

    public static void reportBotTickError(ServerPlayer player, Throwable t) {
        long now = tickCounter;
        Long last = errorLogAt.get(player.getUUID());
        if (last == null || now - last > 200) {
            errorLogAt.put(player.getUUID(), now);
            BotCraft.LOGGER.error("[BotCraft] tick error for bot {}: {}", player.getScoreboardName(), t.toString());
            if (BotCraft.config != null && BotCraft.config.debug) {
                t.printStackTrace();
            }
        }
    }

    // ---- queries for commands / planner ----

    public static Collection<BotBrain> allBots() {
        return Collections.unmodifiableCollection(brains.values());
    }

    public static BotBrain botByName(String name) {
        for (BotBrain brain : brains.values()) {
            if (brain.name().equalsIgnoreCase(name)) {
                return brain;
            }
        }
        return null;
    }

    public static BotBrain botByUuid(UUID id) {
        return brains.get(id);
    }

    /**
     * Resolves a bot selector used by /tell into concrete alive bots.
     * Accepted forms:
     * <ul>
     *   <li>{@code all} or {@code *} — every alive bot</li>
     *   <li>{@code Ada} — one bot by name (case-insensitive)</li>
     *   <li>{@code Ada,Babbage,Curie} — comma-separated names</li>
     *   <li>{@code 3} — the first 3 bots (config order)</li>
     *   <li>{@code 2-4} — config-order range, 1-based inclusive</li>
     * </ul>
     */
    public static List<BotBrain> resolveBotSpec(String spec) {
        List<BotBrain> alive = new ArrayList<>(brains.values());
        alive.sort(Comparator.comparingInt(b -> {
            int idx = BotCraft.config.botNames.indexOf(b.name());
            return idx < 0 ? 1000 : idx;
        }));
        if (spec == null || spec.isBlank()) {
            return List.of();
        }
        String s = spec.trim();
        if (s.equalsIgnoreCase("all") || s.equals("*")) {
            return alive;
        }
        // pure number: first N bots
        if (s.matches("\\d+")) {
            int n = Integer.parseInt(s);
            return alive.stream().limit(Math.max(0, n)).toList();
        }
        // range like 2-4 (1-based, config order)
        if (s.matches("\\d+-\\d+")) {
            String[] parts = s.split("-");
            int from = Integer.parseInt(parts[0]);
            int to = Integer.parseInt(parts[1]);
            if (to < from) {
                int t = from;
                from = to;
                to = t;
            }
            List<BotBrain> out = new ArrayList<>();
            for (BotBrain b : alive) {
                int idx = BotCraft.config.botNames.indexOf(b.name());
                if (idx >= 0 && idx + 1 >= from && idx + 1 <= to) {
                    out.add(b);
                }
            }
            return out;
        }
        // comma-separated names (or a single name)
        List<BotBrain> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String name = part.trim();
            if (name.isEmpty()) continue;
            BotBrain brain = botByName(name);
            if (brain != null && !out.contains(brain)) {
                out.add(brain);
            }
        }
        return out;
    }

    public static int aliveCount() {
        int n = 0;
        for (BotBrain b : brains.values()) {
            if (b.player() != null && !b.player().isRemoved() && !b.player().isDeadOrDying()) {
                n++;
            }
        }
        return n;
    }

    public static boolean requestSpawn(String name) {
        if (spawnQueue.contains(name)) {
            return false;
        }
        spawnQueue.add(name);
        return true;
    }

    public static void applyConfigPopulation() {
        reconcilePopulation(false);
    }

    /** Teleport helper used by commands (same-dimension snap, chunk tracking catches up next tick). */
    public static void snapBot(ServerPlayer player, Entity ignored) {
        // kept for API compatibility; real positioning uses Entity.snapTo in callers
    }
}
