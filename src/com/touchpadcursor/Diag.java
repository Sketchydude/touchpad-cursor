package com.touchpadcursor;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Privacy-preserving, in-memory diagnostic ring buffer (pure Java, zero network telemetry).
 *
 * Keeps the last {@link #MAX_ENTRIES} diagnostic events locally in RAM so field failures can be
 * copied from Settings without ADB. Sanitizes control/newline characters so each event stays on
 * a single line, tracks evicted entries, and never logs authentication tokens, pointer coordinates,
 * or window content; verbose events are strictly opt-in via {@link #setVerbose(boolean)}.
 */
public final class Diag {

    public static final int MAX_ENTRIES = 200;
    private static final int MAX_TAG_CHARS = 40;
    private static final int MAX_MESSAGE_CHARS = 180;
    private static final int MAX_ERROR_DETAIL_CHARS = 140;

    private static final Object LOCK = new Object();
    private static final String[] RING = new String[MAX_ENTRIES];
    private static final SimpleDateFormat TIME_FMT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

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

    public static void log(String tag, String message) {
        append("I", tag, message, null);
    }

    public static void verbose(String tag, String message) {
        if (!verboseEnabled) {
            return;
        }
        append("V", tag, message, null);
    }

    public static void error(String tag, String message, Throwable t) {
        append("E", tag, message, t);
    }

    private static void append(String level, String tag, String message, Throwable t) {
        String safeTag = sanitize(tag, "App", MAX_TAG_CHARS);
        String safeMsg = sanitize(message, "", MAX_MESSAGE_CHARS);
        StringBuilder sb = new StringBuilder(96);
        synchronized (LOCK) {
            sb.append(TIME_FMT.format(new Date()))
                    .append(' ')
                    .append(level)
                    .append('/')
                    .append(safeTag)
                    .append(": ")
                    .append(safeMsg);
            if (t != null) {
                String errType = t.getClass().getSimpleName();
                if (errType.isEmpty()) {
                    errType = t.getClass().getName();
                }
                sb.append(" [").append(errType);
                String detail = sanitize(t.getMessage(), "", MAX_ERROR_DETAIL_CHARS);
                if (!detail.isEmpty()) {
                    sb.append(": ").append(detail);
                }
                sb.append(']');
            }
            RING[head] = sb.toString();
            head = (head + 1) % MAX_ENTRIES;
            if (count < MAX_ENTRIES) {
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
        int limit = Math.min(raw.length(), maxLen);
        StringBuilder sb = new StringBuilder(limit + 3);
        for (int i = 0; i < limit; i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        if (raw.length() > maxLen) {
            sb.append("...");
        }
        String result = sb.toString().trim();
        return result.isEmpty() ? fallback : result;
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
            for (int i = 0; i < MAX_ENTRIES; i++) {
                RING[i] = null;
            }
            head = 0;
            count = 0;
            dropped = 0;
        }
    }

    public static String dump() {
        return dumpTail(MAX_ENTRIES);
    }

    public static String dumpTail(int maxLines) {
        synchronized (LOCK) {
            if (count == 0 || maxLines <= 0) {
                return "";
            }
            int take = Math.min(count, maxLines);
            int start = (head - take + MAX_ENTRIES) % MAX_ENTRIES;
            StringBuilder sb = new StringBuilder(take * 64);
            if (dropped > 0 && take == count) {
                sb.append("... (").append(dropped).append(" older event(s) evicted)\n");
            }
            for (int i = 0; i < take; i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(RING[(start + i) % MAX_ENTRIES]);
            }
            return sb.toString();
        }
    }
}
