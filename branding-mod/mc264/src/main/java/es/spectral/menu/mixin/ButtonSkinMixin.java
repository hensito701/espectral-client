package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.util.Util;

import es.spectral.menu.localserver.LocalServerButtonStyle;
import es.spectral.menu.ui.MenuSkin;

/**
 * 26.4: out-of-world dark-glass button skin ({@code isHoveredOrFocused()} was
 * removed in favour of {@code isHovered() || isFocused()}).
 */
@Mixin(AbstractButton.class)
public abstract class ButtonSkinMixin {

    @Unique
    private float espectral$hover;
    @Unique
    private long espectral$hoverMs;

    @Inject(method = "extractDefaultSprite(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("HEAD"), cancellable = true)
    private void espectral$glassButton(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        boolean custom = LocalServerButtonStyle.isStyled(this);
        if (!custom && !MenuSkin.skinWidgets()) {
            return;
        }
        AbstractWidget widget = (AbstractWidget) (Object) this;
        long now = Util.getMillis();
        float dt = espectral$hoverMs == 0L ? 1f : Math.min(0.1f, (now - espectral$hoverMs) / 1000f);
        espectral$hoverMs = now;
        boolean enabled = widget.isActive();
        boolean hot = widget.isHovered() || widget.isFocused();
        espectral$hover = MenuSkin.easeHover(espectral$hover, enabled && hot, dt);
        if (custom && LocalServerButtonStyle.paintIfStyled(this, gfx,
                widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight(),
                enabled, espectral$hover, widget.getAlpha())) {
            ci.cancel();
            return;
        }
        MenuSkin.paintButton(gfx, widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight(),
                enabled, espectral$hover, widget.getAlpha());
        ci.cancel();
    }
}
