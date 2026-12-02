package es.spectral.menu;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.PlayerModelPart;

/**
 * Renders 3D voxelized skin second-layer overlays (hat, jacket, sleeves, pants)
 * when {@code skin3d} is enabled, synced to the player model's limb poses.
 */
public final class Skin3dLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {

    public Skin3dLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int light,
            AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
            float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
        if (player == null || player.isInvisible()
                || !ClientConfig.getInstance().isFeatureEnabled("skin3d")) {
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
        PlayerModel<AbstractClientPlayer> model = this.getParentModel();
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityTranslucent(skin));
        int overlay = LivingEntityRenderer.getOverlayCoords(player, 0.0F);

        if (voxels.hat != null && player.isModelPartShown(PlayerModelPart.HAT)) {
            renderPart(voxels.hat, model.head, poseStack, consumer, light, overlay);
        }
        if (voxels.jacket != null && player.isModelPartShown(PlayerModelPart.JACKET)) {
            renderPart(voxels.jacket, model.body, poseStack, consumer, light, overlay);
        }
        if (voxels.leftSleeve != null && player.isModelPartShown(PlayerModelPart.LEFT_SLEEVE)) {
            renderPart(voxels.leftSleeve, model.leftArm, poseStack, consumer, light, overlay);
        }
        if (voxels.rightSleeve != null && player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE)) {
            renderPart(voxels.rightSleeve, model.rightArm, poseStack, consumer, light, overlay);
        }
        if (voxels.leftPants != null && player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG)) {
            renderPart(voxels.leftPants, model.leftLeg, poseStack, consumer, light, overlay);
        }
        if (voxels.rightPants != null && player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG)) {
            renderPart(voxels.rightPants, model.rightLeg, poseStack, consumer, light, overlay);
        }
    }

    private static void renderPart(ModelPart voxel, ModelPart anchor, PoseStack poseStack,
            VertexConsumer consumer, int light, int overlay) {
        voxel.copyFrom(anchor);
        voxel.render(poseStack, consumer, light, overlay);
    }
}
