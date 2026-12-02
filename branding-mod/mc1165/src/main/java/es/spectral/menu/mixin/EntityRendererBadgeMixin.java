package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;

import es.spectral.menu.cosmetics.Cosmetics;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererBadgeMixin<T extends Entity> {

    @ModifyVariable(method = "renderNameTag", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component espectral$decorateNameTag(Component name, T entity) {
        return Cosmetics.decorateEntityNameTag(name, entity);
    }
}
