package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;

import es.spectral.menu.cosmetics.render.CosmeticLayer;

/** 1.21-1.21.1: registers CosmeticLayer on PlayerRenderer. */
@Mixin(PlayerRenderer.class)
public abstract class CosmeticLayerMixin {

    @Inject(
            method = "<init>(Lnet/minecraft/client/renderer/entity/EntityRendererProvider$Context;Z)V",
            at = @At("RETURN")
    )
    private void espectral$addCosmeticLayer(EntityRendererProvider.Context context, boolean slim, CallbackInfo ci) {
        LivingEntityRenderer<?, ?> self = (LivingEntityRenderer<?, ?>) (Object) this;
        @SuppressWarnings("unchecked")
        RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent =
                (RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>>) self;
        ((LivingEntityLayerAccess) self).espectral$addLayer(new CosmeticLayer(parent));
    }
}
