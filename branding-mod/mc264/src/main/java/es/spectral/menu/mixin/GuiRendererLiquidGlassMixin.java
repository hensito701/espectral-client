package es.spectral.menu.mixin;

import java.util.List;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;

import es.spectral.menu.LiquidGlass;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;

/** Splits GuiRenderer#executeDrawRange around Liquid Glass draws on 26.4. */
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
            if (LiquidGlass.isGlassPipeline(espectral$drawPipeline(this.draws.get(i)))) {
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
                if (espectral$executeGlassRun(label, target, dynamicTransforms, runStart, i)) {
                    espectral$loggedDrawSkip = false;
                }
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
        // Vanilla 26.4 GuiRenderer#executeDrawRange opens COLOR_ONLY (no depth attachment);
        // matching it avoids compiling duplicate COLOR_DEPTH pipelines or failing on non-D32_FLOAT targets.
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label, RenderPassLayouts.COLOR_ONLY, target.getColorTextureView())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransforms);
            for (int j = runStart; j < runEnd; j++) {
                espectral$invokeExecuteDraw(this.draws.get(j), pass);
            }
        }
    }

    @Unique
    private boolean espectral$executeGlassRun(
            Supplier<String> label,
            RenderTarget target,
            com.mojang.renderpearl.api.buffers.GpuBufferSlice dynamicTransforms,
            int runStart,
            int runEnd) {
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label, RenderPassLayouts.COLOR_ONLY, target.getColorTextureView())) {
            CompiledRenderPipeline compiled = LiquidGlass.compiledGlass(pass.activeSubpass());
            if (compiled == null) {
                if (!espectral$loggedDrawSkip) {
                    espectral$loggedDrawSkip = true;
                    espectral$LOGGER.warn("Skipping Liquid Glass draw run because GLASS_PIPELINE compiled to null; subsequent frames will use rounded fallback.");
                }
                return false;
            }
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
                ScreenRectangle scissor = espectral$drawScissor(drawObj);
                if (scissor != null) {
                    if (!espectral$invokeEnableScissor(scissor, pass)) {
                        continue;
                    }
                } else {
                    pass.disableScissor();
                }
                pass.setVertexBuffer(0, info.vertexBuffer().slice());
                pass.setIndexBuffer(info.indexBuffer(), info.indexType());
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0);
            }
            return true;
        }
    }

    @Unique
    private static RenderPipeline espectral$drawPipeline(Object draw) {
        try {
            var m = espectral$pipelineMethod;
            if (m == null) {
                m = draw.getClass().getMethod("pipeline");
                espectral$pipelineMethod = m;
            }
            return (RenderPipeline) m.invoke(draw);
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
    private boolean espectral$invokeEnableScissor(ScreenRectangle scissor, RenderPass pass) {
        try {
            var m = espectral$enableScissorMethod;
            if (m == null) {
                m = GuiRenderer.class.getDeclaredMethod("tryEnableScissor", ScreenRectangle.class, RenderPass.class);
                m.setAccessible(true);
                espectral$enableScissorMethod = m;
            }
            return Boolean.TRUE.equals(m.invoke(this, scissor, pass));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed invoking GuiRenderer.tryEnableScissor", e);
        }
    }
}
