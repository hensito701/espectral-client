package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ImageButton;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;
import es.spectral.menu.ui.MenuSkin;
import es.spectral.menu.ui.SuiteTheme;

@Mixin(AbstractWidget.class)
public abstract class ButtonSkinMixin {

    @Shadow public int x;
    @Shadow public int y;
    @Shadow protected int width;
    @Shadow protected int height;
    @Shadow public boolean active;
    @Shadow protected float alpha;
    @Shadow public abstract boolean isHovered();
    @Shadow public abstract Component getMessage();

    private float espectral$hover;
    private long espectral$lastMs = -1L;

    @Inject(method = "renderButton", at = @At("HEAD"), cancellable = true)
    private void espectral$skinButton(PoseStack poseStack, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        Object self = this;
        if (!MenuSkin.skinWidgets() || self instanceof ImageButton
                || (!(self instanceof AbstractButton) && !(self instanceof AbstractSliderButton))) {
            return;
        }
        long now = Util.getMillis();
        float dt = espectral$lastMs < 0L ? 0.0F : Math.min(0.1F, (now - espectral$lastMs) / 1000.0F);
        espectral$lastMs = now;
        boolean hot = this.active && this.isHovered();
        espectral$hover = MenuSkin.easeHover(espectral$hover, hot, dt);

        if (self instanceof AbstractSliderButton) {
            MenuSkin.paintSlider(poseStack, this.x, this.y, this.width, this.height, false, this.active, hot, this.alpha);
            double v = ((SliderValueAccess) self).espectral$value();
            int hx = this.x + (int) (v * (double) (this.width - 8));
            MenuSkin.paintSlider(poseStack, hx, this.y, 8, this.height, true, this.active, hot, this.alpha);
        } else {
            MenuSkin.paintButton(poseStack, this.x, this.y, this.width, this.height, this.active, espectral$hover, this.alpha);
        }

        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        int color = this.active
                ? SuiteTheme.lerpArgb(SuiteTheme.TEXT, SuiteTheme.accentBright(), espectral$hover)
                : SuiteTheme.TEXT_DIM;
        int a = Math.max(4, Math.min(255, Math.round(this.alpha * 255.0F)));
        color = (a << 24) | (color & 0xFFFFFF);
        Compat.uiTextCentered(poseStack, font, this.getMessage(),
                this.x + this.width / 2, this.y + (this.height - 8) / 2, color, true);
        ci.cancel();
    }
}
