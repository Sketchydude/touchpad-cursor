package com.touchpadcursor;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Production Android implementation of {@link MouseBridgeDaemon.DaemonBackend}.
 *
 * Isolates all Android-only runtime APIs (Binder/ServiceManager reflection for IInputManager,
 * MotionEvent synthesis, SystemClock, and /system/bin/am broadcast token delivery) so
 * {@link MouseBridgeDaemon}'s socket server, mutual HMAC-SHA256 handshake, framing, and command
 * parser remain testable on a plain JVM.
 */
final class AndroidInputBackend implements MouseBridgeDaemon.DaemonBackend {

    private static final int INJECT_INPUT_EVENT_MODE_ASYNC = 0;
    private static final int DEFAULT_DISPLAY_ID = 0;
    private static final int VIRTUAL_DEVICE_ID = KeyCharacterMap.VIRTUAL_KEYBOARD; // -1
    private static final String TARGET_RECEIVER_COMPONENT =
            "com.touchpadcursor/.BridgeAuthReceiver";

    private final Object injectLock = new Object();
    private final MotionEvent.PointerProperties[] singleProp = new MotionEvent.PointerProperties[1];
    private final MotionEvent.PointerCoords[] singleCoord = new MotionEvent.PointerCoords[1];

    private Object inputManagerInstance;
    private Method injectMethod;
    private Method setDisplayIdMethod;

    AndroidInputBackend() {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0;
        p.toolType = MotionEvent.TOOL_TYPE_FINGER;
        singleProp[0] = p;

        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.size = 1.0f;
        singleCoord[0] = c;
    }

    boolean initInputManager() {
        // 1. Direct Binder via ServiceManager -> IInputManager.Stub.asInterface (Android 8-16 + HyperOS)
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            Method getService = smCls.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, "input");
            if (binder != null) {
                Class<?> stubCls = Class.forName("android.hardware.input.IInputManager$Stub");
                Method asInterface = stubCls.getMethod("asInterface", IBinder.class);
                Object iface = asInterface.invoke(null, binder);
                if (iface != null) {
                    inputManagerInstance = iface;
                    injectMethod = iface.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
                    System.out.println("Resolved IInputManager directly via ServiceManager.");
                }
            }
        } catch (Throwable t) {
            System.err.println("Direct IInputManager lookup failed, trying fallback: " + t);
        }

        // 2. Fallback: InputManagerGlobal.getInstance() (Android 14+)
        if (inputManagerInstance == null || injectMethod == null) {
            try {
                Class<?> globalCls = Class.forName("android.hardware.input.InputManagerGlobal");
                Method getInst = globalCls.getMethod("getInstance");
                inputManagerInstance = getInst.invoke(null);
                injectMethod = globalCls.getMethod("injectInputEvent", InputEvent.class, int.class);
                System.out.println("Resolved InputManagerGlobal.");
            } catch (Throwable t) {
                System.err.println("InputManagerGlobal lookup failed: " + t);
            }
        }

        // 3. Fallback: InputManager.getInstance() (Android 8-13)
        if (inputManagerInstance == null || injectMethod == null) {
            try {
                Class<?> imCls = Class.forName("android.hardware.input.InputManager");
                Method getInst = imCls.getMethod("getInstance");
                inputManagerInstance = getInst.invoke(null);
                injectMethod = imCls.getMethod("injectInputEvent", InputEvent.class, int.class);
                System.out.println("Resolved InputManager.");
            } catch (Throwable t) {
                System.err.println("InputManager lookup failed: " + t);
            }
        }

        try {
            setDisplayIdMethod = InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable ignored) {
            // Optional hidden API not present on every Android version; defaults to display 0.
            setDisplayIdMethod = null;
        }

        boolean ok = inputManagerInstance != null && injectMethod != null;
        if (!ok) {
            System.err.println("FATAL: could not obtain any InputManager/IInputManager instance.");
        }
        return ok;
    }

    @Override
    public long uptimeMillis() {
        return SystemClock.uptimeMillis();
    }

    @Override
    public void deliverAuthToken(String reason, String token) {
        // Never print or log the session auth token anywhere.
        String[] userTargets = new String[]{"current", "0"};
        for (int i = 0; i < userTargets.length; i++) {
            Process proc = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(
                        "/system/bin/am", "broadcast",
                        "--user", userTargets[i],
                        "--receiver-include-background",
                        "-f", "32",
                        "-n", TARGET_RECEIVER_COMPONENT,
                        "-a", BridgeAuthUtil.ACTION_BRIDGE_TOKEN,
                        "--es", BridgeAuthUtil.EXTRA_TOKEN, token);
                pb.redirectErrorStream(true);
                proc = pb.start();
                String completedLine = "";
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("Broadcast completed:")) {
                            completedLine = line.trim();
                        }
                    }
                }
                int exitCode = proc.waitFor();
                if (exitCode == 0 && !completedLine.isEmpty()) {
                    System.out.println("Auth token delivered (" + reason + ", user="
                            + userTargets[i] + "): " + completedLine);
                    return;
                }
                System.err.println("Auth token broadcast attempt (" + reason + ", user="
                        + userTargets[i] + ") exit=" + exitCode);
            } catch (Throwable t) {
                System.err.println("Auth token broadcast error (" + reason + ", user="
                        + userTargets[i] + "): " + t.getClass().getSimpleName());
            } finally {
                if (proc != null) {
                    try {
                        proc.destroy();
                    } catch (Throwable ignored) {
                        // Cleanup path: broadcast process already exited.
                    }
                }
            }
        }
    }

    @Override
    public boolean injectHoverProbe() {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;

        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = 1f;
        coords[0].y = 1f;
        coords[0].pressure = 0f;
        coords[0].size = 1f;

        MotionEvent ev = MotionEvent.obtain(
                now, now, MotionEvent.ACTION_HOVER_MOVE,
                1, props, coords,
                0, 0, 1.0f, 1.0f,
                VIRTUAL_DEVICE_ID, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            return inject(ev);
        } finally {
            ev.recycle();
        }
    }

    @Override
    public void injectTouchClick(float x, float y, long holdMs) {
        long downTime = SystemClock.uptimeMillis();
        injectTouchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 1.0f);
        if (holdMs > 0L) {
            SystemClock.sleep(holdMs);
        }
        long upTime = SystemClock.uptimeMillis();
        injectTouchEvent(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0.0f);
    }

    @Override
    public void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs) {
        long downTime = SystemClock.uptimeMillis();
        injectTouchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy, 1.0f);

        int steps = Math.max(6, (int) (durationMs / 16L));
        long sleepStep = Math.max(8L, durationMs / steps);
        for (int i = 1; i <= steps; i++) {
            SystemClock.sleep(sleepStep);
            float t = (float) i / (float) steps;
            float cx = sx + (ex - sx) * t;
            float cy = sy + (ey - sy) * t;
            injectTouchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx, cy, 1.0f);
        }
        injectTouchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, ex, ey, 0.0f);
    }

    @Override
    public boolean injectTouchEvent(long downTime, long eventTime, int action, float x, float y, float pressure) {
        synchronized (injectLock) {
            singleProp[0].id = 0;
            singleProp[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
            singleCoord[0].clear();
            singleCoord[0].x = x;
            singleCoord[0].y = y;
            singleCoord[0].pressure = pressure;
            singleCoord[0].size = 1.0f;

            MotionEvent ev = MotionEvent.obtain(
                    downTime, eventTime, action,
                    1, singleProp, singleCoord,
                    0, 0, 1.0f, 1.0f,
                    VIRTUAL_DEVICE_ID, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try {
                return inject(ev);
            } finally {
                ev.recycle();
            }
        }
    }

    private boolean inject(InputEvent event) {
        if (setDisplayIdMethod != null) {
            try {
                setDisplayIdMethod.invoke(event, DEFAULT_DISPLAY_ID);
            } catch (Throwable ignored) {
                // Best-effort displayId tagging on APIs where setDisplayId is hidden/restricted.
            }
        }
        try {
            Object res = injectMethod.invoke(
                    inputManagerInstance, event, INJECT_INPUT_EVENT_MODE_ASYNC);
            return Boolean.TRUE.equals(res);
        } catch (InvocationTargetException ite) {
            if (ite.getCause() instanceof SecurityException) {
                throw (SecurityException) ite.getCause();
            }
            System.err.println("injectInputEvent InvocationTargetException: " + ite.getCause());
            return false;
        } catch (Throwable t) {
            System.err.println("injectInputEvent error: " + t);
            return false;
        }
    }
}
