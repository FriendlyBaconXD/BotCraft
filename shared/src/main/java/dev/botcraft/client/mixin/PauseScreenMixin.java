package dev.botcraft.client.mixin;

import dev.botcraft.client.BotCraftSettingsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a "BotCraft Settings" button to the bottom of the pause menu.
 * Extends Screen (PauseScreen's superclass) so the protected
 * addRenderableWidget is directly callable without a fragile @Shadow.
 */
@Mixin(PauseScreen.class)
public abstract class PauseScreenMixin extends Screen {

    protected PauseScreenMixin() {
        super(Component.literal(""));
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void botcraft$addSettingsButton(CallbackInfo ci) {
        Button button = Button.builder(Component.literal("BotCraft Settings"), b -> {
            Minecraft mc = Minecraft.getInstance();
            BotCraftSettingsScreen.open(mc, (Screen) (Object) this);
        }).bounds(this.width / 2 - 100, this.height - 28, 200, 20).build();
        this.addRenderableWidget(button);
    }
}
