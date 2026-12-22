package com.touchpadcursor;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Privacy-preserving, in-memory diagnostic ring buffer (pure Java, zero network telemetry).
 *
 * Keeps the last {@link #MAX_ENTRIES} diagnostic events locally in RAM so field failures can be
 * copied from Settings without ADB. Never logs authentication tokens, pointer coordinates, or
 * window content; verbose events are strictly opt-in via {@link #setVerbose(boolean)}.
 */
public final class Diag {

    public static final int MAX_ENTRIES = 200;
    private static final int MAX_ERROR_DETAIL_CHARS = 140;

    private static final Object LOCK = new Object();
    private static final String[] RING = new String[MAX_ENTRIES];
    private static final SimpleDateFormat TIME_FMT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private static int head = 0;
    private static int count = 0;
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
        String safeTag = (tag != null && !tag.isEmpty()) ? tag : "App";
        String safeMsg = (message != null) ? message : "";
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
                sb.append(" [").append(t.getClass().getSimpleName());
                String detail = t.getMessage();
                if (detail != null && !detail.isEmpty()) {
                    if (detail.length() > MAX_ERROR_DETAIL_CHARS) {
                        detail = detail.substring(0, MAX_ERROR_DETAIL_CHARS) + "...";
                    }
                    sb.append(": ").append(detail);
                }
                sb.append(']');
            }
            RING[head] = sb.toString();
            head = (head + 1) % MAX_ENTRIES;
            if (count < MAX_ENTRIES) {
                count++;
            }
        }
    }

    public static int size() {
        synchronized (LOCK) {
            return count;
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            for (int i = 0; i < MAX_ENTRIES; i++) {
                RING[i] = null;
            }
            head = 0;
            count = 0;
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
