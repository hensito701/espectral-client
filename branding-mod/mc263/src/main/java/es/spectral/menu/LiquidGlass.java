package es.spectral.menu;

import java.io.IOException;
import java.io.InputStream;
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

    private static boolean disabled;
    private static PipelineCache pipelineCache;
    private static GpuDevice cachedDevice;

    private static int targetW;
    private static int targetH;
    private static GpuFormat targetFormat;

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
            float dispersionPx) {
        if (disabled || extractor == null || w <= 0 || h <= 0) {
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
                    radiusPx, refractPx, blurMix, dispersionPx, tintArgb,
                    null));
            return true;
        } catch (Throwable t) {
            disable("submit failed", t);
            return false;
        }
    }

    /** Captures {@code main} and runs the Dual Kawase blur pyramid. Render thread only. */
    public static boolean captureAndBlur(RenderTarget main) {
        if (disabled || main == null) {
            return false;
        }
        GpuTexture src = main.getColorTexture();
        if (src == null || main.width <= 0 || main.height <= 0) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            return false;
        }
        try {
            ensureDeviceAndPipelines(device);
            ensureTargets(device, main.width, main.height, src.getFormat());
            CompiledRenderPipeline down = pipelineCache.get(DOWN_PIPELINE);
            CompiledRenderPipeline up = pipelineCache.get(UP_PIPELINE);
            if (down == null || up == null) {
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
            return true;
        } catch (Throwable t) {
            disable("capture/blur failed", t);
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
        GpuDevice device = RenderSystem.tryGetDevice();
        if (disabled || device == null) {
            return null;
        }
        try {
            ensureDeviceAndPipelines(device);
            return pipelineCache.get(GLASS_PIPELINE);
        } catch (Throwable t) {
            disable("shader compile failed", t);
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

    private static void disable(String reason, Throwable t) {
        if (!disabled) {
            disabled = true;
            LOGGER.warn("Liquid Glass disabled ({}): falling back to rounded glass — {}", reason, t.toString());
            closeResources();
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
    }

    private static void closeResources() {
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
