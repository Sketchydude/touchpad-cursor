package com.touchpadcursor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java cryptographic authentication and bounded framing utilities for MouseBridgeDaemon V5.
 *
 * Security model (Protocol V5 mutual HMAC-SHA256 challenge-response):
 * - MouseBridgeDaemon generates a fresh 256-bit (64 lowercase hex chars) session token on startup.
 * - The daemon delivers it exclusively to com.touchpadcursor/.BridgeAuthReceiver via an explicit
 *   am broadcast protected by android.permission.DUMP (held by shell UID 2000, never by untrusted apps).
 * - On every TCP connection to 127.0.0.1:41973:
 *     1. Server -> Client: "CHAL <32-hex-server-nonce>"
 *     2. Client -> Server: "AUTH2 <32-hex-client-nonce> <64-hex-client-hmac>"
 *        where client-hmac = HMAC-SHA256(token, "C|" + serverNonce + "|" + clientNonce)
 *     3. Server verifies client-hmac in constant time, then responds:
 *        Server -> Client: "OK AUTH2 <64-hex-server-hmac>"
 *        where server-hmac = HMAC-SHA256(token, "S|" + serverNonce + "|" + clientNonce)
 *     4. Client verifies server-hmac in constant time before trusting the daemon.
 * - The raw 256-bit token NEVER traverses the TCP socket, rogue local servers on port 41973 are
 *   rejected, and all socket line reads enforce a strict byte cap to prevent OOM DoS attacks.
 */
public final class BridgeAuthUtil {

    public static final int TOKEN_BYTES = 32; // 256 bits
    public static final int TOKEN_HEX_LENGTH = TOKEN_BYTES * 2; // 64 hex chars

    public static final int NONCE_BYTES = 16; // 128 bits
    public static final int NONCE_HEX_LENGTH = NONCE_BYTES * 2; // 32 hex chars

    public static final int MAC_HEX_LENGTH = 64; // SHA-256 = 32 bytes = 64 hex chars

    /** Hard byte cap for a single protocol line (prevents unbounded readLine OOM DoS). */
    public static final int MAX_PROTOCOL_LINE_BYTES = 256;

    public static final String ACTION_BRIDGE_TOKEN = "com.touchpadcursor.ACTION_BRIDGE_TOKEN";
    public static final String EXTRA_TOKEN = "token";

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** Thrown when a peer sends more than maxBytes without a newline delimiter. */
    public static final class LineTooLongException extends IOException {
        private static final long serialVersionUID = 1L;

        public LineTooLongException(int maxBytes) {
            super("Protocol line exceeded " + maxBytes + " bytes");
        }
    }

    private BridgeAuthUtil() {
    }

    public static String generateToken() {
        return generateRandomHex(TOKEN_BYTES);
    }

    public static String generateNonce() {
        return generateRandomHex(NONCE_BYTES);
    }

    private static String generateRandomHex(int numBytes) {
        byte[] raw = new byte[numBytes];
        SECURE_RANDOM.nextBytes(raw);
        return toLowerHex(raw);
    }

    public static boolean isValidTokenFormat(String token) {
        return isValidLowerHex(token, TOKEN_HEX_LENGTH);
    }

    public static boolean isValidNonceFormat(String nonce) {
        return isValidLowerHex(nonce, NONCE_HEX_LENGTH);
    }

    public static boolean isValidMacFormat(String mac) {
        return isValidLowerHex(mac, MAC_HEX_LENGTH);
    }

    private static boolean isValidLowerHex(String value, int expectedLength) {
        if (value == null || value.length() != expectedLength) {
            return false;
        }
        for (int i = 0; i < expectedLength; i++) {
            char c = value.charAt(i);
            boolean isDigit = (c >= '0' && c <= '9');
            boolean isLowerHex = (c >= 'a' && c <= 'f');
            if (!isDigit && !isLowerHex) {
                return false;
            }
        }
        return true;
    }

    public static boolean constantTimeEquals(String expected, String candidate) {
        if (!isValidTokenFormat(expected) || !isValidTokenFormat(candidate)) {
            return false;
        }
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = candidate.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    /**
     * Computes client authentication proof: HMAC-SHA256(token, "C|" + serverNonce + "|" + clientNonce).
     * Returns null if any input fails format validation.
     */
    public static String computeClientProof(String token, String serverNonce, String clientNonce) {
        return computeScopedProof(token, "C", serverNonce, clientNonce);
    }

    /**
     * Computes server authentication proof: HMAC-SHA256(token, "S|" + serverNonce + "|" + clientNonce).
     * Returns null if any input fails format validation.
     */
    public static String computeServerProof(String token, String serverNonce, String clientNonce) {
        return computeScopedProof(token, "S", serverNonce, clientNonce);
    }

    public static boolean verifyClientProof(
            String token, String serverNonce, String clientNonce, String candidateMac) {
        if (!isValidMacFormat(candidateMac)) {
            return false;
        }
        String expected = computeClientProof(token, serverNonce, clientNonce);
        return expected != null && constantTimeEquals(expected, candidateMac);
    }

    public static boolean verifyServerProof(
            String token, String serverNonce, String clientNonce, String candidateMac) {
        if (!isValidMacFormat(candidateMac)) {
            return false;
        }
        String expected = computeServerProof(token, serverNonce, clientNonce);
        return expected != null && constantTimeEquals(expected, candidateMac);
    }

    private static String computeScopedProof(
            String token, String domainTag, String serverNonce, String clientNonce) {
        if (!isValidTokenFormat(token)
                || !isValidNonceFormat(serverNonce)
                || !isValidNonceFormat(clientNonce)) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            byte[] keyBytes = token.getBytes(StandardCharsets.UTF_8);
            mac.init(new SecretKeySpec(keyBytes, HMAC_ALGORITHM));
            String transcript = domainTag + "|" + serverNonce + "|" + clientNonce;
            byte[] digest = mac.doFinal(transcript.getBytes(StandardCharsets.UTF_8));
            return toLowerHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /** Debounce window for unchanged-token reconnect broadcasts while disconnected. */
    public static final long RECEIVER_RECONNECT_DEBOUNCE_MS = 500L;

    /** Pure-Java decision record for {@link BridgeAuthReceiver} token persistence and reconnect debounce. */
    public static final class TokenActionDecision {
        public final boolean acceptToken;
        public final boolean saveToPrefs;
        public final boolean requestReconnect;

        public TokenActionDecision(boolean acceptToken, boolean saveToPrefs, boolean requestReconnect) {
            this.acceptToken = acceptToken;
            this.saveToPrefs = saveToPrefs;
            this.requestReconnect = requestReconnect;
        }
    }

    /**
     * Pure-Java decision logic for {@link BridgeAuthReceiver#onReceive}:
     * - Rejects malformed tokens.
     * - Skips SharedPreferences writes and reconnects when an unchanged token arrives while
     *   already connected (eliminates reconnect churn).
     * - Always saves & reconnects immediately on a rotated token.
     * - Debounces repeated unchanged-token reconnects while disconnected ({@link #RECEIVER_RECONNECT_DEBOUNCE_MS}).
     */
    public static TokenActionDecision decideTokenAction(
            String incomingToken,
            String existingToken,
            MouseBridgeClient.Status currentStatus,
            long nowMs,
            long previousReconnectMs) {
        if (!isValidTokenFormat(incomingToken)) {
            return new TokenActionDecision(false, false, false);
        }
        boolean unchanged = incomingToken.equals(existingToken);
        if (unchanged && (currentStatus == MouseBridgeClient.Status.CONNECTED
                || currentStatus == MouseBridgeClient.Status.CONNECTED_NO_EVDEV)) {
            return new TokenActionDecision(true, false, false);
        }
        boolean debounced = unchanged && previousReconnectMs > 0L
                && (nowMs - previousReconnectMs) < RECEIVER_RECONNECT_DEBOUNCE_MS;
        return new TokenActionDecision(true, !unchanged, !debounced);
    }

    /**
     * Reads a single UTF-8 line terminated by '\n' (stripping optional trailing '\r') while
     * strictly capping memory usage at {@code maxBytes}. Returns null on clean EOF before any
     * bytes are read. Throws {@link LineTooLongException} if more than {@code maxBytes} arrive
     * before '\n'.
     */
    public static String readBoundedLine(InputStream in, int maxBytes) throws IOException {
        if (in == null || maxBytes <= 0) {
            return null;
        }
        byte[] buf = new byte[maxBytes];
        int len = 0;
        while (true) {
            int b = in.read();
            if (b == -1) {
                if (len == 0) {
                    return null;
                }
                break;
            }
            if (b == '\n') {
                break;
            }
            if (len >= maxBytes) {
                throw new LineTooLongException(maxBytes);
            }
            buf[len++] = (byte) b;
        }
        if (len > 0 && buf[len - 1] == '\r') {
            len--;
        }
        return new String(buf, 0, len, StandardCharsets.UTF_8);
    }

    private static String toLowerHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            out[i * 2] = HEX_CHARS[b >>> 4];
            out[i * 2 + 1] = HEX_CHARS[b & 0x0F];
        }
        return new String(out);
    }
}
