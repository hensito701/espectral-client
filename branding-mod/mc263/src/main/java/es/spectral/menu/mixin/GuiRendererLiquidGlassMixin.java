package es.spectral.menu.mixin;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;

import es.spectral.menu.LiquidGlass;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.StagedVertexBuffer;

/**
 * Splits {@code GuiRenderer#executeDrawRange} around any Liquid Glass draw so
 * the framebuffer behind that glass run is captured and blurred before sampling.
 *
 * <p>When no Liquid Glass elements are queued in the range (every non-liquid
 * theme, or overlays off), this returns immediately with zero extra work.
 */
@Mixin(GuiRenderer.class)
public abstract class GuiRendererLiquidGlassMixin {

    @Shadow
    @Final
    private List<?> draws;

    @Shadow
    @Final
    private StagedVertexBuffer vertexBuffer;

    @Unique
    private static final org.slf4j.Logger espectral$LOGGER = org.slf4j.LoggerFactory.getLogger("espectral-menu");
    @Unique
    private static boolean espectral$loggedDrawSkip;
    @Unique
    private static java.lang.reflect.Method espectral$pipelineMethod;
    @Unique
    private static java.lang.reflect.Method espectral$drawMethod;
    @Unique
    private static java.lang.reflect.Method espectral$scissorMethod;
    @Unique
    private static java.lang.reflect.Method espectral$executeDrawMethod;
    @Unique
    private static java.lang.reflect.Method espectral$enableScissorMethod;

    @Inject(
            method = "executeDrawRange(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/pipeline/RenderTarget;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;II)V",
            at = @At("HEAD"),
            cancellable = true)
    private void espectral$splitForLiquidGlass(
            Supplier<String> label,
            RenderTarget target,
            com.mojang.renderpearl.api.buffers.GpuBufferSlice dynamicTransforms,
            int start,
            int end,
            CallbackInfo ci) {
        boolean hasGlass = false;
        for (int i = start; i < end; i++) {
            Object draw = this.draws.get(i);
            if (LiquidGlass.isGlassPipeline(espectral$drawPipeline(draw))) {
                hasGlass = true;
                break;
            }
        }
        if (!hasGlass) {
            return;
        }
        ci.cancel();
        // Refresh the backdrop capture at most once per executeDrawRange so
        // interleaved buttons and text reuse the single sharp/blur pyramid.
        LiquidGlass.invalidateCapture();

        int i = start;
        while (i < end) {
            int runStart = i;
            boolean glass = LiquidGlass.isGlassPipeline(espectral$drawPipeline(this.draws.get(i)));
            while (i < end && LiquidGlass.isGlassPipeline(espectral$drawPipeline(this.draws.get(i))) == glass) {
                i++;
            }
            if (glass) {
                if (!LiquidGlass.captureAndBlur(target)) {
                    if (!espectral$loggedDrawSkip) {
                        espectral$loggedDrawSkip = true;
                        espectral$LOGGER.warn("Skipping Liquid Glass draw run after capture/blur failure; subsequent frames will use rounded fallback.");
                    }
                    continue;
                }
                CompiledRenderPipeline compiled = LiquidGlass.compiledGlass();
                if (compiled == null) {
                    if (!espectral$loggedDrawSkip) {
                        espectral$loggedDrawSkip = true;
                        espectral$LOGGER.warn("Skipping Liquid Glass draw run because GLASS_PIPELINE compiled to null; subsequent frames will use rounded fallback.");
                    }
                    continue;
                }
                espectral$loggedDrawSkip = false;
                espectral$executeGlassRun(label, target, dynamicTransforms, compiled, runStart, i);
            } else {
                espectral$executeVanillaRun(label, target, dynamicTransforms, runStart, i);
                // Any non-glass draw changes the pixels behind subsequent glass runs in this range.
                LiquidGlass.invalidateCapture();
            }
        }
    }

    @Unique
    private void espectral$executeVanillaRun(
            Supplier<String> label,
            RenderTarget target,
            com.mojang.renderpearl.api.buffers.GpuBufferSlice dynamicTransforms,
            int runStart,
            int runEnd) {
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label,
                target.getColorTextureView(),
                Optional.empty(),
                target.hasDepth() ? target.getDepthTextureView() : null,
                OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransforms);
            for (int j = runStart; j < runEnd; j++) {
                espectral$invokeExecuteDraw(this.draws.get(j), pass);
            }
        }
    }

    @Unique
    private void espectral$executeGlassRun(
            Supplier<String> label,
            RenderTarget target,
            com.mojang.renderpearl.api.buffers.GpuBufferSlice dynamicTransforms,
            CompiledRenderPipeline compiled,
            int runStart,
            int runEnd) {
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label,
                target.getColorTextureView(),
                Optional.empty(),
                target.hasDepth() ? target.getDepthTextureView() : null,
                OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransforms);
            pass.setPipeline(compiled);
            pass.setUniform("Sampler0", LiquidGlass.sharpView(), linear);
            pass.setUniform("Sampler1", LiquidGlass.blurView(), linear);
            for (int j = runStart; j < runEnd; j++) {
                Object drawObj = this.draws.get(j);
                StagedVertexBuffer.Draw vbDraw = espectral$vbDraw(drawObj);
                StagedVertexBuffer.ExecuteInfo info = this.vertexBuffer.getExecuteInfo(vbDraw);
                if (info == null) {
                    continue;
                }
                pass.setVertexBuffer(0, info.vertexBuffer().slice());
                ScreenRectangle scissor = espectral$drawScissor(drawObj);
                if (scissor != null) {
                    espectral$invokeEnableScissor(scissor, pass);
                } else {
                    pass.disableScissor();
                }
                pass.setIndexBuffer(info.indexBuffer(), info.indexType());
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0);
            }
        }
    }

    @Unique
    private static com.mojang.renderpearl.api.pipeline.RenderPipeline espectral$drawPipeline(Object draw) {
        try {
            var m = espectral$pipelineMethod;
            if (m == null) {
                m = draw.getClass().getMethod("pipeline");
                espectral$pipelineMethod = m;
            }
            return (com.mojang.renderpearl.api.pipeline.RenderPipeline) m.invoke(draw);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    @Unique
    private static StagedVertexBuffer.Draw espectral$vbDraw(Object draw) {
        try {
            var m = espectral$drawMethod;
            if (m == null) {
                m = draw.getClass().getMethod("draw");
                espectral$drawMethod = m;
            }
            return (StagedVertexBuffer.Draw) m.invoke(draw);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("GuiRenderer.Draw.draw() missing", e);
        }
    }

    @Unique
    private static ScreenRectangle espectral$drawScissor(Object draw) {
        try {
            var m = espectral$scissorMethod;
            if (m == null) {
                m = draw.getClass().getMethod("scissorArea");
                espectral$scissorMethod = m;
            }
            return (ScreenRectangle) m.invoke(draw);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    @Unique
    private void espectral$invokeExecuteDraw(Object draw, RenderPass pass) {
        try {
            var m = espectral$executeDrawMethod;
            if (m == null) {
                m = GuiRenderer.class.getDeclaredMethod("executeDraw", draw.getClass(), RenderPass.class);
                m.setAccessible(true);
                espectral$executeDrawMethod = m;
            }
            m.invoke(this, draw, pass);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed invoking GuiRenderer.executeDraw", e);
        }
    }

    @Unique
    private void espectral$invokeEnableScissor(ScreenRectangle scissor, RenderPass pass) {
        try {
            var m = espectral$enableScissorMethod;
            if (m == null) {
                m = GuiRenderer.class.getDeclaredMethod("enableScissor", ScreenRectangle.class, RenderPass.class);
                m.setAccessible(true);
                espectral$enableScissorMethod = m;
            }
            m.invoke(this, scissor, pass);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed invoking GuiRenderer.enableScissor", e);
        }
    }
}
