package es.spectral.menu;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;

/**
 * Java 8 {@link HttpURLConnection} helper for signed loopback bridge exchanges
 * (replaces Java 11 {@code java.net.http.HttpClient}).
 */
public final class BridgeHttp {

    public static final class Response {
        public final int status;
        public final byte[] body;
        public final String proof;

        public Response(int status, byte[] body, String proof) {
            this.status = status;
            this.body = body;
            this.proof = proof;
        }
    }

    private BridgeHttp() {}

    /**
     * Sends a signed POST request to {@code url} with JSON {@code body} and
     * verifies the launcher's {@link BridgeAuth#PROOF_HEADER} response proof.
     * Returns {@code null} if the proof fails verification.
     */
    public static Response postSigned(String urlStr, BridgeAuth auth, byte[] body,
            int connectTimeoutMs, int readTimeoutMs) throws IOException {
        URI uri = URI.create(urlStr);
        String nonce = BridgeAuth.newNonce();
        String mac = auth.requestMac("POST", BridgeAuth.target(uri), nonce, body);
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("x-espectral-client", "1");
        conn.setRequestProperty(BridgeAuth.ID_HEADER, auth.id());
        conn.setRequestProperty(BridgeAuth.NONCE_HEADER, nonce);
        conn.setRequestProperty(BridgeAuth.MAC_HEADER, mac);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] respBody = readAll(stream);
            String proof = conn.getHeaderField(BridgeAuth.PROOF_HEADER);
            if (!auth.proofOk(nonce, respBody, proof)) {
                return null;
            }
            return new Response(status, respBody, proof);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
