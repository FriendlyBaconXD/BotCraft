package dev.botcraft.client.mixin;

import dev.botcraft.client.BotCraftSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a "BotCraft Settings" button to the bottom of the pause menu.
 * (Per-version screen class is used: 26.x changed the client rendering API.)
 */
@Mixin(PauseScreen.class)
public abstract class PauseScreenMixin {

    @Shadow
    protected abstract <T extends GuiEventListener & Renderable & NarratableEntry> T addRenderableWidget(T widget);

    @Inject(method = "init", at = @At("TAIL"))
    private void botcraft$addSettingsButton(CallbackInfo ci) {
        Screen self = (Screen) (Object) this;
        Button button = Button.builder(Component.literal("BotCraft Settings"), b -> {
            Minecraft mc = Minecraft.getInstance();
            BotCraftSettingsScreen.open(mc, self);
        }).bounds(self.width / 2 - 100, self.height - 28, 200, 20).build();
        this.addRenderableWidget(button);
    }
}
