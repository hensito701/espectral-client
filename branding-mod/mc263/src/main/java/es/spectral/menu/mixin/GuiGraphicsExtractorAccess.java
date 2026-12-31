package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.state.gui.GuiRenderState;

/** Exposes GuiRenderState so LiquidGlass can submit custom SDF glass quads. */
@Mixin(GuiGraphicsExtractor.class)
public interface GuiGraphicsExtractorAccess {

    @Accessor("guiRenderState")
    GuiRenderState espectral$renderState();
}
