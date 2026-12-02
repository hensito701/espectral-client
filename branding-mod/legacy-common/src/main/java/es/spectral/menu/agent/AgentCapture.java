package es.spectral.menu.agent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/**
 * Captures the main render target to a PNG file or base64 payload on the render thread.
 */
public final class AgentCapture {

    private AgentCapture() {}

    public static CompletableFuture<JsonObject> capture(final Minecraft minecraft, final JsonObject args) {
        final CompletableFuture<JsonObject> future = new CompletableFuture<>();
        AgentFrames.after(1, new Runnable() {
            @Override
            public void run() {
                try {
                    int w = minecraft.getMainRenderTarget().width;
                    int h = minecraft.getMainRenderTarget().height;
                    NativeImage img = Screenshot.takeScreenshot(w, h, minecraft.getMainRenderTarget());
                    try {
                        JsonObject out = new JsonObject();
                        out.addProperty("width", img.getWidth());
                        out.addProperty("height", img.getHeight());
                        String pathStr = new AgentArgs(args).string("path", null);
                        if (pathStr != null && !pathStr.trim().isEmpty()) {
                            Path target = minecraft.gameDirectory.toPath().resolve(pathStr).normalize();
                            if (target.getParent() != null) {
                                Files.createDirectories(target.getParent());
                            }
                            img.writeToFile(target);
                            out.addProperty("path", target.toString());
                        } else {
                            byte[] png = img.asByteArray();
                            out.addProperty("png_base64", Base64.getEncoder().encodeToString(png));
                        }
                        future.complete(out);
                    } finally {
                        img.close();
                    }
                } catch (Throwable t) {
                    future.completeExceptionally(new AgentException("CAPTURE_FAILED", String.valueOf(t)));
                }
            }
        });
        return future;
    }
}
