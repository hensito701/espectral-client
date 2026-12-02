package es.spectral.menu.cosmetics;

import java.math.BigInteger;
import java.security.MessageDigest;

/**
 * Pure-Java 8 RFC 8032 Ed25519 signature verifier.
 *
 * <p>Java 8 does not ship JCA Ed25519 (added in JDK 15). Keeping verification
 * self-contained on {@link BigInteger} + SHA-512 means 1.15.2/1.16.5 enforce
 * the exact same cryptographic grant verification as 1.21+/26.x with zero
 * external dependencies.
 */
final class Ed25519Verify {

    /** Field prime p = 2^255 - 19. */
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    /** Subgroup order L = 2^252 + 27742317777372353535851937790883648493. */
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    /** Curve constant d = -121665 / 121666 mod p. */
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger TWO_D = D.shiftLeft(1).mod(P);
    /** sqrt(-1) mod p = 2^((p-1)/4) mod p. */
    private static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
            .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
    /** Exponent (p - 5) / 8 for square-root recovery. */
    private static final BigInteger EXP_P5_8 = P.subtract(BigInteger.valueOf(5)).shiftRight(3);

    /** SPKI DER header for Ed25519 public keys (OID 1.3.101.112). */
    private static final byte[] SPKI_PREFIX = new byte[] {
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    /** Base point B in extended coordinates (X, Y, Z, T). */
    private static final Point BASE = buildBase();
    private static final Point IDENTITY = new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

    private static final class Point {
        final BigInteger x, y, z, t;

        Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.t = t;
        }
    }

    private Ed25519Verify() {}

    /** Extracts the 32-byte raw Ed25519 public key from X.509 SPKI DER bytes. */
    static byte[] rawPublicKeyFromSpki(byte[] spki) {
        if (spki == null || spki.length != SPKI_PREFIX.length + 32) {
            throw new IllegalArgumentException("invalid Ed25519 SPKI length");
        }
        for (int i = 0; i < SPKI_PREFIX.length; i++) {
            if (spki[i] != SPKI_PREFIX[i]) {
                throw new IllegalArgumentException("invalid Ed25519 SPKI prefix");
            }
        }
        byte[] raw = new byte[32];
        System.arraycopy(spki, SPKI_PREFIX.length, raw, 0, 32);
        if (decodePoint(raw) == null) {
            throw new IllegalArgumentException("invalid Ed25519 public key point");
        }
        return raw;
    }

    /** Verifies a 64-byte RFC 8032 Ed25519 signature over {@code message} with a 32-byte raw public key. */
    static boolean verify(byte[] pubKey32, byte[] message, byte[] signature64) {
        if (pubKey32 == null || pubKey32.length != 32 || message == null
                || signature64 == null || signature64.length != 64) {
            return false;
        }
        Point a = decodePoint(pubKey32);
        if (a == null) return false;

        byte[] rBytes = new byte[32];
        byte[] sBytes = new byte[32];
        System.arraycopy(signature64, 0, rBytes, 0, 32);
        System.arraycopy(signature64, 32, sBytes, 0, 32);

        Point r = decodePoint(rBytes);
        if (r == null) return false;

        BigInteger s = fromLittleEndian(sBytes);
        if (s.signum() < 0 || s.compareTo(L) >= 0) return false;

        byte[] digest;
        try {
            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            sha512.update(rBytes);
            sha512.update(pubKey32);
            sha512.update(message);
            digest = sha512.digest();
        } catch (Exception e) {
            return false;
        }
        BigInteger k = fromLittleEndian(digest).mod(L);

        // RFC 8032 cofactored verification: [8*S]B == [8]R + [8*k]A
        Point lhs = scalarMul(BASE, s.shiftLeft(3));
        Point rhs = add(scalarMul(r, BigInteger.valueOf(8)), scalarMul(a, k.shiftLeft(3)));
        return pointsEqual(lhs, rhs);
    }

    private static Point buildBase() {
        BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
        BigInteger bx = recoverX(by, false);
        return new Point(bx, by, BigInteger.ONE, bx.multiply(by).mod(P));
    }

    private static Point decodePoint(byte[] enc) {
        if (enc.length != 32) return null;
        boolean xOdd = (enc[31] & 0x80) != 0;
        byte[] copy = new byte[32];
        System.arraycopy(enc, 0, copy, 0, 32);
        copy[31] &= 0x7F;
        BigInteger y = fromLittleEndian(copy);
        if (y.compareTo(P) >= 0) return null;
        BigInteger x = recoverX(y, xOdd);
        if (x == null) return null;
        return new Point(x, y, BigInteger.ONE, x.multiply(y).mod(P));
    }

    private static BigInteger recoverX(BigInteger y, boolean xOdd) {
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
        BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
        BigInteger v3 = v.multiply(v).mod(P).multiply(v).mod(P);
        BigInteger v7 = v3.multiply(v3).mod(P).multiply(v).mod(P);
        BigInteger x = u.multiply(v3).mod(P)
                .multiply(u.multiply(v7).mod(P).modPow(EXP_P5_8, P)).mod(P);
        BigInteger vx2 = v.multiply(x).mod(P).multiply(x).mod(P);
        if (!vx2.equals(u)) {
            if (vx2.equals(P.subtract(u).mod(P))) {
                x = x.multiply(SQRT_M1).mod(P);
            } else {
                return null;
            }
        }
        if (x.signum() == 0 && xOdd) return null;
        if (x.testBit(0) != xOdd) {
            x = P.subtract(x);
        }
        return x;
    }

    /** Complete unified addition in extended twisted Edwards coordinates (a = -1). */
    private static Point add(Point p1, Point p2) {
        BigInteger a = p1.y.subtract(p1.x).multiply(p2.y.subtract(p2.x)).mod(P);
        BigInteger b = p1.y.add(p1.x).multiply(p2.y.add(p2.x)).mod(P);
        BigInteger c = TWO_D.multiply(p1.t).mod(P).multiply(p2.t).mod(P);
        BigInteger d = p1.z.multiply(p2.z).shiftLeft(1).mod(P);
        BigInteger e = b.subtract(a).mod(P);
        BigInteger f = d.subtract(c).mod(P);
        BigInteger g = d.add(c).mod(P);
        BigInteger h = b.add(a).mod(P);
        return new Point(
                e.multiply(f).mod(P),
                g.multiply(h).mod(P),
                f.multiply(g).mod(P),
                e.multiply(h).mod(P));
    }

    private static Point scalarMul(Point p, BigInteger k) {
        Point result = IDENTITY;
        Point addend = p;
        int bits = k.bitLength();
        for (int i = 0; i < bits; i++) {
            if (k.testBit(i)) {
                result = add(result, addend);
            }
            addend = add(addend, addend);
        }
        return result;
    }

    private static boolean pointsEqual(Point p1, Point p2) {
        BigInteger x1z2 = p1.x.multiply(p2.z).mod(P);
        BigInteger x2z1 = p2.x.multiply(p1.z).mod(P);
        if (!x1z2.equals(x2z1)) return false;
        BigInteger y1z2 = p1.y.multiply(p2.z).mod(P);
        BigInteger y2z1 = p2.y.multiply(p1.z).mod(P);
        return y1z2.equals(y2z1);
    }

    private static BigInteger fromLittleEndian(byte[] le) {
        byte[] be = new byte[le.length];
        for (int i = 0; i < le.length; i++) {
            be[i] = le[le.length - 1 - i];
        }
        return new BigInteger(1, be);
    }
}
