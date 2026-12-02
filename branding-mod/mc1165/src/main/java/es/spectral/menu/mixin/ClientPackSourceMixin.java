package es.spectral.menu.mixin;

import java.util.function.Consumer;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.resources.ClientPackSource;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;

import es.spectral.menu.EspectralPackResources;

@Mixin(ClientPackSource.class)
public abstract class ClientPackSourceMixin {

    @Inject(method = "loadPacks", at = @At("TAIL"))
    private void espectral$registerBuiltinPack(Consumer<Pack> consumer, Pack.PackConstructor constructor,
            CallbackInfo ci) {
        Pack pack = Pack.create(EspectralPackResources.PACK_ID, true, new Supplier<PackResources>() {
            @Override
            public PackResources get() {
                return new EspectralPackResources();
            }
        }, constructor, Pack.Position.TOP, PackSource.BUILT_IN);
        if (pack != null) {
            consumer.accept(pack);
        }
    }
}
