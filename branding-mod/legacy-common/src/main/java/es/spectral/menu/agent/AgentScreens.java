package es.spectral.menu.agent;

import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;

/**
 * Introspects the currently open screen into a JSON widget tree for agent tools.
 */
public final class AgentScreens {

    private AgentScreens() {}

    public static JsonObject screenTree(Minecraft minecraft) {
        JsonObject out = new JsonObject();
        Screen screen = minecraft != null ? Compat.getScreen(minecraft) : null;
        if (screen == null) {
            out.addProperty("open", false);
            return out;
        }
        out.addProperty("open", true);
        out.addProperty("class", screen.getClass().getName());
        out.addProperty("title", screen.getTitle() != null ? screen.getTitle().getString() : "");
        out.addProperty("width", screen.width);
        out.addProperty("height", screen.height);

        JsonArray widgets = new JsonArray();
        List<? extends GuiEventListener> children = screen.children();
        int idx = 0;
        for (int i = 0; i < children.size(); i++) {
            GuiEventListener child = children.get(i);
            if (child instanceof AbstractWidget) {
                AbstractWidget w = (AbstractWidget) child;
                if (!w.visible) continue;
                JsonObject obj = new JsonObject();
                obj.addProperty("id", "w." + (idx++));
                obj.addProperty("type", w.getClass().getSimpleName());
                obj.addProperty("text", Compat.widgetLabel(w));
                obj.addProperty("active", w.active);
                obj.addProperty("x", w.x);
                obj.addProperty("y", w.y);
                obj.addProperty("w", w.getWidth());
                obj.addProperty("h", Compat.widgetHeight(w));
                widgets.add(obj);
            }
        }
        if (screen instanceof AgentScreenExtras) {
            List<AgentWidget> extras = ((AgentScreenExtras) screen).agentWidgets();
            if (extras != null) {
                for (AgentWidget w : extras) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("id", w.id());
                    obj.addProperty("type", w.type());
                    obj.addProperty("text", w.text());
                    obj.addProperty("active", true);
                    obj.addProperty("x", w.x());
                    obj.addProperty("y", w.y());
                    obj.addProperty("w", w.w());
                    obj.addProperty("h", w.h());
                    widgets.add(obj);
                }
            }
        }
        out.add("widgets", widgets);
        return out;
    }
}
