package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.renderer.texture.HttpTexture;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.SkinModelCache;

@Mixin(HttpTexture.class)
public abstract class HttpTextureMixin {

    @Inject(method = "upload", at = @At("HEAD"))
    private void espectral$captureSkinPixels(NativeImage image, CallbackInfo ci) {
        if (image == null) {
            return;
        }
        ResourceLocation location = ((SimpleTextureAccessor) this).espectral$location();
        if (location != null) {
            SkinModelCache.captureSkin(location, image);
        }
    }
}
