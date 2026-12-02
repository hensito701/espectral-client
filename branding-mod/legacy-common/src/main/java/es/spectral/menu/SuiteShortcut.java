package es.spectral.menu;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuiteScreen;

/** Owns the Right Shift recovery shortcut and QA screen hooks (Java 8 port). */
public final class SuiteShortcut {

    private static final Logger LOGGER = LogManager.getLogger("espectral-menu");
    private static final int QA_TICK_BUDGET = 400;
    private static boolean qaSatisfied;
    private static boolean qaLogged;
    private static boolean qaReopenLogged;
    private static boolean qaTitleSeen;
    private static boolean qaWaitingLogged;
    private static int qaTicks;

    private SuiteShortcut() {}

    public static void onClientTick(Minecraft minecraft) {
        if (minecraft == null) return;
        boolean screenOpen = Compat.isScreenOpen(minecraft);
        if (EspectralClient.CLIENT_KEY != null
                && EspectralClient.CLIENT_KEY.consumeClick() && !screenOpen) {
            Compat.open(minecraft, new SuiteScreen(null));
        }
        if (!qaSatisfied) {
            tickQaHook(minecraft);
        }
    }

    private static void tickQaHook(Minecraft minecraft) {
        String which = System.getProperty(SuiteScreen.QA_SCREEN_PROPERTY);
        if (which == null) {
            qaSatisfied = true;
            return;
        }
        Screen current = Compat.getScreen(minecraft);
        if (current == null) {
            if (!qaWaitingLogged) { qaWaitingLogged = true; LOGGER.info("QA: waiting for the title screen"); }
            return;
        }
        if (!qaTitleSeen) {
            if (!(current instanceof TitleScreen)) {
                if (!qaWaitingLogged) { qaWaitingLogged = true; LOGGER.info("QA: waiting for the title screen"); }
                return;
            }
            qaTitleSeen = true;
        }
        if (++qaTicks > QA_TICK_BUDGET) {
            qaSatisfied = true;
            return;
        }
        if (isQaTarget(which, current)) return;
        openQaScreen(minecraft, which);
    }

    private static boolean isQaTarget(String which, Screen current) {
        if ("suite".equals(which)) return current instanceof SuiteScreen;
        if ("support".equals(which) || "reset".equals(which)) return current instanceof SuiteConfirmScreen;
        if ("pause".equals(which)) return current instanceof PauseScreen;
        return false;
    }

    private static void openQaScreen(Minecraft minecraft, String which) {
        switch (which) {
            case "suite":
                Compat.open(minecraft, new SuiteScreen(null));
                logQaOpen(which, "suite");
                break;
            case "support":
                Compat.open(minecraft, SuiteConfirmScreen.support(null));
                logQaOpen(which, "support confirm");
                break;
            case "reset":
                Compat.open(minecraft, SuiteConfirmScreen.reset(new SuiteScreen(null)));
                logQaOpen(which, "reset confirm");
                break;
            case "pause":
                Compat.open(minecraft, new PauseScreen(true));
                logQaOpen(which, "pause screen");
                break;
            default:
                LOGGER.warn("QA: unknown {} value '{}'", SuiteScreen.QA_SCREEN_PROPERTY, which);
                qaSatisfied = true;
                break;
        }
    }

    private static void logQaOpen(String which, String what) {
        if (!qaLogged) {
            qaLogged = true;
            LOGGER.info("QA: opened {} ({})", what, SuiteScreen.QA_SCREEN_PROPERTY);
            return;
        }
        if (!qaReopenLogged) {
            qaReopenLogged = true;
            LOGGER.info("QA: re-opened {} after vanilla replaced the screen", which);
        }
    }
}
