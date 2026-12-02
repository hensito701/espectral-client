package es.spectral.menu.cosmetics;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Verifies compact-JWS entitlement grants (EdDSA/Ed25519, kid {@code eid1})
 * issued by {@code espectral-id} on Java 8 using {@link Ed25519Verify}.
 */
public final class GrantVerifier {

    /** Verified claim set. {@code flags} is an immutable lowercase set. */
    public static final class Grant {
        private final String subject;
        private final Set<String> flags;
        private final long expiresAt;

        public Grant(String subject, Set<String> flags, long expiresAt) {
            this.subject = subject;
            this.flags = flags;
            this.expiresAt = expiresAt;
        }

        public String subject() { return subject; }
        public Set<String> flags() { return flags; }
        public long expiresAt() { return expiresAt; }

        public boolean hasFlag(String flag) {
            return flags.contains(flag);
        }
    }

    public static final String KEY_ID = "eid1";
    private static final String SPKI_B64 =
            "MCowBQYDK2VwAyEA77kg5+/Nn6NvArCPuDvLYu3E4rvmYJHzaCGxwyvdlCI=";
    private static final long MAX_IAT_SKEW_S = 300L;

    private static final String REQUIRED_ALG = "EdDSA";
    private static final String REQUIRED_TYP = "ESG";
    private static final String REQUIRED_ISS = "https://id.uhce.top";
    private static final String LEGACY_ISS = "https://id.espectral.es";
    private static final String REQUIRED_AUD = "espectral-client";

    private static volatile byte[] pinnedKey;

    private GrantVerifier() {}

    /** The pinned 32-byte raw Ed25519 public key (decoded once). */
    public static byte[] pinnedKey() {
        byte[] k = pinnedKey;
        if (k == null) {
            synchronized (GrantVerifier.class) {
                if (pinnedKey == null) {
                    try {
                        byte[] der = Base64.getDecoder().decode(SPKI_B64);
                        pinnedKey = Ed25519Verify.rawPublicKeyFromSpki(der);
                    } catch (Exception e) {
                        throw new IllegalStateException("pinned espectral-id key failed to decode", e);
                    }
                }
                k = pinnedKey;
            }
        }
        return k;
    }

    public static Grant verify(String jws, UUID subjectUuid) {
        if (subjectUuid == null) return null;
        return verify(jws, subject(subjectUuid), pinnedKey(),
                System.currentTimeMillis() / 1000L);
    }

    public static Grant verify(String jws, String subject, byte[] rawPubKey, long nowSeconds) {
        if (jws == null || jws.isEmpty() || subject == null || rawPubKey == null) return null;
        String[] parts = jws.split("\\.", -1);
        if (parts.length != 3) return null;
        if (parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) return null;
        try {
            JsonObject header = parseJson(Base64.getUrlDecoder().decode(parts[0]));
            if (header == null) return null;
            if (!REQUIRED_ALG.equals(str(header, "alg"))) return null;
            if (!KEY_ID.equals(str(header, "kid"))) return null;
            if (!REQUIRED_TYP.equals(str(header, "typ"))) return null;

            byte[] signature = Base64.getUrlDecoder().decode(parts[2]);
            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            if (!Ed25519Verify.verify(rawPubKey, signingInput, signature)) return null;

            JsonObject payload = parseJson(Base64.getUrlDecoder().decode(parts[1]));
            if (payload == null) return null;
            if (num(payload, "v", -1) != 1) return null;
            String iss = str(payload, "iss");
            if (!REQUIRED_ISS.equals(iss) && !LEGACY_ISS.equals(iss)) return null;
            if (!REQUIRED_AUD.equals(str(payload, "aud"))) return null;
            if (num(payload, "exp", Long.MIN_VALUE) < nowSeconds) return null;
            if (num(payload, "iat", Long.MAX_VALUE) > nowSeconds + MAX_IAT_SKEW_S) return null;

            String sub = str(payload, "sub");
            if (!subject.equals(sub)) return null;
            if (!isHex32(sub)) return null;

            Set<String> flags = new LinkedHashSet<>(2);
            JsonElement flagsEl = payload.get("flags");
            if (flagsEl != null && flagsEl.isJsonArray()) {
                for (JsonElement f : flagsEl.getAsJsonArray()) {
                    if (f.isJsonPrimitive() && f.getAsJsonPrimitive().isString()) {
                        String flag = f.getAsString().toLowerCase(Locale.ROOT);
                        if (flag.equals("supporter") || flag.equals("mvp")) flags.add(flag);
                    }
                }
            }
            return new Grant(sub, Collections.unmodifiableSet(flags), num(payload, "exp", 0));
        } catch (Exception e) {
            return null;
        }
    }

    public static String subject(UUID uuid) {
        return uuid.toString().replace("-", "");
    }

    private static JsonObject parseJson(byte[] bytes) {
        try {
            JsonElement el = new JsonParser().parse(new String(bytes, StandardCharsets.UTF_8));
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                ? el.getAsString() : null;
    }

    private static long num(JsonObject obj, String key, long fallback) {
        JsonElement el = obj.get(key);
        try {
            return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()
                    ? el.getAsLong() : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean isHex32(String s) {
        if (s == null || s.length() != 32) return false;
        for (int i = 0; i < 32; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }
}
