package dev.botcraft.bot;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.TickablePacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.jetbrains.annotations.Nullable;

/**
 * A connection with no channel behind it. Every packet is swallowed, protocol
 * setup is remembered (so {@code Connection.tick} still drives the listener,
 * which is where vanilla runs player physics), and nothing ever touches a
 * Netty channel. {@code isConnected()} reports true so vanilla's
 * disconnection/timeout paths stay dormant; the listener tick override is
 * what actually keeps bots alive.
 */
public final class BotConnection extends Connection {
    private PacketListener inboundListener;
    // NeoForge code calls connection.channel() (e.g. attr access) during login;
    // an EmbeddedChannel keeps those calls safe without a real socket.
    private final io.netty.channel.embedded.EmbeddedChannel embedded = new io.netty.channel.embedded.EmbeddedChannel();

    public BotConnection() {
        super(PacketFlow.SERVERBOUND);
        // placeNewPlayer creates its own temporary ServerGamePacketListenerImpl
        // before the bot-safe listener can be installed. Configure this mock
        // connection up front so NeoForge accepts mod payloads during login;
        // send(...) below still discards them because there is no client.
        NetworkRegistry.configureMockConnection(this);
    }

    @Override
    public io.netty.channel.Channel channel() {
        return embedded;
    }

    public void setInboundListener(PacketListener listener) {
        this.inboundListener = listener;
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocolInfo, T packetListener) {
        this.inboundListener = packetListener;
    }

    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocolInfo) {
        // no wire: nothing to configure
    }

    @Override
    public void tick() {
        if (this.inboundListener instanceof TickablePacketListener tickable) {
            tickable.tick();
        }
        if (this.tickCount % 20 == 0) {
            this.tickSecond();
        }
        this.tickCount++;
    }

    // tickCount is private in Connection; shadow via our own counter would desync.
    // (field access below is replaced by reflection-free approach: see note in tick())
    private int tickCount = 0;

    @Override
    public void send(Packet<?> packet) {
        // no client: swallow
    }

    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
        // no client: swallow
    }

    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener, boolean bl) {
        // no client: swallow
    }

    @Override
    public void flushChannel() {
        // no channel
    }

    @Override
    public void disconnect(Component component) {
        // bots are never kicked off a wire they do not have
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        // bots are never kicked off a wire they do not have
    }

    @Override
    public boolean isConnected() {
        return true;
    }
}
