package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.world.entity.LivingEntity;

import es.spectral.menu.EmoteEngine;

/** 1.21-1.21.1 emote pose hook on PlayerModel#setupAnim(LivingEntity, ...). */
@Mixin(PlayerModel.class)
public abstract class PlayerModelEmoteMixin {

    @Inject(
            method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
            at = @At("TAIL")
    )
    private void espectral$emotePose(LivingEntity entity, float limbSwing, float limbSwingAmount,
            float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        EmoteEngine.getInstance().pose((PlayerModel<?>) (Object) this, entity);
    }
}
