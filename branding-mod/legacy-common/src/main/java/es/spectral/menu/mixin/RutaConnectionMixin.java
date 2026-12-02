package es.spectral.menu.mixin;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.timeout.ReadTimeoutHandler;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.util.LazyLoadedValue;

import es.spectral.menu.ruta.Ruta;
import es.spectral.menu.ruta.RutaHandshakeException;
import es.spectral.menu.ruta.RutaHandshakeHandler;
import es.spectral.menu.ruta.RutaSink;
import es.spectral.menu.ruta.RutaTarget;

@Mixin(Connection.class)
public abstract class RutaConnectionMixin {

    @Inject(method = "connectToServer", at = @At("HEAD"), cancellable = true)
    private static void espectral$routeViaRuta(InetAddress address, int port, boolean useEpoll,
            CallbackInfoReturnable<Connection> cir) {
        Ruta.Decision decision = Ruta.takePending();
        if (decision == null || decision.state == Ruta.State.NONE) {
            return;
        }
        if (decision.state == Ruta.State.BLOCKED) {
            Ruta.recordFailure(decision.key, decision.code);
            throw new RutaHandshakeException(decision.code, "Ruta blocked: " + decision.code);
        }
        int relayPort = Ruta.relayPort();
        if (relayPort <= 0) {
            Ruta.recordFailure(decision.key, "unreachable");
            throw new RutaHandshakeException("unreachable", "Ruta relay unreachable");
        }
        InetAddress relayAddr;
        try {
            relayAddr = Ruta.relayAddress();
        } catch (Exception e) {
            Ruta.recordFailure(decision.key, "unreachable");
            throw new RutaHandshakeException("unreachable", "Could not resolve Ruta relay");
        }
        final RutaTarget target = Ruta.target(decision, new InetSocketAddress(address, port));
        final Connection connection = new Connection(PacketFlow.CLIENTBOUND);
        Class<? extends SocketChannel> channelClass;
        LazyLoadedValue<? extends EventLoopGroup> group;
        if (Epoll.isAvailable() && useEpoll) {
            channelClass = EpollSocketChannel.class;
            group = Connection.NETWORK_EPOLL_WORKER_GROUP;
        } else {
            channelClass = NioSocketChannel.class;
            group = Connection.NETWORK_WORKER_GROUP;
        }
        new Bootstrap()
                .group(group.get())
                .handler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        try {
                            ch.config().setOption(ChannelOption.TCP_NODELAY, true);
                        } catch (ChannelException ignored) {
                        }
                        ch.attr(Ruta.TARGET).set(target);
                        ch.pipeline()
                                .addLast("espectral_ruta", new RutaHandshakeHandler(target, new RutaSink() {
                                    @Override
                                    public void rutaFailed(Channel c, RutaTarget t, String code) {
                                        Ruta.recordFailure(t.serverKey, code);
                                        connection.disconnect(es.spectral.menu.ruta.RutaMessages.failureWithHint(code));
                                    }
                                }))
                                .addLast("timeout", new ReadTimeoutHandler(30))
                                .addLast("splitter", new Varint21FrameDecoder())
                                .addLast("decoder", new PacketDecoder(PacketFlow.CLIENTBOUND))
                                .addLast("prepender", new Varint21LengthFieldPrepender())
                                .addLast("encoder", new PacketEncoder(PacketFlow.SERVERBOUND))
                                .addLast("packet_handler", connection);
                    }
                })
                .channel(channelClass)
                .connect(relayAddr, relayPort)
                .syncUninterruptibly();
        cir.setReturnValue(connection);
    }
}
