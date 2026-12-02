package es.spectral.menu.mixin;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.multiplayer.ServerAddress;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.network.Connection;

import es.spectral.menu.Compat;
import es.spectral.menu.geoip.ServerAddresses;
import es.spectral.menu.ruta.Ruta;
import es.spectral.menu.ruta.RutaHandshakeException;
import es.spectral.menu.ruta.RutaMessages;

@Mixin(ServerStatusPinger.class)
public abstract class RutaPingMixin {

    private static final ThreadLocal<ServerData> ESPECTRAL_DATA = new ThreadLocal<>();

    @Inject(method = "pingServer", at = @At("HEAD"))
    private void espectral$beforePing(ServerData data, Runnable onComplete, CallbackInfo ci) {
        ESPECTRAL_DATA.set(data);
        if (data != null && data.ip != null) {
            ServerAddress addr = ServerAddress.parseString(data.ip);
            if (addr != null) {
                Ruta.noteAddress(addr.getHost(), addr.getPort());
            }
        }
    }

    @Redirect(method = "pingServer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/network/Connection;connectToServer(Ljava/net/InetAddress;IZ)Lnet/minecraft/network/Connection;"))
    private Connection espectral$recordAndConnect(InetAddress address, int port, boolean useEpoll)
            throws UnknownHostException {
        ServerData data = ESPECTRAL_DATA.get();
        if (data != null && data.ip != null) {
            ServerAddress addr = ServerAddress.parseString(data.ip);
            if (addr != null) {
                ServerAddresses.record(addr.getHost(), addr.getPort(), address);
            }
        }
        try {
            return Connection.connectToServer(address, port, useEpoll);
        } catch (RutaHandshakeException e) {
            if (data != null) {
                Compat.setServerMotd(data, RutaMessages.status(e.code()));
            }
            throw e;
        } finally {
            Ruta.clearNote();
        }
    }

    @Inject(method = "pingServer", at = @At("RETURN"))
    private void espectral$afterPing(ServerData data, Runnable onComplete, CallbackInfo ci) {
        ESPECTRAL_DATA.remove();
        Ruta.clearNote();
    }
}
