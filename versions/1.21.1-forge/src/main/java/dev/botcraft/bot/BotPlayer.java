package dev.botcraft.bot;

import com.mojang.authlib.GameProfile;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.GameType;

/**
 * Minecraft 1.21.1 fake player: a real {@link ServerPlayer} so the full
 * vanilla player stack (physics via doTick, inventory, hunger, XP, death,
 * advancements, other mods' player checks) treats the bot as a player.
 * Movement input is written by the shared AI brain before each tick;
 * physics itself runs in {@code doTick} via {@link BotListener}.
 */
public class BotPlayer extends ServerPlayer implements BotControl {
    private float inputForward;
    private float inputStrafe;
    private boolean inputJump;

    public BotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
        super(server, level, profile, ClientInformation.createDefault());
        this.gameMode.changeGameModeForPlayer(GameType.SURVIVAL);
    }

    @Override
    public void setMoveInput(float forward, float strafe, boolean jump) {
        this.inputForward = forward;
        this.inputStrafe = strafe;
        this.inputJump = jump;
    }

    @Override
    public void tick() {
        BotManager.tickBot(this);
        // LivingEntity travelling reads these fields during doTick (later this tick,
        // driven by BotListener). Values persist until the brain changes them.
        this.zza = this.inputForward;
        this.xxa = this.inputStrafe;
        this.jumping = this.inputJump;
        try {
            super.tick();
            // Vanilla runs player physics (Player.tick via doTick) from the network
            // listener tick, but bot connections are never registered with the
            // server's connection listener, so drive it here instead: same tick,
            // right after the input fields above were set.
            this.doTick();
        } catch (Throwable t) {
            BotManager.reportBotTickError(this, t);
        }
    }

    @Override
    public void die(DamageSource source) {
        BotManager.onBotDeath(this);
        super.die(source);
    }

    @Override
    public void sendSystemMessage(Component message) {
        // bots have no chat window; BotManager logs anything important itself
    }

    @Override
    public void sendSystemMessage(Component message, boolean overlay) {
        // no-op, see above
    }
}
