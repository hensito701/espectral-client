package es.spectral.menu.mixin;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.network.Connection;

import es.spectral.menu.geoip.ServerAddresses;
import es.spectral.menu.ruta.Ruta;

@Mixin(targets = "net.minecraft.client.gui.screens.ConnectScreen$1")
public abstract class ConnectScreenRutaMixin {

    private static final ThreadLocal<String> ESPECTRAL_HOST = new ThreadLocal<>();

    @Redirect(method = "run",
            at = @At(value = "INVOKE", target = "Ljava/net/InetAddress;getByName(Ljava/lang/String;)Ljava/net/InetAddress;"))
    private InetAddress espectral$captureHost(String host) throws UnknownHostException {
        ESPECTRAL_HOST.set(host);
        return InetAddress.getByName(host);
    }

    @Redirect(method = "run",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/network/Connection;connectToServer(Ljava/net/InetAddress;IZ)Lnet/minecraft/network/Connection;"))
    private Connection espectral$noteAndConnect(InetAddress address, int port, boolean useEpoll) {
        String host = ESPECTRAL_HOST.get();
        ESPECTRAL_HOST.remove();
        if (host != null && !host.isEmpty()) {
            ServerAddresses.record(host, port, address);
            Ruta.noteAddress(host, port);
        }
        try {
            return Connection.connectToServer(address, port, useEpoll);
        } finally {
            Ruta.clearNote();
        }
    }
}
