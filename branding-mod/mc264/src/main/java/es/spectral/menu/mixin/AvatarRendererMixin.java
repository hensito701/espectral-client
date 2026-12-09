package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import es.spectral.menu.Compat;
import es.spectral.menu.Skin3dSwap;
import es.spectral.menu.Skin3dSwapHost;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.resources.Identifier;

/**
 * 26.4: 3D Skin Layers — first-person hand half ({@code renderRightHand} /
 * {@code renderLeftHand} were renamed to {@code submitRightHand} /
 * {@code submitLeftHand}).
 */
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin implements Skin3dSwapHost {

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

    @Override
    @Unique
    public EntityModel<?> espectral$voxelBackup() {
        return this.espectral$voxelBackup;
    }

    @Override
    @Unique
    public void espectral$voxelBackup(EntityModel<?> model) {
        this.espectral$voxelBackup = model;
    }

    @Override
    @Unique
    public boolean espectral$slimModel() {
        return this.espectral$slimModel;
    }

    @Inject(
            method = "submitRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V",
            at = @At("HEAD")
    )
    private void espectral$rightHandHead(PoseStack poseStack, SubmitNodeCollector collector,
            int packedLight, Identifier skinId, boolean showSleeve, CallbackInfo ci) {
        this.espectral$voxelBackup = null;
        PlayerModel voxel = Compat.voxelForHand(skinId, this.espectral$slimModel);
        if (voxel == null) return;
        Skin3dSwap.in(this, voxel);
    }

    @Inject(
            method = "submitRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V",
            at = @At("TAIL")
    )
    private void espectral$rightHandTail(PoseStack poseStack, SubmitNodeCollector collector,
            int packedLight, Identifier skinId, boolean showSleeve, CallbackInfo ci) {
        Skin3dSwap.out(this);
    }

    @Inject(
            method = "submitLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V",
            at = @At("HEAD")
    )
    private void espectral$leftHandHead(PoseStack poseStack, SubmitNodeCollector collector,
            int packedLight, Identifier skinId, boolean showSleeve, CallbackInfo ci) {
        this.espectral$voxelBackup = null;
        PlayerModel voxel = Compat.voxelForHand(skinId, this.espectral$slimModel);
        if (voxel == null) return;
        Skin3dSwap.in(this, voxel);
    }

    @Inject(
            method = "submitLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V",
            at = @At("TAIL")
    )
    private void espectral$leftHandTail(PoseStack poseStack, SubmitNodeCollector collector,
            int packedLight, Identifier skinId, boolean showSleeve, CallbackInfo ci) {
        Skin3dSwap.out(this);
    }
}
