package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;

import es.spectral.menu.FullbrightEngine;

@Mixin(LightTexture.class)
public abstract class LightmapFullbrightMixin {

    @Shadow @Final private DynamicTexture lightTexture;
    @Shadow @Final private NativeImage lightPixels;
    @Shadow private boolean updateLightTexture;

    private boolean espectral$wasFullbright;

    @Inject(method = "updateLightTexture", at = @At("HEAD"), cancellable = true)
    private void espectral$fullbright(float partialTicks, CallbackInfo ci) {
        boolean on = FullbrightEngine.isEnabled();
        if (on) {
            if (!espectral$wasFullbright || this.updateLightTexture) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        this.lightPixels.setPixelRGBA(x, y, 0xFFFFFFFF);
                    }
                }
                this.lightTexture.upload();
                this.updateLightTexture = false;
                espectral$wasFullbright = true;
            }
            ci.cancel();
        } else if (espectral$wasFullbright) {
            espectral$wasFullbright = false;
            this.updateLightTexture = true;
        }
    }
}
