package es.spectral.menu.cosmetics.render;

import java.util.UUID;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.player.PlayerModelPart;

import es.spectral.menu.cosmetics.Loadout;

/** 1.21-1.21.1 cosmetic render layer operating directly on AbstractClientPlayer. */
public final class CosmeticLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {

    private static final String[] SLOTS = {"espalda", "cuello", "cabeza"};

    public CosmeticLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight,
            AbstractClientPlayer player, float limbSwing, float limbSwingAmount, float partialTick,
            float ageInTicks, float netHeadYaw, float headPitch) {
        Minecraft mc = Minecraft.getInstance();
        boolean invisibleToViewer = mc != null && mc.player != null && player.isInvisibleTo(mc.player);
        if (player.isInvisible() || invisibleToViewer || player.isSpectator()) {
            return;
        }
        UUID uuid = player.getUUID();
        if (uuid == null) return;
        Loadout loadout = WearerSims.loadoutFor(uuid);
        if (loadout == null || loadout.isEmpty()) return;

        PlayerModel<AbstractClientPlayer> model = getParentModel();
        poseStack.pushPose();
        for (String slot : SLOTS) {
            String id = loadout.forSlot(slot);
            if (id == null) continue;
            ItemModels.Item item = ItemModels.item(id);
            if (item == null) continue;
            if (hiddenBySkinLayer(item.hideWith, player)) continue;
            draw(poseStack, bufferSource, packedLight, model, player, item);
        }
        poseStack.popPose();
    }

    private static boolean hiddenBySkinLayer(String hideWith, AbstractClientPlayer player) {
        return switch (hideWith) {
            case "hat" -> !player.isModelPartShown(PlayerModelPart.HAT);
            case "cape" -> !player.isModelPartShown(PlayerModelPart.CAPE);
            default -> false;
        };
    }

    private static void draw(PoseStack pose, MultiBufferSource bufferSource, int light,
            PlayerModel<AbstractClientPlayer> model, AbstractClientPlayer player, ItemModels.Item item) {
        for (int i = 0; i < item.parts.size(); i++) {
            ItemModels.Part part = item.parts.get(i);
            ModelPart attachment = attachmentPart(model, part.part);
            if (attachment == null) continue;
            pose.pushPose();
            attachment.translateAndRotate(pose);
            part.setupAnim(player);
            VertexConsumer consumer = bufferSource.getBuffer(part.renderType(ItemModels.texture(item.id)));
            part.renderToBuffer(pose, consumer, light, OverlayTexture.NO_OVERLAY);
            pose.popPose();
        }
    }

    private static ModelPart attachmentPart(PlayerModel<AbstractClientPlayer> model, String part) {
        return switch (part) {
            case "head" -> model.head;
            case "body" -> model.body;
            case "right_arm" -> model.rightArm;
            case "left_arm" -> model.leftArm;
            case "right_leg" -> model.rightLeg;
            case "left_leg" -> model.leftLeg;
            default -> null;
        };
    }
}
