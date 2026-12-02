package es.spectral.menu.ruta;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/** First handler on a relayed connection's pipeline (Java 8 port). */
public final class RutaHandshakeHandler extends ChannelDuplexHandler {

    public static final String NAME = "espectral_ruta";

    private static final class Pending {
        final Object message;
        final ChannelPromise promise;
        Pending(Object message, ChannelPromise promise) {
            this.message = message;
            this.promise = promise;
        }
    }

    private final RutaTarget target;
    private final RutaSink sink;
    private final Queue<Pending> pending = new ArrayDeque<>(8);
    private final StringBuilder reply = new StringBuilder(RutaProtocol.MAX_REPLY_BYTES);
    private ScheduledFuture<?> timeout;
    private boolean waiting = true;
    private boolean lineSent;

    public RutaHandshakeHandler(RutaTarget target, RutaSink sink) {
        this.target = target;
        this.sink = sink;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
        super.handlerAdded(ctx);
        this.timeout = ctx.executor().schedule(
                () -> fail(ctx, "timeout"),
                RutaProtocol.HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (ctx.channel().isActive()) sendLine(ctx);
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        sendLine(ctx);
        super.channelActive(ctx);
    }

    private void sendLine(ChannelHandlerContext ctx) {
        if (this.lineSent) return;
        this.lineSent = true;
        String line = this.target.handshakeLine();
        ctx.writeAndFlush(Unpooled.copiedBuffer(line, StandardCharsets.US_ASCII));
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        cancelTimeout();
        super.handlerRemoved(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        if (this.waiting) {
            fail(ctx, "unreachable");
            return;
        }
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        if (this.waiting) {
            fail(ctx, "unreachable");
            return;
        }
        super.exceptionCaught(ctx, cause);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (this.waiting) {
            this.pending.add(new Pending(msg, promise));
            return;
        }
        ctx.write(msg, promise);
    }

    @Override
    public void flush(ChannelHandlerContext ctx) throws Exception {
        if (this.waiting) return;
        ctx.flush();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (!this.waiting) {
            ctx.fireChannelRead(msg);
            return;
        }
        ByteBuf leftover = null;
        try {
            if (!(msg instanceof ByteBuf)) return;
            ByteBuf buf = (ByteBuf) msg;
            while (buf.isReadable()) {
                byte b = buf.readByte();
                if (b == '\n') {
                    int start = 0;
                    while (start < this.reply.length() && this.reply.charAt(start) == '\r') start++;
                    if (start > 0) this.reply.delete(0, start);
                    answer(ctx);
                    if (buf.isReadable()) leftover = buf.retain();
                    return;
                }
                if (this.reply.length() >= RutaProtocol.MAX_REPLY_BYTES) {
                    fail(ctx, "proto");
                    return;
                }
                this.reply.append((char) (b & 0xFF));
            }
        } finally {
            ReferenceCountUtil.release(msg);
            if (leftover != null) {
                Channel channel = ctx.channel();
                channel.pipeline().fireChannelRead(leftover);
            }
        }
    }

    private void answer(ChannelHandlerContext ctx) {
        RutaProtocol.Reply parsed = RutaProtocol.parseReply(this.reply.toString());
        if (!parsed.ok) {
            fail(ctx, parsed.code);
            return;
        }
        this.waiting = false;
        cancelTimeout();
        Pending item;
        while ((item = this.pending.poll()) != null) {
            ctx.write(item.message, item.promise);
        }
        ctx.flush();
        if (ctx.pipeline().context(this) != null) {
            ctx.pipeline().remove(this);
        }
    }

    private void fail(ChannelHandlerContext ctx, String code) {
        if (!this.waiting) return;
        this.waiting = false;
        cancelTimeout();
        RutaHandshakeException error =
                new RutaHandshakeException(code, "Ruta Espectral: relay answered " + code);
        Pending item;
        while ((item = this.pending.poll()) != null) {
            ReferenceCountUtil.release(item.message);
            if (item.promise != null) {
                try {
                    item.promise.tryFailure(error);
                } catch (Throwable ignored) {
                }
            }
        }
        if (this.sink != null) {
            try {
                this.sink.rutaFailed(ctx.channel(), this.target, code);
            } catch (Throwable ignored) {
            }
        }
        if (ctx.channel().isOpen()) ctx.close();
    }

    private void cancelTimeout() {
        if (this.timeout != null) {
            this.timeout.cancel(false);
            this.timeout = null;
        }
    }
}
