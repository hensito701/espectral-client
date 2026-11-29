package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;

import es.spectral.menu.ui.MenuSkin;

/**
 * 1.21.9-1.21.10: AbstractWidget#alpha is protected (getAlpha() arrived in 1.21.11).
 */
@Mixin(AbstractButton.class)
public abstract class ButtonSkinMixin extends AbstractWidget {

    protected ButtonSkinMixin() {
        super(0, 0, 0, 0, null);
    }

    @Unique
    private float espectral$hover;
    @Unique
    private long espectral$hoverMs;

    @Inject(method = "renderWidget(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"), cancellable = true)
    private void espectral$glassButton(GuiGraphics gfx, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if (!MenuSkin.skinWidgets()) {
            return;
        }
        long now = Util.getMillis();
        float dt = espectral$hoverMs == 0L ? 1f : Math.min(0.1f, (now - espectral$hoverMs) / 1000f);
        espectral$hoverMs = now;
        boolean enabled = this.isActive();
        espectral$hover = MenuSkin.easeHover(espectral$hover, enabled && this.isHoveredOrFocused(), dt);
        MenuSkin.paintButton(gfx, this.getX(), this.getY(), this.getWidth(), this.getHeight(),
                enabled, espectral$hover, this.alpha);
        ((AbstractButton) (Object) this).renderString(gfx, net.minecraft.client.Minecraft.getInstance().font,
                (enabled ? 0xFFFFFF : 0xA0A0A0) | (net.minecraft.util.Mth.ceil(this.alpha * 255.0F) << 24));
        ci.cancel();
    }
}
