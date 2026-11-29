package es.spectral.menu.mixin;

import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.ui.MenuSkin;

/** 1.21.2-1.21.5 slider skin hook (blitSprite takes Function<ResourceLocation, RenderType>). */
@Mixin(AbstractSliderButton.class)
public abstract class SliderSkinMixin {

    @Redirect(
            method = "renderWidget(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Ljava/util/function/Function;Lnet/minecraft/resources/ResourceLocation;IIIII)V")
    )
    private void espectral$glassSlider(GuiGraphics gfx, Function<ResourceLocation, RenderType> renderType,
            ResourceLocation sprite, int x, int y, int width, int height, int color) {
        if (!MenuSkin.skinWidgets()) {
            gfx.blitSprite(renderType, sprite, x, y, width, height, color);
            return;
        }
        AbstractWidget widget = (AbstractWidget) (Object) this;
        boolean handle = sprite.getPath().startsWith("widget/slider_handle");
        MenuSkin.paintSlider(gfx, x, y, width, height, handle, widget.isActive(),
                widget.isHoveredOrFocused(), (color >>> 24) / 255f);
    }
}
