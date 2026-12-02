package es.spectral.menu;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Builds the {@code minecraft:brand} string reported on the server handshake:
 * {@code espectral:<loader>[:<version>]}.
 *
 * <p>When the launcher runs a Vanilla instance with Espectral Suite via
 * Fabric Loader, it passes {@code -Despectral.brand.loader=vanilla} so servers
 * see {@code espectral:vanilla:<version>} instead of {@code espectral:fabric}.
 */
public final class EspectralBrand {

    public static final String LOADER_PROPERTY = "espectral.brand.loader";

    private EspectralBrand() {}

    public static String buildBrand(String loader, String version) {
        StringBuilder sb = new StringBuilder("espectral:").append(loader);
        if (version != null && !version.trim().isEmpty()) {
            sb.append(':').append(version.trim());
        }
        return sb.toString();
    }

    public static String brand() {
        String override = System.getProperty(LOADER_PROPERTY);
        String loader = (override != null && !override.trim().isEmpty())
                ? override.trim() : Compat.brandLoader();
        return buildBrand(loader, modVersion());
    }

    public static String modVersion() {
        try {
            String v = FabricLoader.getInstance().getModContainer("espectral-menu")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse(null);
            if (v != null && !v.trim().isEmpty()) return v.trim();
        } catch (Throwable ignored) {
        }
        String impl = EspectralBrand.class.getPackage().getImplementationVersion();
        return (impl == null || impl.trim().isEmpty()) ? null : impl.trim();
    }
}
