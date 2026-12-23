package dev.botcraft.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.botcraft.BotCraft;
import dev.botcraft.platform.Platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Hand-editable JSON config at {@code config/botcraft.json}.
 * Everything needed to run hands-off lives here; every field has a working
 * default, so a fresh install just works.
 */
public final class BotConfig {
    /** How many bots to keep alive. Clamped to 0..10. */
    public int botCount = 3;
    /** Spawn bots automatically when a world/server starts. */
    public boolean autoSpawn = true;
    /** Names given to bots, in order. Extra bots get Bot_&lt;n&gt;. */
    public List<String> botNames = new ArrayList<>(List.of(
            "Ada", "Babbage", "Curie", "Darwin", "Euler", "Faraday", "Gauss", "Hopper", "IbnSina", "Joule"));
    /** Bots may build a nether portal and explore the Nether. */
    public boolean allowNether = true;
    /** Bots may travel to The End and fight the Ender Dragon. */
    public boolean allowEnd = true;
    /** Bots may build the shared base (house, storage, farm). */
    public boolean allowBuilding = true;
    /** Bots may set up and tend farms. */
    public boolean allowFarming = true;
    /** Bots may dig/break blocks while travelling (tunnelling, staircases). */
    public boolean allowDigWhileTravelling = true;
    /** Bots fight hostile mobs and bosses instead of only fleeing them. */
    public boolean allowCombat = true;
    /** When MineColonies is installed, bots may create and use a colony. */
    public boolean allowMineColonies = true;
    /** Extra per-tick pathfinding budget (shared across bots, in node expansions). */
    public int pathfindingBudgetPerTick = 6000;
    /** Verbose "[BotCraft] Ada: ..." logging. Off by default to keep logs clean. */
    public boolean debug = false;
    /** Bots announce what they are doing / planning next in chat. */
    public boolean chattyBots = true;
    /** Name colour per bot slot (ChatFormatting names, e.g. "gold"). */
    public java.util.List<String> botNameColors = new java.util.ArrayList<>(java.util.List.of(
            "gold", "aqua", "green", "yellow", "light_purple", "red", "blue", "white", "gray", "dark_aqua"));
    /** Minecraft username to import a skin from, per bot slot ("" = default skin). */
    public java.util.List<String> botSkins = new java.util.ArrayList<>(java.util.List.of(
            "", "", "", "", "", "", "", "", "", ""));

    public static final String MODE_INDEPENDENT = "independent";
    public static final String MODE_ASSIST = "assist";

    /**
     * Working mode per bot slot: "independent" (follow its own goals and the
     * team progression) or "assist" (stay with the nearest player, defend them,
     * pick up drops and help mine what they are looking at).
     */
    public java.util.List<String> botModes = new java.util.ArrayList<>(java.util.List.of(
            MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT,
            MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT, MODE_INDEPENDENT));

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path file;

    public static BotConfig load() {
        file = Platform.get().configDir().resolve("botcraft.json");
        BotConfig cfg = new BotConfig();
        try {
            if (Files.exists(file)) {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                BotConfig parsed = GSON.fromJson(json, BotConfig.class);
                if (parsed != null) {
                    cfg = parsed;
                }
            }
        } catch (Exception e) {
            BotCraft.LOGGER.warn("[BotCraft] could not read config, using defaults: {}", e.getMessage());
        }
        cfg.clamp();
        BotCraft.config = cfg;
        cfg.save();
        return cfg;
    }

    public void clamp() {
        botCount = Math.max(0, Math.min(10, botCount));
        if (botNames == null || botNames.isEmpty()) {
            botNames = new ArrayList<>(List.of("Ada", "Babbage", "Curie", "Darwin", "Euler",
                    "Faraday", "Gauss", "Hopper", "IbnSina", "Joule"));
        }
        // Player names must be 3..16 chars and unique-ish; sanitise defensively.
        botNames = botNames.stream().map(BotConfig::sanitiseName).distinct().toList();
        if (botNames.isEmpty()) {
            botNames = List.of("Bot_1");
        }
        pathfindingBudgetPerTick = Math.max(500, Math.min(50000, pathfindingBudgetPerTick));
        if (botNameColors == null) {
            botNameColors = new ArrayList<>(List.of("white"));
        }
        while (botNameColors.size() < 10) {
            botNameColors.add("white");
        }
        if (botSkins == null) {
            botSkins = new ArrayList<>();
        }
        while (botSkins.size() < 10) {
            botSkins.add("");
        }
        if (botModes == null) {
            botModes = new ArrayList<>();
        }
        for (int i = 0; i < botModes.size(); i++) {
            botModes.set(i, normaliseMode(botModes.get(i)));
        }
        while (botModes.size() < 10) {
            botModes.add(MODE_INDEPENDENT);
        }
    }

    public static String normaliseMode(String mode) {
        if (mode != null && (mode.equalsIgnoreCase(MODE_ASSIST) || mode.equalsIgnoreCase("with_you")
                || mode.equalsIgnoreCase("with you") || mode.equalsIgnoreCase("together"))) {
            return MODE_ASSIST;
        }
        return MODE_INDEPENDENT;
    }

    /** Working mode configured for a bot slot index. */
    public String modeForIndex(int index) {
        if (botModes == null || index < 0 || index >= botModes.size()) {
            return MODE_INDEPENDENT;
        }
        return normaliseMode(botModes.get(index));
    }

    /** Working mode configured for a bot name (slot lookup; unknown names are independent). */
    public String modeForName(String name) {
        return modeForIndex(botNames == null ? -1 : botNames.indexOf(name));
    }

    public void setModeForName(String name, String mode) {
        int idx = botNames == null ? -1 : botNames.indexOf(name);
        if (idx < 0) {
            return;
        }
        while (botModes.size() <= idx) {
            botModes.add(MODE_INDEPENDENT);
        }
        botModes.set(idx, normaliseMode(mode));
        save();
    }

    /** ChatFormatting name configured for a bot slot index. */
    public String colorNameForIndex(int index) {
        if (botNameColors == null || index < 0 || index >= botNameColors.size()) {
            return "white";
        }
        String c = botNameColors.get(index);
        return c == null || c.isBlank() ? "white" : c;
    }

    /** Skin-import username configured for a bot slot index ("" = none). */
    public String skinForIndex(int index) {
        if (botSkins == null || index < 0 || index >= botSkins.size()) {
            return "";
        }
        String s = botSkins.get(index);
        return s == null ? "" : s.trim();
    }

    private static String sanitiseName(String name) {
        if (name == null) {
            return "Bot";
        }
        String cleaned = name.replaceAll("[^A-Za-z0-9_]", "_");
        if (cleaned.length() > 16) {
            cleaned = cleaned.substring(0, 16);
        }
        if (cleaned.length() < 3) {
            cleaned = (cleaned + "___").substring(0, 3);
        }
        return cleaned;
    }

    public String nameForIndex(int index) {
        if (index < botNames.size()) {
            return botNames.get(index);
        }
        return sanitiseName("Bot_" + (index + 1));
    }

    public synchronized void save() {
        if (file == null) {
            file = Platform.get().configDir().resolve("botcraft.json");
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            BotCraft.LOGGER.warn("[BotCraft] could not write config: {}", e.getMessage());
        }
    }
}
