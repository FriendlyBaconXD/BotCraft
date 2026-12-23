package dev.botcraft.client;

import dev.botcraft.BotCraft;
import dev.botcraft.bot.BotManager;
import dev.botcraft.config.BotConfig;
import net.minecraft.client.Minecraft;

/**
 * Working copy behind the BotCraft pause-menu settings screen. Edits live here
 * until the player presses Save, at which point they are written to the config
 * and — in singleplayer / LAN-hosted worlds — applied to the running server
 * immediately (renames migrate playerdata, colours apply, skins prefetch).
 */
public final class SettingsModel {
    public int count;
    public boolean autoSpawn;
    public boolean chattyBots;
    public boolean debug;
    public boolean allowNether;
    public boolean allowEnd;
    public boolean allowBuilding;
    public boolean allowFarming;
    public boolean allowCombat;
    public boolean allowDigWhileTravelling;
    public int pathfindingBudgetPerTick;
    public final String[] names = new String[10];
    public final String[] colors = new String[10];
    public final String[] skins = new String[10];
    /** Per-bot working mode: "independent" or "assist" (work with the player). */
    public final String[] modes = new String[10];

    public SettingsModel() {
        BotConfig c = BotCraft.config;
        this.count = c.botCount;
        this.autoSpawn = c.autoSpawn;
        this.chattyBots = c.chattyBots;
        this.debug = c.debug;
        this.allowNether = c.allowNether;
        this.allowEnd = c.allowEnd;
        this.allowBuilding = c.allowBuilding;
        this.allowFarming = c.allowFarming;
        this.allowCombat = c.allowCombat;
        this.allowDigWhileTravelling = c.allowDigWhileTravelling;
        this.pathfindingBudgetPerTick = c.pathfindingBudgetPerTick;
        for (int i = 0; i < 10; i++) {
            names[i] = c.nameForIndex(i);
            colors[i] = c.colorNameForIndex(i);
            skins[i] = c.skinForIndex(i);
            modes[i] = c.modeForIndex(i);
        }
    }

    public void applyToConfig() {
        BotConfig c = BotCraft.config;
        c.botCount = Math.max(0, Math.min(10, count));
        c.autoSpawn = autoSpawn;
        c.chattyBots = chattyBots;
        c.debug = debug;
        c.allowNether = allowNether;
        c.allowEnd = allowEnd;
        c.allowBuilding = allowBuilding;
        c.allowFarming = allowFarming;
        c.allowCombat = allowCombat;
        c.allowDigWhileTravelling = allowDigWhileTravelling;
        c.pathfindingBudgetPerTick = pathfindingBudgetPerTick;
        for (int i = 0; i < 10; i++) {
            if (i < c.botNames.size()) {
                c.botNames.set(i, names[i]);
            } else {
                c.botNames.add(names[i]);
            }
            if (i < c.botNameColors.size()) {
                c.botNameColors.set(i, colors[i]);
            } else {
                c.botNameColors.add(colors[i]);
            }
            if (i < c.botSkins.size()) {
                c.botSkins.set(i, skins[i] == null ? "" : skins[i]);
            } else {
                c.botSkins.add(skins[i] == null ? "" : skins[i]);
            }
            String mode = BotConfig.normaliseMode(modes[i]);
            if (i < c.botModes.size()) {
                c.botModes.set(i, mode);
            } else {
                c.botModes.add(mode);
            }
        }
        c.clamp();
        c.save();
    }

    /** If this client also hosts the integrated server, apply settings live. */
    public void applyLiveIfSingleplayer() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getSingleplayerServer() != null) {
                BotManager.applyFromConfig();
            }
        } catch (Throwable ignored) {
            // remote multiplayer: settings are written to the local config file;
            // the server owner edits the server's config (see screen note).
        }
    }
}
