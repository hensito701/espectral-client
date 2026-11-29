package es.spectral.menu.cosmetics.render;

import java.util.UUID;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;

import es.spectral.menu.cosmetics.Loadout;

/** 1.21.2-1.21.8 cosmetic render layer using MultiBufferSource. */
public final class CosmeticLayer extends RenderLayer<PlayerRenderState, PlayerModel> {

    private static final String[] SLOTS = {"espalda", "cuello", "cabeza"};

    public CosmeticLayer(RenderLayerParent<PlayerRenderState, PlayerModel> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight,
            PlayerRenderState state, float yRot, float xRot) {
        if (state.isInvisible || state.isInvisibleToPlayer || state.isSpectator) {
            return;
        }
        UUID uuid = WearerSims.uuidOf(state);
        if (uuid == null) return;
        Loadout loadout = WearerSims.loadoutFor(uuid);
        if (loadout == null || loadout.isEmpty()) return;

        PlayerModel model = getParentModel();
        poseStack.pushPose();
        model.root().translateAndRotate(poseStack);
        for (String slot : SLOTS) {
            String id = loadout.forSlot(slot);
            if (id == null) continue;
            ItemModels.Item item = ItemModels.item(id);
            if (item == null) continue;
            if (hiddenBySkinLayer(item.hideWith, state)) continue;
            draw(poseStack, bufferSource, packedLight, model, state, item);
        }
        poseStack.popPose();
    }

    private static boolean hiddenBySkinLayer(String hideWith, PlayerRenderState state) {
        return switch (hideWith) {
            case "hat" -> !state.showHat;
            case "cape" -> !state.showCape;
            default -> false;
        };
    }

    private static void draw(PoseStack pose, MultiBufferSource bufferSource, int light,
            PlayerModel model, PlayerRenderState state, ItemModels.Item item) {
        for (int i = 0; i < item.parts.size(); i++) {
            ItemModels.Part part = item.parts.get(i);
            ModelPart attachment = attachmentPart(model, part.part);
            if (attachment == null) continue;
            pose.pushPose();
            attachment.translateAndRotate(pose);
            part.setupAnim(state);
            VertexConsumer consumer = bufferSource.getBuffer(part.renderType(ItemModels.texture(item.id)));
            part.renderToBuffer(pose, consumer, light, OverlayTexture.NO_OVERLAY);
            pose.popPose();
        }
    }

    private static ModelPart attachmentPart(PlayerModel model, String part) {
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
