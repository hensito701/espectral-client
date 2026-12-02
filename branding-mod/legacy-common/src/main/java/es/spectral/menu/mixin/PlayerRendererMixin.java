package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Skin3dLayer;
import es.spectral.menu.SkinModelCache;
import es.spectral.menu.cosmetics.render.CosmeticLayer;

@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererMixin
        extends LivingEntityRenderer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {

    protected PlayerRendererMixin(EntityRenderDispatcher dispatcher,
            PlayerModel<AbstractClientPlayer> model, float shadowRadius) {
        super(dispatcher, model, shadowRadius);
    }

    @Inject(method = "<init>(Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;Z)V", at = @At("TAIL"))
    private void espectral$addLayers(EntityRenderDispatcher dispatcher, boolean slim, CallbackInfo ci) {
        this.addLayer(new Skin3dLayer(this));
        this.addLayer(new CosmeticLayer(this));
    }

    @Inject(method = "setModelProperties", at = @At("TAIL"))
    private void espectral$hideFlatOverlaysForSkin3d(AbstractClientPlayer player, CallbackInfo ci) {
        if (player == null || !ClientConfig.getInstance().isFeatureEnabled("skin3d")) {
            return;
        }
        ResourceLocation skin = player.getSkinTextureLocation();
        if (skin == null) {
            return;
        }
        boolean slim = "slim".equals(player.getModelName());
        SkinModelCache.VoxelSet voxels = SkinModelCache.getOrBuild(
                net.minecraft.client.Minecraft.getInstance(), skin, slim);
        if (voxels == null) {
            return;
        }
        PlayerModel<AbstractClientPlayer> model = this.getModel();
        if (voxels.hat != null) model.hat.visible = false;
        if (voxels.jacket != null) model.jacket.visible = false;
        if (voxels.leftSleeve != null) model.leftSleeve.visible = false;
        if (voxels.rightSleeve != null) model.rightSleeve.visible = false;
        if (voxels.leftPants != null) model.leftPants.visible = false;
        if (voxels.rightPants != null) model.rightPants.visible = false;
    }

    @Inject(method = "render(Lnet/minecraft/client/player/AbstractClientPlayer;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"))
    private void espectral$dummyTouch(AbstractClientPlayer player, float yaw, float partialTicks,
            PoseStack poseStack, MultiBufferSource buffer, int light, CallbackInfo ci) {
        // Keeps the SkinModelCache / CosmeticLayer warmed on render without extra hooks.
    }
}
