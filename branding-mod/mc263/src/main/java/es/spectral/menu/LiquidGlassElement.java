package es.spectral.menu;

import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;

/**
 * Custom deferred GUI quad for a single Liquid Glass panel (26.3 RenderPearl).
 *
 * <p>All optical parameters travel in vertex attributes so every glass chip on
 * screen batches into one draw call and shares one backdrop capture + blur.
 */
final class LiquidGlassElement implements GuiElementRenderState {

    /** Padding (logical px) around the panel for the soft outer drop shadow. */
    static final float SHADOW_PAD = 4.5f;

    private final RenderPipeline pipeline;
    private final Matrix3x2fc pose;
    private final float x;
    private final float y;
    private final float w;
    private final float h;
    private final float radiusPx;
    private final float refractPx;
    private final float blurMix;
    private final float dispersionPx;
    private final int tintArgb;
    private final int rimArgb;
    private final ScreenRectangle scissorArea;
    private final ScreenRectangle bounds;

    LiquidGlassElement(
            RenderPipeline pipeline,
            Matrix3x2fc pose,
            int x,
            int y,
            int w,
            int h,
            float radiusPx,
            float refractPx,
            float blurMix,
            float dispersionPx,
            int tintArgb,
            int rimArgb,
            ScreenRectangle scissorArea) {
        this.pipeline = pipeline;
        this.pose = new Matrix3x2f(pose);
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        this.radiusPx = radiusPx;
        this.refractPx = refractPx;
        this.blurMix = blurMix;
        this.dispersionPx = dispersionPx;
        this.tintArgb = tintArgb;
        this.rimArgb = rimArgb;
        this.scissorArea = scissorArea;
        // Keep bounds strictly on the panel rect so adjacent chips batch together
        // instead of intersecting through shadow padding and splitting passes.
        ScreenRectangle raw = new ScreenRectangle(x, y, w, h).transformMaxBounds(this.pose);
        this.bounds = scissorArea != null ? scissorArea.intersection(raw) : raw;
    }

    @Override
    public void buildVertices(VertexConsumer vc) {
        float hw = w * 0.5f;
        float hh = h * 0.5f;
        float p = SHADOW_PAD;
        int hw4 = packShort(Math.round(hw * 4.0f));
        int hh4 = packShort(Math.round(hh * 4.0f));
        int r16 = packShort(Math.round(Math.max(0.0f, radiusPx) * 16.0f));
        int ref16 = packShort(Math.round(Math.max(0.0f, refractPx) * 16.0f));

        float x0 = x - p;
        float y0 = y - p;
        float x1 = x + w + p;
        float y1 = y + h + p;

        float lx0 = -hw - p;
        float ly0 = -hh - p;
        float lx1 = hw + p;
        float ly1 = hh + p;

        // Counter-clockwise quad matching vanilla BlitRenderState winding.
        vertex(vc, x0, y0, lx0, ly0, hw4, hh4, r16, ref16);
        vertex(vc, x0, y1, lx0, ly1, hw4, hh4, r16, ref16);
        vertex(vc, x1, y1, lx1, ly1, hw4, hh4, r16, ref16);
        vertex(vc, x1, y0, lx1, ly0, hw4, hh4, r16, ref16);
    }

    private void vertex(
            VertexConsumer vc,
            float sx,
            float sy,
            float lx,
            float ly,
            int hw4,
            int hh4,
            int r16,
            int ref16) {
        float nr = (((rimArgb >>> 16) & 0xFF) / 255.0f) * 2.0f - 1.0f;
        float ng = (((rimArgb >>> 8) & 0xFF) / 255.0f) * 2.0f - 1.0f;
        float nb = ((rimArgb & 0xFF) / 255.0f) * 2.0f - 1.0f;
        float ra = ((rimArgb >>> 24) & 0xFF) / 255.0f;
        vc.addVertexWith2DPose(pose, sx, sy)
                .setColor(tintArgb)
                .setUv(lx, ly)
                .setUv1(hw4, hh4)
                .setUv2(r16, ref16)
                .setUv3(blurMix, dispersionPx)
                .setNormal(nr, ng, nb)
                .setLineWidth(ra);
    }

    private static int packShort(int v) {
        return Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
    }

    @Override
    public RenderPipeline pipeline() {
        return pipeline;
    }

    @Override
    public TextureSetup textureSetup() {
        return TextureSetup.noTexture();
    }

    @Override
    public ScreenRectangle scissorArea() {
        return scissorArea;
    }

    @Override
    public ScreenRectangle bounds() {
        return bounds;
    }
}
