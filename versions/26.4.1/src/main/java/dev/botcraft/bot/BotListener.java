package dev.botcraft.bot;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/**
 * Network listener for bots. Runs the exact same physics as a real player
 * ({@code player.doTick()} is where vanilla applies movement input, gravity
 * and collisions) but skips everything that assumes a client exists:
 * position anti-cheat resets, keep-alive timeouts, idle kicks and chat spam
 * counters. Packets are swallowed by {@link BotConnection}.
 */
public final class BotListener extends ServerGamePacketListenerImpl {

    public BotListener(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie) {
        super(server, connection, player, cookie);
    }

    @Override
    public void tick() {
        this.player.xo = this.player.getX();
        this.player.yo = this.player.getY();
        this.player.zo = this.player.getZ();
        this.player.doTick();
    }

    @Override
    public void send(Packet<?> packet) {
        // swallowed by BotConnection anyway; explicit no-op keeps packet counters quiet
    }

    @Override
    public void send(Packet<?> packet, @Nullable io.netty.channel.ChannelFutureListener listener) {
        // no-op
    }

    @Override
    public void disconnect(Component component) {
        // bots cannot be kicked: their lifecycle is managed by BotManager
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        // no-op, see above
    }

    @Override
    public void onDisconnect(DisconnectionDetails details) {
        // no-op: BotManager removes bots explicitly via PlayerList.remove
    }

    @Override
    public void resumeFlushing() {
        // no packets are ever queued for a bot
    }
}
