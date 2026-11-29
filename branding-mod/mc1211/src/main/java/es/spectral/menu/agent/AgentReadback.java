package es.spectral.menu.agent;

import java.util.function.Consumer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Screenshot;

/** 1.21-1.21.1 synchronous screenshot frame readback using getPixelRGBA (ABGR int). */
public final class AgentReadback {

    private AgentReadback() {}

    public static void read(RenderTarget target, int width, int height, byte[] dst, Runnable done,
            Consumer<Throwable> failed) {
        NativeImage image = Screenshot.takeScreenshot(target);
        try {
            int maxW = Math.min(width, image.getWidth());
            int maxH = Math.min(height, image.getHeight());
            for (int y = 0; y < maxH; y++) {
                int rowOff = y * width * 4;
                for (int x = 0; x < maxW; x++) {
                    int abgr = image.getPixelRGBA(x, y);
                    int off = rowOff + x * 4;
                    dst[off] = (byte) (abgr & 0xFF);
                    dst[off + 1] = (byte) ((abgr >>> 8) & 0xFF);
                    dst[off + 2] = (byte) ((abgr >>> 16) & 0xFF);
                    dst[off + 3] = (byte) ((abgr >>> 24) & 0xFF);
                }
            }
            done.run();
        } catch (Throwable t) {
            failed.accept(t);
        } finally {
            image.close();
        }
    }
}
