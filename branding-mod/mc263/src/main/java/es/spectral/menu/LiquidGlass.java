package es.spectral.menu;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import es.spectral.menu.mixin.GuiGraphicsExtractorAccess;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

/**
 * Real-time Liquid Glass renderer for Minecraft 26.3 (RenderPearl: OpenGL + Vulkan).
 *
 * <p>Uses a single off-screen copy of the main render target color texture plus a
 * two-level Dual Kawase blur pyramid (full → ½ → ¼ → ½). Every Liquid Glass panel
 * is submitted as a deferred {@link LiquidGlassElement} and rendered by
 * {@code GuiRendererLiquidGlassMixin} inside its own split pass so it samples the
 * pixels already committed behind it — including world geometry, Iris shaders,
 * and earlier HUD layers.
 *
 * <p>Zero cost when unused: targets and pipelines are allocated lazily on the
 * first Liquid Glass draw. Any shader/GPU failure disables the effect for the
 * session and falls back cleanly to rounded tinted boxes.
 */
public final class LiquidGlass {

    private static final Logger LOGGER = LoggerFactory.getLogger("espectral-menu");

    private static final VertexFormat GLASS_FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("UV1", GpuFormat.RG16_SINT)
            .addAttribute("UV2", GpuFormat.RG16_SINT)
            .addAttribute("UV3", GpuFormat.RG32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGBA8_SNORM)
            .addAttribute("LineWidth", GpuFormat.R32_FLOAT)
            .build();

    private static final Identifier SHADER_GLASS_VERT = Identifier.fromNamespaceAndPath("espectral-menu", "core/liquid_glass");
    private static final Identifier SHADER_GLASS_FRAG = Identifier.fromNamespaceAndPath("espectral-menu", "core/liquid_glass");
    private static final Identifier SHADER_BLUR_VERT = Identifier.fromNamespaceAndPath("espectral-menu", "core/kawase_blur");
    private static final Identifier SHADER_BLUR_DOWN = Identifier.fromNamespaceAndPath("espectral-menu", "core/kawase_down");
    private static final Identifier SHADER_BLUR_UP = Identifier.fromNamespaceAndPath("espectral-menu", "core/kawase_up");

    public static final RenderPipeline GLASS_PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("espectral-menu", "pipeline/liquid_glass"))
            .withVertexShader(SHADER_GLASS_VERT)
            .withFragmentShader(SHADER_GLASS_FRAG)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexBinding(0, GLASS_FORMAT)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.empty())
            .withCull(false)
            .build();

    private static final RenderPipeline DOWN_PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("espectral-menu", "pipeline/kawase_down"))
            .withVertexShader(SHADER_BLUR_VERT)
            .withFragmentShader(SHADER_BLUR_DOWN)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(Optional.empty())
            .withCull(false)
            .build();

    private static final RenderPipeline UP_PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("espectral-menu", "pipeline/kawase_up"))
            .withVertexShader(SHADER_BLUR_VERT)
            .withFragmentShader(SHADER_BLUR_UP)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(Optional.empty())
            .withCull(false)
            .build();

    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private static final long RETRY_COOLDOWN_MS = 3000L;

    private static boolean permanentlyDisabled;
    private static int consecutiveFailures;
    private static long retryAfterMs;
    private static volatile boolean reloadPending;
    private static Field scissorStackField;
    private static Method scissorPeekMethod;
    private static boolean scissorLookupFailed;
    private static PipelineCache pipelineCache;
    private static GpuDevice cachedDevice;

    private static int targetW;
    private static int targetH;
    private static GpuFormat targetFormat;
    private static long captureEpoch;
    private static long lastCapturedEpoch = -1L;
    private static GpuTexture lastCapturedSrc;

    private static GpuTexture sharpTex;
    private static GpuTextureView sharpView;
    private static GpuTexture halfTex;
    private static GpuTextureView halfView;
    private static GpuTexture quarterTex;
    private static GpuTextureView quarterView;
    private static GpuTexture halfOutTex;
    private static GpuTextureView halfOutView;

    private LiquidGlass() {}

    public static boolean isGlassPipeline(RenderPipeline pipeline) {
        return pipeline == GLASS_PIPELINE;
    }

    /** Attempts to queue a Liquid Glass quad; returns false if unavailable. */
    public static boolean submit(
            GuiGraphicsExtractor extractor,
            int x,
            int y,
            int w,
            int h,
            float radiusPx,
            int tintArgb,
            float blurMix,
            float refractPx,
            float dispersionPx,
            int rimArgb) {
        if (extractor == null || w <= 0 || h <= 0) {
            return false;
        }
        if ((tintArgb >>> 24) == 0 && (rimArgb >>> 24) == 0) {
            return false;
        }
        applyPendingReload();
        if (isPaused()) {
            return false;
        }
        if (RenderSystem.tryGetDevice() == null) {
            return false;
        }
        try {
            // Confirm shaders compile lazily before emitting draws so a bad GPU/driver
            // drops cleanly to the fallback on the very first frame.
            if (compiledGlass() == null) {
                return false;
            }
            var state = ((GuiGraphicsExtractorAccess) extractor).espectral$renderState();
            state.addGuiElement(new LiquidGlassElement(
                    GLASS_PIPELINE,
                    extractor.pose(),
                    x, y, w, h,
                    radiusPx, refractPx, blurMix, dispersionPx, tintArgb, rimArgb,
                    peekScissor(extractor)));
            return true;
        } catch (Throwable t) {
            recordFailure("submit failed", t);
            return false;
        }
    }

    /** Invalidates the cached scene capture so the next glass run refreshes it. */
    public static void invalidateCapture() {
        captureEpoch++;
    }

    /** Requests a safe render-thread reset on the next draw after resource reload. */
    public static void requestReloadReset() {
        reloadPending = true;
    }

    /** Captures {@code main} and runs the Dual Kawase blur pyramid at most once per epoch/target. Render thread only. */
    public static boolean captureAndBlur(RenderTarget main) {
        applyPendingReload();
        if (main == null) {
            return false;
        }
        GpuTexture src = main.getColorTexture();
        if (src == null || main.width <= 0 || main.height <= 0) {
            return false;
        }
        // Clear transient cooldown on target resize so recovering from a resize/format switch is immediate.
        if (!permanentlyDisabled && (main.width != targetW || main.height != targetH || src.getFormat() != targetFormat)) {
            retryAfterMs = 0L;
        }
        if (isPaused()) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            return false;
        }
        if (sharpTex != null
                && lastCapturedEpoch == captureEpoch
                && lastCapturedSrc == src
                && targetW == main.width
                && targetH == main.height
                && targetFormat == src.getFormat()) {
            return true;
        }
        try {
            ensureDeviceAndPipelines(device);
            ensureTargets(device, main.width, main.height, src.getFormat());
            CompiledRenderPipeline down = pipelineCache.get(DOWN_PIPELINE);
            CompiledRenderPipeline up = pipelineCache.get(UP_PIPELINE);
            if (down == null || up == null) {
                recordFailure("blur pipeline unavailable", new IllegalStateException("DOWN/UP pipeline compiled to null"));
                return false;
            }
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            CommandEncoder encoder = device.createCommandEncoder();

            // 1. Copy committed framebuffer into our sharp refraction texture.
            encoder.copyTextureToTexture(src, sharpTex, 0, 0, 0, 0, 0, main.width, main.height);

            // 2. Dual Kawase downsample: full -> ½ -> ¼.
            runBlurPass(encoder, "espectral_glass_down1", halfView, down, sharpView, linear);
            runBlurPass(encoder, "espectral_glass_down2", quarterView, down, halfView, linear);

            // 3. Dual Kawase upsample: ¼ -> ½ (silky smooth frosted glass interior).
            runBlurPass(encoder, "espectral_glass_up1", halfOutView, up, quarterView, linear);
            lastCapturedEpoch = captureEpoch;
            lastCapturedSrc = src;
            consecutiveFailures = 0;
            retryAfterMs = 0L;
            return true;
        } catch (Throwable t) {
            recordFailure("capture/blur failed", t);
            return false;
        }
    }

    private static void runBlurPass(
            CommandEncoder encoder,
            String label,
            GpuTextureView output,
            CompiledRenderPipeline pipeline,
            GpuTextureView input,
            GpuSampler sampler) {
        try (RenderPass pass = encoder.createRenderPass(() -> label, output, Optional.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("Sampler0", input, sampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    public static CompiledRenderPipeline compiledGlass() {
        applyPendingReload();
        GpuDevice device = RenderSystem.tryGetDevice();
        if (isPaused() || device == null) {
            return null;
        }
        try {
            ensureDeviceAndPipelines(device);
            CompiledRenderPipeline compiled = pipelineCache.get(GLASS_PIPELINE);
            if (compiled == null) {
                recordFailure("shader compile returned null", new IllegalStateException("GLASS_PIPELINE compiled to null"));
            }
            return compiled;
        } catch (Throwable t) {
            recordFailure("shader compile failed", t);
            return null;
        }
    }

    public static GpuTextureView sharpView() {
        return sharpView;
    }

    public static GpuTextureView blurView() {
        return halfOutView;
    }

    private static void ensureDeviceAndPipelines(GpuDevice device) {
        if (cachedDevice == device && pipelineCache != null) {
            return;
        }
        closeResources();
        cachedDevice = device;
        pipelineCache = new PipelineCache(device, new ClasspathShaderSource());
    }

    private static void ensureTargets(GpuDevice device, int w, int h, GpuFormat format) {
        if (sharpTex != null && w == targetW && h == targetH && format == targetFormat) {
            return;
        }
        closeTargets();
        int hw = Math.max(1, w / 2);
        int hh = Math.max(1, h / 2);
        int qw = Math.max(1, hw / 2);
        int qh = Math.max(1, hh / 2);

        sharpTex = device.createTexture("espectral_glass_sharp",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, format, w, h, 1, 1);
        sharpView = device.createTextureView(sharpTex);

        int blurUsage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING;
        halfTex = device.createTexture("espectral_glass_half", blurUsage, format, hw, hh, 1, 1);
        halfView = device.createTextureView(halfTex);

        quarterTex = device.createTexture("espectral_glass_quarter", blurUsage, format, qw, qh, 1, 1);
        quarterView = device.createTextureView(quarterTex);

        halfOutTex = device.createTexture("espectral_glass_half_out", blurUsage, format, hw, hh, 1, 1);
        halfOutView = device.createTextureView(halfOutTex);

        targetW = w;
        targetH = h;
        targetFormat = format;
    }

    private static boolean isPaused() {
        return permanentlyDisabled || System.currentTimeMillis() < retryAfterMs;
    }

    private static void applyPendingReload() {
        if (reloadPending && RenderSystem.isOnRenderThread()) {
            reloadPending = false;
            permanentlyDisabled = false;
            consecutiveFailures = 0;
            retryAfterMs = 0L;
            closeResources();
        }
    }

    private static ScreenRectangle peekScissor(GuiGraphicsExtractor extractor) {
        if (scissorLookupFailed) {
            return null;
        }
        try {
            Field f = scissorStackField;
            if (f == null) {
                f = GuiGraphicsExtractor.class.getDeclaredField("scissorStack");
                f.setAccessible(true);
                scissorStackField = f;
            }
            Object stack = f.get(extractor);
            if (stack == null) {
                return null;
            }
            Method m = scissorPeekMethod;
            if (m == null) {
                m = stack.getClass().getMethod("peek");
                m.setAccessible(true);
                scissorPeekMethod = m;
            }
            return (ScreenRectangle) m.invoke(stack);
        } catch (ReflectiveOperationException e) {
            scissorLookupFailed = true;
            LOGGER.warn("Liquid Glass scissor lookup unavailable: {}", e.toString());
            return null;
        }
    }

    private static void recordFailure(String reason, Throwable t) {
        consecutiveFailures++;
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            if (!permanentlyDisabled) {
                permanentlyDisabled = true;
                LOGGER.warn("Liquid Glass permanently disabled after {} failures ({}): falling back to rounded glass — {}",
                        consecutiveFailures, reason, t.toString());
                closeResources();
            }
        } else {
            retryAfterMs = System.currentTimeMillis() + RETRY_COOLDOWN_MS;
            LOGGER.warn("Liquid Glass transient failure {}/{} ({}): backing off {} ms — {}",
                    consecutiveFailures, MAX_CONSECUTIVE_FAILURES, reason, RETRY_COOLDOWN_MS, t.toString());
            closeTargets();
        }
    }

    private static void closeTargets() {
        if (sharpView != null) { sharpView.close(); sharpView = null; }
        if (sharpTex != null) { sharpTex.close(); sharpTex = null; }
        if (halfView != null) { halfView.close(); halfView = null; }
        if (halfTex != null) { halfTex.close(); halfTex = null; }
        if (quarterView != null) { quarterView.close(); quarterView = null; }
        if (quarterTex != null) { quarterTex.close(); quarterTex = null; }
        if (halfOutView != null) { halfOutView.close(); halfOutView = null; }
        if (halfOutTex != null) { halfOutTex.close(); halfOutTex = null; }
        targetW = 0;
        targetH = 0;
        targetFormat = null;
        lastCapturedEpoch = -1L;
        lastCapturedSrc = null;
    }

    public static void closeResources() {
        if (!RenderSystem.isOnRenderThread()) {
            reloadPending = true;
            return;
        }
        closeTargets();
        if (pipelineCache != null) {
            try { pipelineCache.close(); } catch (Throwable ignored) {}
            pipelineCache = null;
        }
        cachedDevice = null;
    }

    /** Reads self-contained GLSL 330 shaders straight from our mod jar. */
    private static final class ClasspathShaderSource implements ShaderSource {

        @Override
        public String getShader(Identifier id, ShaderType type) {
            String ext = type == ShaderType.VERTEX ? ".vsh" : ".fsh";
            String resource = "/assets/" + id.getNamespace() + "/shaders/" + id.getPath() + ext;
            try (InputStream in = LiquidGlass.class.getResourceAsStream(resource)) {
                if (in == null) {
                    LOGGER.error("Missing Liquid Glass shader resource: {}", resource);
                    return null;
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOGGER.error("Failed reading Liquid Glass shader {}: {}", resource, e.getMessage());
                return null;
            }
        }

        @Override
        public CachedIncludeSource getInclude(Identifier id) {
            return null;
        }

        @Override
        public void close() {}
    }
}
