package es.spectral.menu.mixin;

import java.net.InetSocketAddress;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ruta.Ruta;
import es.spectral.menu.ruta.RutaMessages;

/**
 * Status-ping side of Ruta Espectral (1.21.1-1.21.10: no EventLoopGroupHolder param).
 */
@Mixin(ServerStatusPinger.class)
public abstract class RutaPingMixin {

    @Inject(method = "pingServer", at = @At("HEAD"))
    private void espectral$rutaForgetStaleFailure(ServerData data, Runnable a, Runnable b, CallbackInfo ci) {
        if (data != null) Ruta.clearFailure(data.ip);
    }

    @Inject(method = "onPingFailed", at = @At("TAIL"))
    private void espectral$rutaFailureText(Component reason, ServerData data, CallbackInfo ci) {
        if (data == null) return;
        String code = Ruta.recentFailure(data.ip);
        if (code == null) return;
        data.motd = RutaMessages.status(code);
        data.status = Component.empty();
    }

    @Inject(method = "pingLegacyServer", at = @At("HEAD"), cancellable = true)
    private void espectral$rutaNoDirectLegacyPing(InetSocketAddress resolvedAddress,
            ServerAddress rawAddress, ServerData data, CallbackInfo ci) {
        if (data == null || !Ruta.isRouted(data.ip)) return;
        ci.cancel();
    }
}
