package es.spectral.menu.mixin;

import java.util.Map;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.resources.ClientPackSource;
import net.minecraft.server.packs.Pack;
import net.minecraft.server.packs.repository.UnopenedPack;

import es.spectral.menu.EspectralPackResources;

@Mixin(ClientPackSource.class)
public abstract class ClientPackSourceMixin {

    @Inject(method = "loadPacks", at = @At("TAIL"))
    private <T extends UnopenedPack> void espectral$registerBuiltinPack(Map<String, T> map,
            UnopenedPack.UnopenedPackConstructor<T> constructor, CallbackInfo ci) {
        T pack = UnopenedPack.create(EspectralPackResources.PACK_ID, true, new Supplier<Pack>() {
            @Override
            public Pack get() {
                return new EspectralPackResources();
            }
        }, constructor, UnopenedPack.Position.TOP);
        if (pack != null) {
            map.put(EspectralPackResources.PACK_ID, pack);
        }
    }
}
