package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.ClientBrandRetriever;

import es.spectral.menu.EspectralBrand;

@Mixin(ClientBrandRetriever.class)
public final class ClientBrandMixin {

    @Inject(method = "getClientModName", at = @At("RETURN"), cancellable = true, remap = false)
    private static void espectral$brand(CallbackInfoReturnable<String> cir) {
        cir.setReturnValue(EspectralBrand.brand());
    }
}
