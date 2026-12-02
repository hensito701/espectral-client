package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import es.spectral.menu.Compat;
import es.spectral.menu.cosmetics.Cosmetics;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererBadgeMixin<T extends Entity> {

    @ModifyVariable(method = "renderNameTag", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private String espectral$decorateNameTag(String name, T entity) {
        if (entity instanceof Player && name != null) {
            Component decorated = Cosmetics.decorateNameTag(Compat.literal(name), entity.getUUID());
            if (decorated != null) {
                return decorated.getColoredString();
            }
        }
        return name;
    }
}
