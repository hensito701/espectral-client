package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import es.spectral.menu.Compat;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;

/** 1.21-1.21.1: swaps cached 3D voxel model around PlayerRenderer first-person hands. */
@Mixin(PlayerRenderer.class)
public abstract class AvatarRendererMixin {

    @Unique
    private EntityModel<?> espectral$voxelBackup;

    @Unique
    private boolean espectral$slimModel;

    @Inject(
            method = "<init>(Lnet/minecraft/client/renderer/entity/EntityRendererProvider$Context;Z)V",
            at = @At("RETURN")
    )
    private void espectral$captureSlim(EntityRendererProvider.Context context, boolean slim, CallbackInfo ci) {
        this.espectral$slimModel = slim;
    }

    @Unique
    private void espectral$swapIn(PlayerModel<?> voxel) {
        LivingEntityRendererAccessor renderer = (LivingEntityRendererAccessor) (Object) this;
        this.espectral$voxelBackup = renderer.espectral$getModel();
        renderer.espectral$setModel(voxel);
    }

    @Unique
    private void espectral$swapOut() {
        if (this.espectral$voxelBackup != null) {
            ((LivingEntityRendererAccessor) (Object) this)
                    .espectral$setModel(this.espectral$voxelBackup);
            this.espectral$voxelBackup = null;
        }
    }

    @Inject(
            method = "renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V",
            at = @At("HEAD")
    )
    private void espectral$rightHandHead(PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, AbstractClientPlayer player, CallbackInfo ci) {
        this.espectral$voxelBackup = null;
        if (player == null || player.getSkin() == null) return;
        PlayerModel<?> voxel = Compat.voxelForHand(player.getSkin().texture(), this.espectral$slimModel);
        if (voxel == null) return;
        espectral$swapIn(voxel);
    }

    @Inject(
            method = "renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V",
            at = @At("TAIL")
    )
    private void espectral$rightHandTail(PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, AbstractClientPlayer player, CallbackInfo ci) {
        espectral$swapOut();
    }

    @Inject(
            method = "renderLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V",
            at = @At("HEAD")
    )
    private void espectral$leftHandHead(PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, AbstractClientPlayer player, CallbackInfo ci) {
        this.espectral$voxelBackup = null;
        if (player == null || player.getSkin() == null) return;
        PlayerModel<?> voxel = Compat.voxelForHand(player.getSkin().texture(), this.espectral$slimModel);
        if (voxel == null) return;
        espectral$swapIn(voxel);
    }

    @Inject(
            method = "renderLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V",
            at = @At("TAIL")
    )
    private void espectral$leftHandTail(PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, AbstractClientPlayer player, CallbackInfo ci) {
        espectral$swapOut();
    }
}
