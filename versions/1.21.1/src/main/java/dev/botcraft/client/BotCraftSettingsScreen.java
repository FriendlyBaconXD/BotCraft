package dev.botcraft.client;

import dev.botcraft.config.BotConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/** BotCraft pause-menu settings screen (Minecraft 1.21.1 rendering API). */
public class BotCraftSettingsScreen extends Screen {
    private static final List<String> COLOR_CYCLE = List.of(
            "white", "gold", "yellow", "green", "red", "light_purple", "aqua", "blue",
            "gray", "dark_green", "dark_red", "dark_aqua", "dark_blue", "dark_purple", "dark_gray", "black");

    public static void open(Minecraft mc, Screen parent) {
        mc.setScreen(new BotCraftSettingsScreen(parent));
    }

    private final Screen parent;
    private final SettingsModel model = new SettingsModel();
    private final EditBox[] nameBoxes = new EditBox[10];
    private final EditBox[] skinBoxes = new EditBox[10];
    private final Button[] colorButtons = new Button[10];
    private final Button[] modeButtons = new Button[10];

    public BotCraftSettingsScreen(Screen parent) {
        super(Component.literal("BotCraft Settings"));
        this.parent = parent;
    }

    private int displayRows() {
        return Math.max(1, Math.min(10, model.count));
    }

    private void syncFromBoxes() {
        for (int i = 0; i < 10; i++) {
            if (nameBoxes[i] != null) model.names[i] = nameBoxes[i].getValue();
            if (skinBoxes[i] != null) model.skins[i] = skinBoxes[i].getValue();
        }
    }

    private ChatFormatting formattingOf(String name) {
        try {
            return ChatFormatting.valueOf(name);
        } catch (Exception e) {
            return ChatFormatting.WHITE;
        }
    }

    @Override
    protected void init() {
        super.init();
        syncFromBoxes();
        int left = 20;

        Button countButton = Button.builder(Component.literal("Bots: " + model.count), b -> {
            syncFromBoxes();
            model.count = (model.count + 1) % 11;
            this.clearWidgets();
            this.init();
        }).bounds(left, 34, 170, 20).build();
        this.addRenderableWidget(countButton);

        Button autoButton = Button.builder(Component.literal("Auto-spawn: " + onOff(model.autoSpawn)), b -> {
            model.autoSpawn = !model.autoSpawn;
            b.setMessage(Component.literal("Auto-spawn: " + onOff(model.autoSpawn)));
        }).bounds(left + 178, 34, 150, 20).build();
        this.addRenderableWidget(autoButton);

        Button chattyButton = Button.builder(Component.literal("Chatty bots: " + onOff(model.chattyBots)), b -> {
            model.chattyBots = !model.chattyBots;
            b.setMessage(Component.literal("Chatty bots: " + onOff(model.chattyBots)));
        }).bounds(left + 336, 34, 150, 20).build();
        this.addRenderableWidget(chattyButton);

        Button debugButton = Button.builder(Component.literal("Debug log: " + onOff(model.debug)), b -> {
            model.debug = !model.debug;
            b.setMessage(Component.literal("Debug log: " + onOff(model.debug)));
        }).bounds(left + 494, 34, 140, 20).build();
        this.addRenderableWidget(debugButton);

        this.addRenderableWidget(toggleButton("Nether", () -> model.allowNether, v -> model.allowNether = v, left, 60, 150));
        this.addRenderableWidget(toggleButton("The End", () -> model.allowEnd, v -> model.allowEnd = v, left + 158, 60, 150));
        this.addRenderableWidget(toggleButton("Building", () -> model.allowBuilding, v -> model.allowBuilding = v, left + 316, 60, 150));
        this.addRenderableWidget(toggleButton("Farming", () -> model.allowFarming, v -> model.allowFarming = v, left + 474, 60, 150));
        this.addRenderableWidget(toggleButton("Combat", () -> model.allowCombat, v -> model.allowCombat = v, left, 86, 150));
        this.addRenderableWidget(toggleButton("Dig while travelling", () -> model.allowDigWhileTravelling, v -> model.allowDigWhileTravelling = v, left + 158, 86, 190));
        Button budgetButton = Button.builder(Component.literal("Path budget: " + model.pathfindingBudgetPerTick), b -> {
            int[] presets = {2000, 4000, 6000, 10000, 16000, 25000};
            int next = presets[presets.length - 1];
            for (int p : presets) {
                if (p > model.pathfindingBudgetPerTick) { next = p; break; }
            }
            model.pathfindingBudgetPerTick = next;
            b.setMessage(Component.literal("Path budget: " + next));
        }).bounds(left + 356, 86, 190, 20).build();
        this.addRenderableWidget(budgetButton);

        int rows = displayRows();
        int y0 = 130;
        for (int i = 0; i < rows; i++) {
            final int idx = i;
            int y = y0 + i * 24;
            EditBox nameBox = new EditBox(this.font, left + 24, y, 120, 20, Component.literal("Bot name"));
            nameBox.setValue(model.names[i]);
            nameBox.setMaxLength(16);
            this.addRenderableWidget(nameBox);
            nameBoxes[i] = nameBox;

            Button colorButton = Button.builder(colorLabel(idx), b -> {
                syncFromBoxes();
                int cur = COLOR_CYCLE.indexOf(model.colors[idx]);
                model.colors[idx] = COLOR_CYCLE.get((cur + 1) % COLOR_CYCLE.size());
                b.setMessage(colorLabel(idx));
            }).bounds(left + 152, y, 130, 20).build();
            this.addRenderableWidget(colorButton);
            colorButtons[i] = colorButton;

            EditBox skinBox = new EditBox(this.font, left + 290, y, 180, 20, Component.literal("Skin username"));
            skinBox.setValue(model.skins[i]);
            skinBox.setHint(Component.literal("skin username (optional)"));
            skinBox.setMaxLength(16);
            this.addRenderableWidget(skinBox);
            skinBoxes[i] = skinBox;

            Button modeButton = Button.builder(modeLabel(i), b -> {
                syncFromBoxes();
                model.modes[idx] = isAssist(model.modes[idx])
                        ? BotConfig.MODE_INDEPENDENT
                        : BotConfig.MODE_ASSIST;
                b.setMessage(modeLabel(idx));
            }).bounds(left + 478, y, 150, 20).build();
            this.addRenderableWidget(modeButton);
            modeButtons[i] = modeButton;
        }
        for (int i = rows; i < 10; i++) {
            nameBoxes[i] = null;
            skinBoxes[i] = null;
            colorButtons[i] = null;
            modeButtons[i] = null;
        }

        int bottomY = this.height - 28;
        this.addRenderableWidget(Button.builder(Component.literal("Save"), b -> saveAndClose())
                .bounds(this.width / 2 - 160, bottomY, 150, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> closeToParent())
                .bounds(this.width / 2 + 10, bottomY, 150, 20).build());
    }

    private String onOff(boolean v) {
        return v ? "ON" : "OFF";
    }

    private Button toggleButton(String label, java.util.function.Supplier<Boolean> getter,
                                  java.util.function.Consumer<Boolean> setter, int x, int y, int w) {
        return Button.builder(Component.literal(label + ": " + onOff(getter.get())), b -> {
            boolean v = !getter.get();
            setter.accept(v);
            b.setMessage(Component.literal(label + ": " + onOff(v)));
        }).bounds(x, y, w, 20).build();
    }

    private Component colorLabel(int idx) {
        String display = nameBoxes[idx] != null ? nameBoxes[idx].getValue() : model.names[idx];
        if (display == null || display.isBlank()) {
            display = "Bot #" + (idx + 1);
        }
        return Component.literal(display).withStyle(formattingOf(model.colors[idx]));
    }

    private static boolean isAssist(String mode) {
        return BotConfig.MODE_ASSIST.equals(BotConfig.normaliseMode(mode));
    }

    private Component modeLabel(int idx) {
        return Component.literal("Mode: " + (isAssist(model.modes[idx]) ? "With you" : "Independent"));
    }

    private void saveAndClose() {
        syncFromBoxes();
        model.applyToConfig();
        model.applyLiveIfSingleplayer();
        closeToParent();
    }

    private void closeToParent() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public void onClose() {
        closeToParent();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        int center = this.width / 2;
        graphics.drawCenteredString(this.font, Component.literal("BotCraft Settings"), center, 10, 0xFFFFFF);
        graphics.drawString(this.font, "Name", 44, 116, 0xAAAAAA);
        graphics.drawString(this.font, "Name colour", 172, 116, 0xAAAAAA);
        graphics.drawString(this.font, "Skin (import by username)", 310, 116, 0xAAAAAA);
        graphics.drawString(this.font, "Works with", 498, 116, 0xAAAAAA);
        int rows = displayRows();
        for (int i = 0; i < rows; i++) {
            graphics.drawString(this.font, "#" + (i + 1), 20, 130 + i * 24 + 6, 0xAAAAAA);
        }
        Component note = Component.literal("Changes apply instantly in singleplayer. On a remote server, edit config/botcraft.json on the server.");
        graphics.drawCenteredString(this.font, note, center, this.height - 44, 0x999999);
    }
}
