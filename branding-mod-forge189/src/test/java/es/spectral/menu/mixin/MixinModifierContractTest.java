package es.spectral.menu.mixin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.util.List;

import org.junit.Test;
import org.spongepowered.asm.lib.AnnotationVisitor;
import org.spongepowered.asm.lib.ClassReader;
import org.spongepowered.asm.lib.ClassVisitor;
import org.spongepowered.asm.lib.MethodVisitor;
import org.spongepowered.asm.lib.Opcodes;
import org.spongepowered.asm.lib.Type;

import net.minecraft.network.NetworkManager;

import es.spectral.menu.mixin.feature.NetworkManagerRutaMixin;

/**
 * Guards against Mixin {@code InvalidInjectionException: 'static' modifier of
 * handler method does not match target}, which crashes Forge 1.8.9 at startup
 * as soon as the target class loads (and escapes unit tests that never boot
 * Launchwrapper).
 */
public class MixinModifierContractTest {

    @Test
    public void networkManagerRutaRedirectMatchesStaticTarget() throws Exception {
        Method target = NetworkManager.class.getDeclaredMethod(
                "createNetworkManagerAndConnect", InetAddress.class, int.class, boolean.class);
        Method handler = NetworkManagerRutaMixin.class.getDeclaredMethod(
                "espectral$routeThroughRelay",
                io.netty.bootstrap.Bootstrap.class,
                InetAddress.class,
                int.class);
        assertTrue("NetworkManager.createNetworkManagerAndConnect is static",
                Modifier.isStatic(target.getModifiers()));
        assertEquals("espectral$routeThroughRelay static modifier must match target",
                Modifier.isStatic(target.getModifiers()),
                Modifier.isStatic(handler.getModifiers()));
    }

    @Test
    public void allInjectAndRedirectHandlersMatchTargetStaticModifier() throws Exception {
        String[] configs = {
            "mixins.espectralmenu.json",
            "mixins.espectralmenu.ui.json",
            "mixins.espectralmenu.features.json",
            "mixins.espectralmenu.agent.json"
        };
        int checked = 0;
        for (String config : configs) {
            String json = readResourceText(config);
            String pkg = extractJsonString(json, "package");
            List<String> clientMixins = extractJsonStringArray(json, "client");
            for (String simpleName : clientMixins) {
                checked += verifyMixinClass(pkg + "." + simpleName);
            }
        }
        assertTrue("expected to inspect mixin handlers, checked=" + checked, checked >= 20);
    }

    private static int verifyMixinClass(String className) throws Exception {
        final String[] targetInternalName = new String[1];
        final java.util.List<HandlerInfo> handlers = new java.util.ArrayList<HandlerInfo>();
        try (InputStream in = openClass(className)) {
            ClassReader cr = new ClassReader(in);
            cr.accept(new ClassVisitor(Opcodes.ASM5) {
                @Override
                public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                    if (!"Lorg/spongepowered/asm/mixin/Mixin;".equals(desc)) {
                        return null;
                    }
                    return new AnnotationVisitor(Opcodes.ASM5) {
                        @Override
                        public AnnotationVisitor visitArray(String name) {
                            if (!"value".equals(name)) {
                                return null;
                            }
                            return new AnnotationVisitor(Opcodes.ASM5) {
                                @Override
                                public void visit(String n, Object value) {
                                    if (value instanceof Type) {
                                        targetInternalName[0] = ((Type) value).getInternalName();
                                    }
                                }
                            };
                        }
                    };
                }

                @Override
                public MethodVisitor visitMethod(final int access, final String name, final String desc,
                        String signature, String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM5) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String annDesc, boolean visible) {
                            if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(annDesc)
                                    && !"Lorg/spongepowered/asm/mixin/injection/Redirect;".equals(annDesc)) {
                                return null;
                            }
                            final HandlerInfo info = new HandlerInfo(
                                    name, (access & Opcodes.ACC_STATIC) != 0);
                            handlers.add(info);
                            return new AnnotationVisitor(Opcodes.ASM5) {
                                @Override
                                public AnnotationVisitor visitArray(String arrName) {
                                    if (!"method".equals(arrName)) {
                                        return null;
                                    }
                                    return new AnnotationVisitor(Opcodes.ASM5) {
                                        @Override
                                        public void visit(String n, Object value) {
                                            if (value instanceof String) {
                                                info.targets.add((String) value);
                                            }
                                        }
                                    };
                                }
                            };
                        }
                    };
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        if (handlers.isEmpty()) {
            return 0;
        }
        assertTrue("missing @Mixin target for " + className, targetInternalName[0] != null);
        final java.util.Map<String, java.util.List<Boolean>> targetStatics =
                new java.util.HashMap<String, java.util.List<Boolean>>();
        try (InputStream tin = openClass(targetInternalName[0].replace('/', '.'))) {
            ClassReader tcr = new ClassReader(tin);
            tcr.accept(new ClassVisitor(Opcodes.ASM5) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                        String signature, String[] exceptions) {
                    boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
                    String key = name + desc;
                    addStatic(targetStatics, key, isStatic);
                    addStatic(targetStatics, name, isStatic);
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        int checked = 0;
        for (HandlerInfo h : handlers) {
            for (String rawTarget : h.targets) {
                String clean = rawTarget.replaceAll("\\s+", "");
                java.util.List<Boolean> flags = targetStatics.get(clean);
                assertTrue("target method '" + rawTarget + "' not found on "
                        + targetInternalName[0] + " for " + className + "." + h.name,
                        flags != null && !flags.isEmpty());
                for (Boolean targetIsStatic : flags) {
                    assertEquals(className + "." + h.name + " static modifier must match "
                            + targetInternalName[0] + "." + rawTarget,
                            targetIsStatic.booleanValue(), h.isStatic);
                    checked++;
                }
            }
        }
        return checked;
    }

    private static void addStatic(java.util.Map<String, java.util.List<Boolean>> map, String key, boolean isStatic) {
        java.util.List<Boolean> list = map.get(key);
        if (list == null) {
            list = new java.util.ArrayList<Boolean>();
            map.put(key, list);
        }
        list.add(Boolean.valueOf(isStatic));
    }

    private static InputStream openClass(String className) throws IOException {
        String path = className.replace('.', '/') + ".class";
        InputStream in = MixinModifierContractTest.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IOException("class resource not found: " + path);
        }
        return in;
    }

    private static String readResourceText(String path) throws IOException {
        try (InputStream in = MixinModifierContractTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("resource not found: " + path);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), "UTF-8");
        }
    }

    private static String extractJsonString(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        assertTrue("missing JSON string key: " + key, m.find());
        return m.group(1);
    }

    private static List<String> extractJsonStringArray(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
        assertTrue("missing JSON array key: " + key, m.find());
        List<String> out = new java.util.ArrayList<String>();
        java.util.regex.Matcher item = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(m.group(1));
        while (item.find()) {
            out.add(item.group(1));
        }
        return out;
    }

    private static final class HandlerInfo {
        final String name;
        final boolean isStatic;
        final List<String> targets = new java.util.ArrayList<String>();

        HandlerInfo(String name, boolean isStatic) {
            this.name = name;
            this.isStatic = isStatic;
        }
    }
}
