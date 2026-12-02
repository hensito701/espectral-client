package es.spectral.menu.cosmetics.render;

import net.minecraft.client.Minecraft;

import es.spectral.menu.cosmetics.Cosmetics;

/** Client-tick driver for cosmetics state & simulation. */
public final class CosmeticsTick {
    private CosmeticsTick() {}

    public static void onClientTick(Minecraft minecraft) {
        Cosmetics.onClientTick(minecraft);
        WearerSims.tick(minecraft);
    }

    public static void onDisconnect() {
        WearerSims.clear();
    }
}
