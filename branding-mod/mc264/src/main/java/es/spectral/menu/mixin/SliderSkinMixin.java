package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.resources.Identifier;

import es.spectral.menu.ui.MenuSkin;

/**
 * 26.4: out-of-world slider skin. Adapts to 1-arg {@code extractWidgetRenderState}
 * and {@link GuiPipeline} in {@code GuiGraphicsExtractor#blitSprite}.
 */
@Mixin(AbstractSliderButton.class)
public abstract class SliderSkinMixin {

    @Redirect(
            method = "extractWidgetRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIIII)V")
    )
    private void espectral$glassSlider(GuiGraphicsExtractor gfx, GuiPipeline pipeline, Identifier sprite,
            int x, int y, int width, int height, int color) {
        if (!MenuSkin.skinWidgets()) {
            gfx.blitSprite(pipeline, sprite, x, y, width, height, color);
            return;
        }
        AbstractWidget widget = (AbstractWidget) (Object) this;
        boolean handle = sprite.getPath().startsWith("widget/slider_handle");
        MenuSkin.paintSlider(gfx, x, y, width, height, handle, widget.isActive(),
                widget.isHovered() || widget.isFocused(), (color >>> 24) / 255f);
    }
}
