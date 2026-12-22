package com.touchpadcursor;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Thread-safe, zero-telemetry in-memory diagnostic ring buffer for the app process.
 *
 * <p>Errors recorded via {@link #log(String, String, Throwable)} are kept unconditionally.
 * Coordinate- or layout-sensitive entries must go through {@link #verbose(String, String)}
 * (or be gated behind {@link #isVerbose()}), which stays off unless the user opts in.
 *
 * <p>Note: {@code MouseBridgeDaemon} runs in a separate {@code app_process} address space
 * and logs to {@code System.err} ({@code /data/local/tmp/touchpad-bridge.log}) instead.
 */
public final class Diag {
    public static final int MAX_EVENTS = 200;
    private static final int MAX_FIELD_LEN = 300;
    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private static final Object LOCK = new Object();
    private static final String[] RING = new String[MAX_EVENTS];
    private static int head = 0;
    private static int count = 0;
    private static int dropped = 0;
    private static volatile boolean verboseEnabled = false;

    private Diag() {
    }

    public static void setVerbose(boolean enabled) {
        verboseEnabled = enabled;
    }

    public static boolean isVerbose() {
        return verboseEnabled;
    }

    public static void log(String tag, String msg) {
        log(tag, msg, null);
    }

    public static void log(String tag, String msg, Throwable t) {
        record("E", tag, msg, t);
    }

    public static void info(String tag, String msg) {
        record("I", tag, msg, null);
    }

    /**
     * Records a verbose diagnostic event only when opt-in verbose mode is enabled.
     */
    public static void verbose(String tag, String msg) {
        if (!verboseEnabled) {
            return;
        }
        record("V", tag, msg, null);
    }

    public static int size() {
        synchronized (LOCK) {
            return count;
        }
    }

    public static int getDroppedCount() {
        synchronized (LOCK) {
            return dropped;
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            for (int i = 0; i < MAX_EVENTS; i++) {
                RING[i] = null;
            }
            head = 0;
            count = 0;
            dropped = 0;
        }
    }

    /**
     * Returns all buffered events in chronological order (oldest first).
     */
    public static String dump() {
        return dumpTail(MAX_EVENTS);
    }

    /**
     * Returns up to {@code maxLines} most recent buffered events in chronological order.
     */
    public static String dumpTail(int maxLines) {
        synchronized (LOCK) {
            if (count == 0 || maxLines <= 0) {
                return "(no diagnostic events recorded)";
            }
            int take = Math.min(count, maxLines);
            int start = (head - take + MAX_EVENTS) % MAX_EVENTS;
            StringBuilder sb = new StringBuilder(take * 80);
            if (dropped > 0 && take == count) {
                sb.append("... (").append(dropped).append(" older event(s) evicted)\n");
            }
            for (int i = 0; i < take; i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                int idx = (start + i) % MAX_EVENTS;
                sb.append(RING[idx]);
            }
            return sb.toString();
        }
    }

    private static void record(String level, String tag, String msg, Throwable t) {
        String safeTag = sanitize(tag, "App", 40);
        String safeMsg = sanitize(msg, "", MAX_FIELD_LEN);
        StringBuilder sb = new StringBuilder(96);
        sb.append(TS_FMT.format(Instant.now()))
                .append(' ').append(level)
                .append('/').append(safeTag)
                .append(':');
        if (!safeMsg.isEmpty()) {
            sb.append(' ').append(safeMsg);
        }
        if (t != null) {
            String errType = t.getClass().getSimpleName();
            if (errType.isEmpty()) {
                errType = t.getClass().getName();
            }
            sb.append(" [").append(errType);
            String errMsg = sanitize(t.getMessage(), "", MAX_FIELD_LEN);
            if (!errMsg.isEmpty()) {
                sb.append(": ").append(errMsg);
            }
            sb.append(']');
        }
        String line = sb.toString();
        synchronized (LOCK) {
            RING[head] = line;
            head = (head + 1) % MAX_EVENTS;
            if (count < MAX_EVENTS) {
                count++;
            } else {
                dropped++;
            }
        }
    }

    private static String sanitize(String raw, String fallback, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen + 3));
        int limit = Math.min(raw.length(), maxLen);
        for (int i = 0; i < limit; i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c < 0x20 || c == 0x7F) {
                // Skip ASCII control characters to keep exported logs single-line.
            } else {
                sb.append(c);
            }
        }
        if (raw.length() > maxLen) {
            sb.append("...");
        }
        return sb.toString().trim();
    }
}