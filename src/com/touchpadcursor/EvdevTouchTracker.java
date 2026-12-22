package com.touchpadcursor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Linux evdev multi-touch parser & coordinate transformer (zero JNI, zero dependencies).
 *
 * Parses:
 * - Output of `/system/bin/getevent -p` to auto-detect the physical touchscreen `/dev/input/eventX`
 *   and its exact ABS_MT_POSITION_X / ABS_MT_POSITION_Y hardware min/max ranges.
 * - Raw Linux `struct input_event` binary records (both 64-bit 24-byte and 32-bit 16-byte layouts)
 *   for Multi-Touch Protocol B (ABS_MT_SLOT, ABS_MT_TRACKING_ID, ABS_MT_POSITION_X/Y, BTN_TOUCH,
 *   SYN_REPORT) with Protocol A safety fallback.
 * - Rotation-aware delta conversion from raw digitizer units to current display screen pixels for
 *   Surface.ROTATION_0, ROTATION_90, ROTATION_180, and ROTATION_270.
 */
public final class EvdevTouchTracker {

    // Linux input event types & codes (<linux/input-event-codes.h>)
    public static final int EV_SYN = 0x00;
    public static final int EV_KEY = 0x01;
    public static final int EV_ABS = 0x03;

    public static final int SYN_REPORT = 0x00;
    public static final int SYN_DROPPED = 0x03;

    public static final int BTN_TOUCH = 0x14a; // 330

    public static final int ABS_MT_SLOT = 0x2f;        // 47
    public static final int ABS_MT_POSITION_X = 0x35;  // 53
    public static final int ABS_MT_POSITION_Y = 0x36;  // 54
    public static final int ABS_MT_TRACKING_ID = 0x39; // 57

    // Fallback single-touch codes (rare older/virtual panels)
    public static final int ABS_X = 0x00;
    public static final int ABS_Y = 0x01;

    public static final int RECORD_SIZE_64 = 24;
    public static final int RECORD_SIZE_32 = 16;

    public static final int MAX_SLOTS = 16;

    public static final class DeviceSpec {
        public final String path;
        public final String name;
        public final int minX;
        public final int maxX;
        public final int minY;
        public final int maxY;
        public final boolean hasDirectProp;
        public final int score;

        public DeviceSpec(
                String path,
                String name,
                int minX,
                int maxX,
                int minY,
                int maxY,
                boolean hasDirectProp,
                int score) {
            this.path = path;
            this.name = name;
            this.minX = minX;
            this.maxX = maxX;
            this.minY = minY;
            this.maxY = maxY;
            this.hasDirectProp = hasDirectProp;
            this.score = score;
        }

        public int spanX() {
            return Math.max(1, maxX - minX);
        }

        public int spanY() {
            return Math.max(1, maxY - minY);
        }

        @Override
        public String toString() {
            return path + " (\"" + name + "\") X=[" + minX + ".." + maxX
                    + "] Y=[" + minY + ".." + maxY + "] direct=" + hasDirectProp;
        }
    }

    private static final Pattern DEVICE_HEADER_PATTERN =
            Pattern.compile("add device\\s+\\d+:\\s+(/dev/input/event\\d+)");
    private static final Pattern DEVICE_NAME_PATTERN =
            Pattern.compile("name:\\s+\"(.*)\"");
    private static final Pattern ABS_AXIS_PATTERN =
            Pattern.compile("(?:^|\\s)(0035|0036|0000|0001|ABS_MT_POSITION_X|ABS_MT_POSITION_Y)\\s*:\\s*value\\s+-?\\d+,\\s*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+)");

    private final DeviceSpec spec;

    private int currentSlot = 0;
    private final boolean[] slotActive = new boolean[MAX_SLOTS];
    private final boolean[] slotLiftedThisFrame = new boolean[MAX_SLOTS];
    private final int[] slotX = new int[MAX_SLOTS];
    private final int[] slotY = new int[MAX_SLOTS];
    private final boolean[] slotHasX = new boolean[MAX_SLOTS];
    private final boolean[] slotHasY = new boolean[MAX_SLOTS];
    private boolean sawMtEvents = false;
    private boolean btnTouchReleasedThisFrame = false;

    public EvdevTouchTracker(DeviceSpec spec) {
        this.spec = spec;
    }

    public DeviceSpec getSpec() {
        return spec;
    }

    public static int detectRecordSize() {
        String arch = System.getProperty("os.arch", "");
        String dataModel = System.getProperty("sun.arch.data.model", "");
        if ("32".equals(dataModel)) {
            return RECORD_SIZE_32;
        }
        String lower = arch.toLowerCase(Locale.US);
        if (lower.contains("64") || "32".equals(dataModel) == false && lower.isEmpty()) {
            return RECORD_SIZE_64;
        }
        return RECORD_SIZE_32;
    }

    /**
     * Parses `/system/bin/getevent -p` (or `-lp`) output and returns the best matching
     * physical touchscreen device specification, or null if none found.
     */
    public static DeviceSpec parseGeteventP(String output) {
        List<DeviceSpec> candidates = parseAllCandidates(output);
        DeviceSpec best = null;
        for (int i = 0; i < candidates.size(); i++) {
            DeviceSpec c = candidates.get(i);
            if (best == null || c.score > best.score) {
                best = c;
            }
        }
        return best;
    }

    public static List<DeviceSpec> parseAllCandidates(String output) {
        List<DeviceSpec> results = new ArrayList<>();
        if (output == null || output.isEmpty()) {
            return results;
        }

        String[] lines = output.split("\\r?\\n");
        String curPath = null;
        String curName = "";
        boolean hasMtX = false;
        boolean hasMtY = false;
        int mtMinX = 0, mtMaxX = 0, mtMinY = 0, mtMaxY = 0;
        boolean hasAbsX = false;
        boolean hasAbsY = false;
        int absMinX = 0, absMaxX = 0, absMinY = 0, absMaxY = 0;
        boolean hasDirectProp = false;
        boolean inInputProps = false;

        for (int i = 0; i <= lines.length; i++) {
            String line = (i < lines.length) ? lines[i] : null;
            boolean isNewDevice = (line == null);
            Matcher headerMatcher = null;
            if (line != null) {
                headerMatcher = DEVICE_HEADER_PATTERN.matcher(line);
                if (headerMatcher.find()) {
                    isNewDevice = true;
                }
            }

            if (isNewDevice && curPath != null) {
                DeviceSpec spec = buildCandidate(
                        curPath, curName,
                        hasMtX, hasMtY, mtMinX, mtMaxX, mtMinY, mtMaxY,
                        hasAbsX, hasAbsY, absMinX, absMaxX, absMinY, absMaxY,
                        hasDirectProp);
                if (spec != null) {
                    results.add(spec);
                }
                curPath = null;
            }

            if (line == null) {
                break;
            }

            if (headerMatcher != null && headerMatcher.find(0)) {
                curPath = headerMatcher.group(1);
                curName = "";
                hasMtX = false;
                hasMtY = false;
                hasAbsX = false;
                hasAbsY = false;
                hasDirectProp = false;
                inInputProps = false;
                continue;
            }

            if (curPath == null) {
                continue;
            }

            Matcher nameMatcher = DEVICE_NAME_PATTERN.matcher(line);
            if (nameMatcher.find()) {
                curName = nameMatcher.group(1).trim();
                continue;
            }

            if (line.contains("input props:")) {
                inInputProps = true;
                if (line.contains("INPUT_PROP_DIRECT") || line.contains("0001")) {
                    hasDirectProp = true;
                }
                continue;
            }

            if (inInputProps) {
                if (line.contains("INPUT_PROP_DIRECT") || line.trim().equals("0001")) {
                    hasDirectProp = true;
                }
                if (line.contains("events:") || line.contains("ABS (")) {
                    inInputProps = false;
                }
            }

            Matcher absMatcher = ABS_AXIS_PATTERN.matcher(line);
            if (absMatcher.find()) {
                String code = absMatcher.group(1);
                int min = parseIntSafe(absMatcher.group(2), 0);
                int max = parseIntSafe(absMatcher.group(3), 0);
                if ("0035".equals(code) || "ABS_MT_POSITION_X".equals(code)) {
                    hasMtX = true;
                    mtMinX = min;
                    mtMaxX = max;
                } else if ("0036".equals(code) || "ABS_MT_POSITION_Y".equals(code)) {
                    hasMtY = true;
                    mtMinY = min;
                    mtMaxY = max;
                } else if ("0000".equals(code)) {
                    hasAbsX = true;
                    absMinX = min;
                    absMaxX = max;
                } else if ("0001".equals(code)) {
                    hasAbsY = true;
                    absMinY = min;
                    absMaxY = max;
                }
            }
        }
        return results;
    }

    private static DeviceSpec buildCandidate(
            String path,
            String name,
            boolean hasMtX, boolean hasMtY, int mtMinX, int mtMaxX, int mtMinY, int mtMaxY,
            boolean hasAbsX, boolean hasAbsY, int absMinX, int absMaxX, int absMinY, int absMaxY,
            boolean hasDirectProp) {

        boolean useMt = hasMtX && hasMtY && (mtMaxX - mtMinX) >= 200 && (mtMaxY - mtMinY) >= 200;
        boolean useAbs = !useMt && hasAbsX && hasAbsY
                && (absMaxX - absMinX) >= 200 && (absMaxY - absMinY) >= 200;
        if (!useMt && !useAbs) {
            return null;
        }

        int minX = useMt ? mtMinX : absMinX;
        int maxX = useMt ? mtMaxX : absMaxX;
        int minY = useMt ? mtMinY : absMinY;
        int maxY = useMt ? mtMaxY : absMaxY;

        int score = 0;
        if (useMt) {
            score += 2000;
        }
        if (hasDirectProp) {
            score += 1000;
        }

        String lower = name.toLowerCase(Locale.US);
        if (lower.contains("touch") || lower.contains("fts") || lower.contains("goodix")
                || lower.contains("synaptics") || lower.contains("novatek") || lower.contains("nt36")
                || lower.contains("gt9") || lower.contains("ilitek") || lower.contains("himax")
                || lower.contains("focal") || lower.contains("atmel") || lower.contains("sec_ts")
                || lower.contains("_ts") || lower.endsWith("ts") || lower.contains("panel")
                || lower.contains("screen") || lower.contains("xiaomi")) {
            score += 500;
        }
        if (lower.contains("fingerprint") || lower.contains("fpc") || lower.contains("goodix_fp")
                || lower.contains("uinput") || lower.contains("virtual") || lower.contains("mouse")
                || lower.contains("stylus") || lower.contains("pen") || lower.contains("keyboard")
                || lower.contains("headset") || lower.contains("jack")) {
            score -= 1500;
        }

        // Mild tie-breaker for larger coordinate span (primary display panel vs small auxiliary pad)
        long area = (long) (maxX - minX) * (long) (maxY - minY);
        score += (int) Math.min(400L, area / 50_000L);

        return new DeviceSpec(path, name, minX, maxX, minY, maxY, hasDirectProp, score);
    }

    /**
     * Decodes a single binary `struct input_event` record from buf[offset .. offset+recordSize-1]
     * and feeds it into the state machine. Returns true when a SYN_REPORT frame completes.
     */
    public boolean processRawRecord(byte[] buf, int offset, int recordSize) {
        int typeOffset = (recordSize == RECORD_SIZE_64) ? (offset + 16) : (offset + 8);
        int codeOffset = typeOffset + 2;
        int valOffset = typeOffset + 4;

        int type = (buf[typeOffset] & 0xFF) | ((buf[typeOffset + 1] & 0xFF) << 8);
        int code = (buf[codeOffset] & 0xFF) | ((buf[codeOffset + 1] & 0xFF) << 8);
        int value = (buf[valOffset] & 0xFF)
                | ((buf[valOffset + 1] & 0xFF) << 8)
                | ((buf[valOffset + 2] & 0xFF) << 16)
                | ((buf[valOffset + 3] & 0xFF) << 24);
        return processEvent(type, code, value);
    }

    /**
     * Processes one Linux input event `(type, code, value)`.
     * Returns true when `EV_SYN / SYN_REPORT` commits a consistent frame snapshot.
     */
    public boolean processEvent(int type, int code, int value) {
        if (type == EV_ABS) {
            if (code == ABS_MT_SLOT) {
                sawMtEvents = true;
                currentSlot = (value >= 0 && value < MAX_SLOTS) ? value : 0;
            } else if (code == ABS_MT_TRACKING_ID) {
                sawMtEvents = true;
                if (value >= 0) {
                    slotActive[currentSlot] = true;
                    slotLiftedThisFrame[currentSlot] = false;
                } else {
                    slotActive[currentSlot] = false;
                    slotLiftedThisFrame[currentSlot] = true;
                }
            } else if (code == ABS_MT_POSITION_X) {
                sawMtEvents = true;
                slotX[currentSlot] = value;
                slotHasX[currentSlot] = true;
                if (!slotActive[currentSlot] && !slotLiftedThisFrame[currentSlot]) {
                    slotActive[currentSlot] = true;
                }
            } else if (code == ABS_MT_POSITION_Y) {
                sawMtEvents = true;
                slotY[currentSlot] = value;
                slotHasY[currentSlot] = true;
                if (!slotActive[currentSlot] && !slotLiftedThisFrame[currentSlot]) {
                    slotActive[currentSlot] = true;
                }
            } else if (!sawMtEvents && code == ABS_X) {
                slotX[0] = value;
                slotHasX[0] = true;
                if (!slotLiftedThisFrame[0]) {
                    slotActive[0] = true;
                }
            } else if (!sawMtEvents && code == ABS_Y) {
                slotY[0] = value;
                slotHasY[0] = true;
                if (!slotLiftedThisFrame[0]) {
                    slotActive[0] = true;
                }
            }
            return false;
        }

        if (type == EV_KEY && code == BTN_TOUCH) {
            if (value == 0) {
                btnTouchReleasedThisFrame = true;
            } else {
                btnTouchReleasedThisFrame = false;
            }
            return false;
        }

        if (type == EV_SYN) {
            if (code == SYN_REPORT) {
                if (btnTouchReleasedThisFrame) {
                    for (int i = 0; i < MAX_SLOTS; i++) {
                        slotActive[i] = false;
                    }
                    btnTouchReleasedThisFrame = false;
                }
                for (int i = 0; i < MAX_SLOTS; i++) {
                    slotLiftedThisFrame[i] = false;
                }
                return true;
            }
            if (code == SYN_DROPPED) {
                for (int i = 0; i < MAX_SLOTS; i++) {
                    slotLiftedThisFrame[i] = false;
                }
            }
        }
        return false;
    }

    public int getActiveCount() {
        int count = 0;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (slotActive[i] && slotHasX[i] && slotHasY[i]) {
                count++;
            }
        }
        return count;
    }

    public int findFirstActiveSlot() {
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (slotActive[i] && slotHasX[i] && slotHasY[i]) {
                return i;
            }
        }
        return -1;
    }

    public int findActiveSlots(int[] outSlots, int maxCount) {
        int count = 0;
        int limit = Math.min(outSlots.length, maxCount);
        for (int i = 0; i < MAX_SLOTS && count < limit; i++) {
            if (slotActive[i] && slotHasX[i] && slotHasY[i]) {
                outSlots[count++] = i;
            }
        }
        return count;
    }

    public boolean isSlotActive(int slot) {
        return slot >= 0 && slot < MAX_SLOTS && slotActive[slot];
    }

    public int getSlotX(int slot) {
        return (slot >= 0 && slot < MAX_SLOTS) ? slotX[slot] : 0;
    }

    public int getSlotY(int slot) {
        return (slot >= 0 && slot < MAX_SLOTS) ? slotY[slot] : 0;
    }

    /**
     * Converts raw digitizer delta `(dRawX, dRawY)` into current display-oriented screen pixel
     * delta `(outDxDy[0], outDxDy[1])`, accounting for digitizer resolution and Surface.ROTATION_*.
     */
    public void rawDeltaToScreenDelta(
            float dRawX,
            float dRawY,
            int screenW,
            int screenH,
            int rotation,
            float[] outDxDy) {

        boolean rotated90or270 = (rotation == 1 || rotation == 3);
        float natW = rotated90or270 ? screenH : screenW;
        float natH = rotated90or270 ? screenW : screenH;

        float natDx = dRawX * (natW / (float) spec.spanX());
        float natDy = dRawY * (natH / (float) spec.spanY());

        switch (rotation) {
            case 1: // Surface.ROTATION_90 (90 deg CCW: phone top is on left edge)
                outDxDy[0] = natDy;
                outDxDy[1] = -natDx;
                break;
            case 2: // Surface.ROTATION_180 (upside down)
                outDxDy[0] = -natDx;
                outDxDy[1] = -natDy;
                break;
            case 3: // Surface.ROTATION_270 (90 deg CW: phone top is on right edge)
                outDxDy[0] = -natDy;
                outDxDy[1] = natDx;
                break;
            case 0: // Surface.ROTATION_0 (natural)
            default:
                outDxDy[0] = natDx;
                outDxDy[1] = natDy;
                break;
        }
    }

    private static int parseIntSafe(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            // Expected fallback on malformed or non-numeric token.
            return fallback;
        }
    }
}
