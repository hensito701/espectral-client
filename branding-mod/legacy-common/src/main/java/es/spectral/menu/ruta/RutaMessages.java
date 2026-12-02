package es.spectral.menu.ruta;

import es.spectral.menu.Compat;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * Localized, player-facing Ruta Espectral messages.
 */
public final class RutaMessages {

    private RutaMessages() {}

    public static Component failure(String code) {
        return Compat.translatable("espectral.ruta.err." + key(code));
    }

    public static Component failureWithHint(String code) {
        return Compat.append(
                Compat.append(
                        Compat.translatable("espectral.ruta.err." + key(code)),
                        Compat.literal(" ")),
                Compat.translatable("espectral.ruta.hint"));
    }

    public static Component status(String code) {
        return Compat.styled(
                Compat.translatable("espectral.ruta.status",
                        Compat.translatable("espectral.ruta.short." + key(code))),
                ChatFormatting.DARK_RED);
    }

    public static Component name() {
        return Compat.translatable("espectral.ruta.name");
    }

    static String key(String code) {
        if (code == null) return "proto";
        switch (code) {
            case "proto":
            case "auth":
            case "expired":
            case "notmvp":
            case "dest":
            case "limit":
            case "connect":
            case "busy":
            case "unreachable":
            case "nogrant":
            case "notmvp_local":
            case "timeout":
                return code;
            default:
                return "proto";
        }
    }
}
