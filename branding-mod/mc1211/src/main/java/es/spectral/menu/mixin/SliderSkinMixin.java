package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.ui.MenuSkin;

/** 1.21-1.21.1 slider skin hook (blitSprite without RenderType/color args). */
@Mixin(AbstractSliderButton.class)
public abstract class SliderSkinMixin {

    @Redirect(
            method = "renderWidget(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V")
    )
    private void espectral$glassSlider(GuiGraphics gfx, ResourceLocation sprite,
            int x, int y, int width, int height) {
        if (!MenuSkin.skinWidgets()) {
            gfx.blitSprite(sprite, x, y, width, height);
            return;
        }
        AbstractWidget widget = (AbstractWidget) (Object) this;
        boolean handle = sprite.getPath().startsWith("widget/slider_handle");
        MenuSkin.paintSlider(gfx, x, y, width, height, handle, widget.isActive(),
                widget.isHoveredOrFocused(), 1.0f);
    }
}
