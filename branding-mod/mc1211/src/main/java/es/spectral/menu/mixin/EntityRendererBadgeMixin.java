package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;

import es.spectral.menu.cosmetics.Cosmetics;

/** 1.21-1.21.1 nametag badge hook on EntityRenderer#renderNameTag. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererBadgeMixin {

    @ModifyVariable(
            method = "renderNameTag(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/network/chat/Component;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IF)V",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private Component espectral$badgeNameTag(Component displayName, Entity entity) {
        if (displayName == null || entity == null) return displayName;
        return Cosmetics.decorateEntityNameTag(displayName, entity);
    }
}
