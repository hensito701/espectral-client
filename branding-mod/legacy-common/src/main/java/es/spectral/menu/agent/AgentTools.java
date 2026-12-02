package es.spectral.menu.agent;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.lwjgl.glfw.GLFW;

import com.google.gson.JsonObject;

import net.minecraft.client.Minecraft;

import es.spectral.menu.Compat;
import es.spectral.menu.ui.SuiteScreen;

/**
 * Dispatches agent relay tool calls onto the Minecraft client thread.
 */
public final class AgentTools {

    private AgentTools() {}

    public static CompletableFuture<JsonObject> dispatch(final Minecraft minecraft, final String tool,
            final JsonObject args, long timeoutMs) {
        final CompletableFuture<JsonObject> out = new CompletableFuture<>();
        if (minecraft == null) {
            out.completeExceptionally(new AgentException("NO_CLIENT", "client unavailable"));
            return out;
        }
        if ("screenshot".equals(tool) || "capture".equals(tool)) {
            return AgentCapture.capture(minecraft, args);
        }
        minecraft.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    out.complete(runOnClient(minecraft, tool, args));
                } catch (AgentException e) {
                    out.completeExceptionally(e);
                } catch (Throwable t) {
                    out.completeExceptionally(new AgentException("FAILED", String.valueOf(t)));
                }
            }
        });
        return out;
    }

    private static JsonObject runOnClient(Minecraft minecraft, String tool, JsonObject rawArgs) throws AgentException {
        if ("state".equals(tool)) {
            return AgentStates.snapshot(minecraft).toJson();
        }
        if ("screen_tree".equals(tool)) {
            return AgentScreens.screenTree(minecraft);
        }
        requireAct(minecraft);
        AgentArgs args = new AgentArgs(rawArgs);
        if ("click".equals(tool)) {
            int x = args.optInt("x", -1);
            int y = args.optInt("y", -1);
            int button = args.optInt("button", GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (x < 0 || y < 0) {
                throw new AgentException("INVALID_ARGS", "x and y required");
            }
            AgentInput.clickAt(minecraft, x, y, button);
            return new JsonObject();
        }
        if ("key".equals(tool)) {
            int code = args.optInt("code", -1);
            long holdMs = args.optInt("hold_ms", 0);
            if (code < 0) {
                throw new AgentException("INVALID_ARGS", "code required");
            }
            AgentInput.pressKey(minecraft, code, holdMs);
            return new JsonObject();
        }
        if ("open_suite".equals(tool)) {
            Compat.open(minecraft, new SuiteScreen(Compat.getScreen(minecraft)));
            return new JsonObject();
        }
        throw new AgentException("UNKNOWN_TOOL", "unsupported tool: " + tool);
    }

    private static void requireAct(Minecraft minecraft) throws AgentException {
        if (AgentPause.paused()) {
            throw new AgentException("PAUSED", "agent paused by user (F8)");
        }
        AgentPolicy.Context ctx = AgentPolicy.classify(minecraft);
        if (ctx == AgentPolicy.Context.ESPECTRAL || ctx == AgentPolicy.Context.SERVER) {
            throw new AgentException("FORBIDDEN", "action not permitted in context " + ctx.wireName());
        }
    }

    public static JsonObject await(CompletableFuture<JsonObject> future, long timeoutMs) throws AgentException {
        try {
            return future.get(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new AgentException("TIMEOUT", "tool timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentException("INTERRUPTED", "tool interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AgentException) {
                throw (AgentException) e.getCause();
            }
            throw new AgentException("FAILED", String.valueOf(e.getCause()));
        }
    }
}
