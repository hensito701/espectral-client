package es.spectral.menu.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.core.ClientAsset;

import es.spectral.menu.SkinModelCache;

/**
 * 26.4: {@code SkinTextureDownloader} uploads skins via {@code TextureResources}
 * and closes the {@link NativeImage} immediately, so {@code TextureManager} no
 * longer holds a readable CPU image. Capturing a lightweight opacity snapshot
 * here keeps 3D Skin Layers working without GPU readback.
 */
@Mixin(SkinTextureDownloader.class)
public abstract class SkinTextureDownloaderMixin {

    @Inject(
            method = "registerTextureInManager(Lnet/minecraft/core/ClientAsset$Texture;Lcom/mojang/blaze3d/platform/NativeImage;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD")
    )
    private void espectral$captureSkinPixels(ClientAsset.Texture texture, NativeImage image,
            CallbackInfoReturnable<CompletableFuture<ClientAsset.Texture>> cir) {
        if (texture != null && image != null) {
            SkinModelCache.recordSkinPixels(texture.texturePath(), image);
        }
    }
}
