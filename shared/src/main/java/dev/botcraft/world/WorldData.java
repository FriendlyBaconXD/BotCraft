package dev.botcraft.world;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.botcraft.BotCraft;
import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Team-wide memory persisted inside the world folder ({@code <world>/botcraft/state.json}):
 * progression stage, base / farm / portal locations and a small record per bot.
 * Bot inventories and positions themselves persist through vanilla playerdata.
 */
public final class WorldData {
    // ---- progression stages (team-wide objectives) ----
    public static final int STAGE_BOOTSTRAP = 0;   // punch wood, first tools
    public static final int STAGE_SETTLE = 1;      // stone tools, shelter, beds
    public static final int STAGE_BASE = 2;        // shared base built
    public static final int STAGE_IRON = 3;        // iron gear for the team
    public static final int STAGE_NETHER = 4;      // nether portal + blaze rods / pearls
    public static final int STAGE_END = 5;         // stronghold + dragon
    public static final int STAGE_AUTOMATION = 6;  // farms & modded machines at scale
    public static final int STAGE_WITHER = 7;      // wither boss hunts

    public int stage = STAGE_BOOTSTRAP;

    public String baseDimension = "minecraft:overworld";
    public String basePos = null;       // house floor centre
    public String farmPos = null;       // farm plot origin (tilled rows start here)
    public String storagePos = null;    // main storage chest(s) anchor
    public boolean houseBuilt = false;
    public boolean farmBuilt = false;
    public boolean animalPenBuilt = false;
    public boolean createPowerBuilt = false;

    public String netherPortalPos = null;
    public String netherPortalDimension = "minecraft:the_nether";
    public String endPortalPos = null;
    public boolean dragonDefeated = false;
    public boolean witherDefeated = false;

    /** uuid -> per-bot record */
    public Map<String, BotRecord> bots = new LinkedHashMap<>();
    /** Known storage container positions ("dim@x,y,z"). */
    public List<String> storages = new ArrayList<>();

    public static final class BotRecord {
        public String name = "";
        public String role = "gatherer";
        public String bedPos = null;
        public long deaths = 0;
        public long blocksMined = 0;
        public long bossesFought = 0;
        public String lastKnownPos = null;
        public String lastDimension = "minecraft:overworld";
        public String minePos = null;
        public long exploreRadius = 80;
    }

    private transient MinecraftServer server;
    private transient long dirtyAtTick = -1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static WorldData instance;
    private static Path file;

    public static synchronized WorldData load(MinecraftServer server) {
        instance = new WorldData();
        instance.server = server;
        file = server.getWorldPath(LevelResource.ROOT).resolve("botcraft").resolve("state.json");
        try {
            if (Files.exists(file)) {
                WorldData parsed = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), WorldData.class);
                if (parsed != null) {
                    parsed.server = server;
                    if (parsed.bots == null) parsed.bots = new LinkedHashMap<>();
                    if (parsed.storages == null) parsed.storages = new ArrayList<>();
                    instance = parsed;
                }
            }
        } catch (Exception e) {
            BotCraft.LOGGER.warn("[BotCraft] could not load world state, starting fresh: {}", e.getMessage());
        }
        return instance;
    }

    public static WorldData get() {
        if (instance == null) {
            instance = new WorldData();
        }
        return instance;
    }

    public synchronized void save() {
        if (server == null || file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            // strip transient fields by round-tripping through Gson with the same instance
            Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            BotCraft.LOGGER.warn("[BotCraft] could not save world state: {}", e.getMessage());
        }
    }

    /** Marks state dirty; BotManager flushes periodically. */
    public void touch() {
        dirtyAtTick = System.currentTimeMillis();
    }

    public boolean isDirty() {
        return dirtyAtTick > 0;
    }

    public synchronized void flushIfDirty() {
        if (isDirty()) {
            save();
            dirtyAtTick = -1;
        }
    }

    // ---- convenience accessors ----

    public BlockPos basePos() {
        return Ids.posFromString(basePos);
    }

    public BlockPos farmPos() {
        return Ids.posFromString(farmPos);
    }

    public BotRecord recordFor(UUID uuid, String name) {
        return bots.computeIfAbsent(uuid.toString(), k -> {
            BotRecord r = new BotRecord();
            r.name = name;
            touch();
            return r;
        });
    }

    public void rememberStorage(String dimension, BlockPos pos) {
        String key = dimension + "@" + Ids.posToString(pos);
        if (!storages.contains(key)) {
            storages.add(key);
            touch();
        }
    }

    public void advanceStage(int toStage, String reason) {
        if (toStage > stage) {
            BotCraft.LOGGER.info("[BotCraft] team progression: {} -> {} ({})", stageName(stage), stageName(toStage), reason);
            stage = toStage;
            touch();
        }
    }

    public static String stageName(int s) {
        return switch (s) {
            case STAGE_BOOTSTRAP -> "bootstrap";
            case STAGE_SETTLE -> "settle";
            case STAGE_BASE -> "base";
            case STAGE_IRON -> "iron";
            case STAGE_NETHER -> "nether";
            case STAGE_END -> "end";
            case STAGE_AUTOMATION -> "automation";
            case STAGE_WITHER -> "wither";
            default -> "stage" + s;
        };
    }
}
