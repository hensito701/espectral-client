package es.spectral.menu.mixin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.mojang.blaze3d.font.GlyphProvider;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.providers.BitmapProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * Injects the Espectral badge bitmap glyphs (⚛ and ★) into the default font on
 * MC 1.15.2 (which does not support per-Style custom fonts yet).
 */
@Mixin(FontSet.class)
public abstract class FontSetBadgeMixin {

    private static final ResourceLocation BADGE_SHEET = new ResourceLocation("espectral-menu", "font/badge.png");

    @ModifyVariable(method = "reload", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private List<GlyphProvider> espectral$prependBadgeGlyphs(List<GlyphProvider> providers) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getResourceManager() == null) return providers;
            BitmapProvider.Builder builder = new BitmapProvider.Builder(
                    BADGE_SHEET, 8, 7, Collections.singletonList("\u269B\u2605"));
            GlyphProvider custom = builder.create(mc.getResourceManager());
            if (custom != null) {
                List<GlyphProvider> out = new ArrayList<>(providers.size() + 1);
                out.add(custom);
                out.addAll(providers);
                return out;
            }
        } catch (Throwable ignored) {
        }
        return providers;
    }
}
