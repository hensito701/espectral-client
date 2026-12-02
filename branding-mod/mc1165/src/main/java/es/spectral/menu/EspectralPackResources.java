package es.spectral.menu;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionSerializer;

/**
 * Self-contained built-in resource pack serving {@code assets/espectral-menu/*}
 * directly from the mod jar's classloader, so lang files, badge font, textures,
 * flags and cosmetics load on both Fabric (without Fabric API) and Vanilla.
 */
public final class EspectralPackResources implements PackResources {

    public static final String PACK_ID = "espectral-menu";
    private static final Set<String> NAMESPACES = Collections.singleton("espectral-menu");
    private static final String PACK_MCMETA =
            "{\"pack\":{\"pack_format\":6,\"description\":\"Espectral Suite Resources\"}}";

    @Override
    public InputStream getRootResource(String fileName) throws IOException {
        if ("pack.mcmeta".equals(fileName)) {
            return new ByteArrayInputStream(PACK_MCMETA.getBytes(StandardCharsets.UTF_8));
        }
        InputStream in = EspectralPackResources.class.getResourceAsStream("/" + fileName);
        if (in == null) {
            throw new FileNotFoundException(fileName);
        }
        return in;
    }

    @Override
    public InputStream getResource(PackType type, ResourceLocation location) throws IOException {
        if (type != PackType.CLIENT_RESOURCES || !"espectral-menu".equals(location.getNamespace())) {
            throw new FileNotFoundException(location.toString());
        }
        String path = "/assets/" + location.getNamespace() + "/" + location.getPath();
        InputStream in = EspectralPackResources.class.getResourceAsStream(path);
        if (in == null) {
            throw new FileNotFoundException(path);
        }
        return in;
    }

    @Override
    public Collection<ResourceLocation> getResources(PackType type, String namespace, String pathIn,
            int maxDepth, Predicate<String> filter) {
        if (type != PackType.CLIENT_RESOURCES || !"espectral-menu".equals(namespace)) {
            return Collections.emptyList();
        }
        String prefix = "assets/espectral-menu/" + (pathIn.endsWith("/") ? pathIn : pathIn + "/");
        List<ResourceLocation> out = new ArrayList<>();
        try {
            URL loc = EspectralPackResources.class.getProtectionDomain().getCodeSource().getLocation();
            if (loc == null) return out;
            URI uri = loc.toURI();
            File source = new File(uri);
            if (source.isFile()) {
                ZipFile zip = new ZipFile(source);
                try {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory()) continue;
                        String name = entry.getName();
                        if (!name.startsWith(prefix)) continue;
                        String rel = name.substring("assets/espectral-menu/".length());
                        String sub = name.substring(prefix.length());
                        int depth = countSlashes(sub);
                        if (depth > maxDepth) continue;
                        int lastSlash = rel.lastIndexOf('/');
                        String fileName = lastSlash >= 0 ? rel.substring(lastSlash + 1) : rel;
                        if (filter.test(fileName)) {
                            ResourceLocation id = ResourceLocation.tryParse("espectral-menu:" + rel);
                            if (id != null) out.add(id);
                        }
                    }
                } finally {
                    zip.close();
                }
            } else if (source.isDirectory()) {
                Path root = Paths.get(uri).resolve("assets").resolve("espectral-menu");
                Path start = root.resolve(pathIn);
                if (Files.isDirectory(start)) {
                    Stream<Path> walk = Files.walk(start, maxDepth + 1);
                    try {
                        walk.filter(Files::isRegularFile).forEach(p -> {
                            String rel = root.relativize(p).toString().replace('\\', '/');
                            String fileName = p.getFileName().toString();
                            if (filter.test(fileName)) {
                                ResourceLocation id = ResourceLocation.tryParse("espectral-menu:" + rel);
                                if (id != null) out.add(id);
                            }
                        });
                    } finally {
                        walk.close();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int countSlashes(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '/') c++;
        }
        return c;
    }

    @Override
    public boolean hasResource(PackType type, ResourceLocation location) {
        if (type != PackType.CLIENT_RESOURCES || !"espectral-menu".equals(location.getNamespace())) {
            return false;
        }
        String path = "/assets/" + location.getNamespace() + "/" + location.getPath();
        return EspectralPackResources.class.getResource(path) != null;
    }

    @Override
    public Set<String> getNamespaces(PackType type) {
        return type == PackType.CLIENT_RESOURCES ? NAMESPACES : Collections.emptySet();
    }

    @Override
    public <T> T getMetadataSection(MetadataSectionSerializer<T> deserializer) {
        JsonObject root = new JsonParser().parse(PACK_MCMETA).getAsJsonObject();
        String key = deserializer.getMetadataSectionName();
        if (!root.has(key)) {
            return null;
        }
        return deserializer.fromJson(root.getAsJsonObject(key));
    }

    @Override
    public String getName() {
        return "Espectral Suite";
    }

    @Override
    public void close() {
    }
}
