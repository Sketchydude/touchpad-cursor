package com.touchpadcursor;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Self-contained shell daemon launched via app_process (UID 2000, no root):
 *   adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
 *   adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); \
 *     setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon \
 *     </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &'
 *
 * v3.6.0 (Protocol V5) — Authenticated Kernel Evdev-Tracked Live Drag & Live Scroll Engine:
 * - Security hardening: generates a fresh 256-bit cryptographically random session token on
 *   startup (never logged) and delivers it exclusively to com.touchpadcursor/.BridgeAuthReceiver
 *   via an explicit DUMP-permission-protected broadcast. Every TCP client on 127.0.0.1:41973 must
 *   send "AUTH <token>" within 500 ms (verified in constant time) before any command is accepted.
 * - Unauthenticated/rogue local apps are rejected immediately with ERR_AUTH and cannot disrupt an
 *   already-authenticated Touchpad Cursor session.
 * - Reads the physical touchscreen directly from Linux kernel `/dev/input/eventX` and injects clean
 *   single-pointer ACTION_DOWN -> ACTION_MOVE -> ACTION_UP streams (deviceId=-1) at 120 FPS.
 */
public final class MouseBridgeDaemon {

    public static final String BIND_HOST = "127.0.0.1";
    public static final int PORT = 41973;

    /** Protocol V5 mutual HMAC-SHA256 handshake constants verified by MouseBridgeClient. */
    public static final String PROTOCOL_V5_EVDEV_PREFIX = "OK V5 EVDEV";
    public static final String PROTOCOL_V5_BRIDGE_ONLY = "OK V5 BRIDGE_ONLY";
    public static final String AUTH_CHALLENGE_PREFIX = "CHAL ";
    public static final String AUTH2_CMD_PREFIX = "AUTH2 ";
    public static final String AUTH2_OK_PREFIX = "OK AUTH2 ";
    public static final String AUTH_ERR_REPLY = "ERR_AUTH";

    /** Kept for defense-in-depth compatibility with TouchpadOverlayView. */
    public static final int SYNTHETIC_POINTER_ID = 15;

    private static final int INJECT_INPUT_EVENT_MODE_ASYNC = 0;
    private static final int DEFAULT_DISPLAY_ID = 0;
    private static final int VIRTUAL_DEVICE_ID = KeyCharacterMap.VIRTUAL_KEYBOARD; // -1

    private static final int AUTH_HANDSHAKE_TIMEOUT_MS = 300;
    private static final int MAX_PENDING_AUTH_HANDLERS = 6;
    private static final int MAX_CONCURRENT_ASYNC_OPS = 2;
    private static final long TOKEN_REDELIVERY_MIN_INTERVAL_MS = 10_000L;
    private static final String TARGET_RECEIVER_COMPONENT =
            "com.touchpadcursor/.BridgeAuthReceiver";

    private static final float MIN_COORD_BOUND = -10000f;
    private static final float MAX_COORD_BOUND = 20000f;
    private static final int MAX_DISPLAY_DIM = 16384;

    private static final long MIN_MOVE_INJECT_INTERVAL_MS = 8L; // ~120 Hz
    private static final float MIN_SCROLL_COMMIT_TRAVEL_PX = 18f;

    private static final int SESSION_NONE = 0;
    private static final int SESSION_DRAG = 1;
    private static final int SESSION_SCROLL = 2;

    private final boolean verbose;
    private volatile boolean writeErrLogged = false;
    private final String sessionAuthToken = BridgeAuthUtil.generateToken();
    private final AtomicInteger pendingAuthHandlers = new AtomicInteger(0);
    private final AtomicInteger activeAsyncOps = new AtomicInteger(0);
    private final AtomicInteger clientSeq = new AtomicInteger(0);
    private final Object tokenDeliverLock = new Object();
    private final Object injectLock = new Object();
    private long lastTokenDeliverMs = 0L;

    private Object inputManagerInstance;
    private Method injectMethod;
    private Method setDisplayIdMethod;

    // Pre-allocated single-pointer buffers for zero-GC injection
    private final MotionEvent.PointerProperties[] singleProp = new MotionEvent.PointerProperties[1];
    private final MotionEvent.PointerCoords[] singleCoord = new MotionEvent.PointerCoords[1];

    // Bidirectional authenticated client socket output (protected by clientOutLock)
    private final Object clientOutLock = new Object();
    private Socket activeClientSocket = null;
    private BufferedWriter activeClientOut = null;

    // Kernel evdev touchscreen state (protected by evdevLock)
    private final Object evdevLock = new Object();
    private volatile boolean evdevReady = false;
    private EvdevTouchTracker.DeviceSpec evdevSpec = null;
    private EvdevTouchTracker evdevTracker = null;
    private int evdevRecordSize = EvdevTouchTracker.RECORD_SIZE_64;
    private final float[] tmpScreenDelta = new float[2];
    private final int[] tmpActiveSlots = new int[4];

    // Active evdev-tracked drag/scroll session (guarded by evdevLock)
    private int sessionMode = SESSION_NONE;
    private long sessionDownTimeMs = 0L;
    private long lastMoveInjectMs = 0L;
    private int sessionMoveCount = 0;
    private int sessionReanchorCount = 0;

    // Shared display parameters for current session
    private int sessScreenW = 1080;
    private int sessScreenH = 2400;
    private int sessRotation = 0;

    // Live Drag session state
    private int dragSlot = -1;
    private int dragLastRawX = 0;
    private int dragLastRawY = 0;
    private float dragCursorX = 0f;
    private float dragCursorY = 0f;
    private float dragSensitivity = 1.6f;
    private boolean dragDirty = false;

    // Live Scroll session state
    private int scrollSlot0 = -1;
    private int scrollSlot1 = -1;
    private float scrollLastMidRawX = 0f;
    private float scrollLastMidRawY = 0f;
    private float scrollAnchorX = 0f;
    private float scrollAnchorY = 0f;
    private float scrollVirtualX = 0f;
    private float scrollVirtualY = 0f;
    private float scrollSpeed = 1.0f;
    private boolean scrollInvert = false;
    private boolean scrollHorizontal = false;
    private float scrollSafeLeft = 48f;
    private float scrollSafeRight = 1032f;
    private float scrollSafeTop = 48f;
    private float scrollSafeBottom = 2352f;
    private float scrollPendingDx = 0f;
    private float scrollPendingDy = 0f;
    private float scrollTotalTravelPx = 0f;

    private volatile boolean running = true;

    public static void main(String[] args) {
        boolean verboseMode = false;
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if ("--verbose".equals(args[i]) || "-v".equals(args[i])) {
                    verboseMode = true;
                }
            }
        }
        System.out.println("MouseBridgeDaemon V5 (Evdev Real-Time + Mutual HMAC-SHA256 Auth) starting...");
        MouseBridgeDaemon daemon = new MouseBridgeDaemon(verboseMode);
        daemon.run();
    }

    private MouseBridgeDaemon(boolean verbose) {
        this.verbose = verbose;
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0;
        p.toolType = MotionEvent.TOOL_TYPE_FINGER;
        singleProp[0] = p;

        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.size = 1.0f;
        singleCoord[0] = c;
    }

    private boolean initInputManager() {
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
            // Optional hidden InputEvent.setDisplayId API; fall back to null on unsupported ROMs.
            setDisplayIdMethod = null;
        }

        boolean ok = inputManagerInstance != null && injectMethod != null;
        if (!ok) {
            System.err.println("FATAL: could not obtain any InputManager/IInputManager instance.");
        }
        return ok;
    }

    private void initEvdevReader() {
        evdevRecordSize = EvdevTouchTracker.detectRecordSize();
        String output = runGeteventP();
        List<EvdevTouchTracker.DeviceSpec> candidates = EvdevTouchTracker.parseAllCandidates(output);
        if (candidates.isEmpty()) {
            System.err.println("Evdev UNAVAILABLE: no touchscreen found in getevent -p output.");
            return;
        }

        Collections.sort(candidates, new Comparator<EvdevTouchTracker.DeviceSpec>() {
            @Override
            public int compare(EvdevTouchTracker.DeviceSpec a, EvdevTouchTracker.DeviceSpec b) {
                return Integer.compare(b.score, a.score);
            }
        });

        for (int i = 0; i < candidates.size(); i++) {
            EvdevTouchTracker.DeviceSpec spec = candidates.get(i);
            System.out.println("Evdev candidate[" + i + "] score=" + spec.score + ": " + spec);
        }

        for (int i = 0; i < candidates.size(); i++) {
            final EvdevTouchTracker.DeviceSpec spec = candidates.get(i);
            try {
                final FileInputStream fis = new FileInputStream(spec.path);
                synchronized (evdevLock) {
                    evdevSpec = spec;
                    evdevTracker = new EvdevTouchTracker(spec);
                    evdevReady = true;
                }
                System.out.println("Evdev READY: " + spec + " recordSize=" + evdevRecordSize);

                Thread reader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        runEvdevReadLoop(fis, spec.path);
                    }
                }, "EvdevTouchReader");
                reader.setDaemon(true);
                reader.setPriority(Thread.MAX_PRIORITY);
                reader.start();
                return;
            } catch (Throwable t) {
                System.err.println("Evdev failed to open " + spec.path + ": " + t);
            }
        }

        System.err.println("Evdev UNAVAILABLE: could not open any touchscreen device for reading.");
    }

    private String runGeteventP() {
        String[][] cmds = new String[][]{
                {"/system/bin/getevent", "-p"},
                {"getevent", "-p"}
        };
        for (int i = 0; i < cmds.length; i++) {
            Process proc = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(cmds[i]);
                pb.redirectErrorStream(true);
                proc = pb.start();
                StringBuilder sb = new StringBuilder(4096);
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
                proc.waitFor();
                if (sb.length() > 0) {
                    return sb.toString();
                }
            } catch (Throwable t) {
                System.err.println("getevent -p attempt failed (" + cmds[i][0] + "): " + t);
            } finally {
                if (proc != null) {
                    try {
                        proc.destroy();
                    } catch (Throwable ignored) {
                        // Safe cleanup: getevent subprocess may already have exited.
                    }
                }
            }
        }
        return "";
    }

    private void runEvdevReadLoop(InputStream in, String path) {
        final int recSize = evdevRecordSize;
        final byte[] buf = new byte[recSize * 64];
        int carry = 0;

        try (InputStream stream = in) {
            while (running) {
                int n = stream.read(buf, carry, buf.length - carry);
                if (n < 0) {
                    break;
                }
                int total = carry + n;
                int offset = 0;
                while (offset + recSize <= total) {
                    synchronized (evdevLock) {
                        if (evdevTracker != null
                                && evdevTracker.processRawRecord(buf, offset, recSize)) {
                            onEvdevFrameLocked();
                        }
                    }
                    offset += recSize;
                }
                carry = total - offset;
                if (carry > 0 && offset > 0) {
                    System.arraycopy(buf, offset, buf, 0, carry);
                }
            }
        } catch (Throwable t) {
            if (running) {
                System.err.println("EvdevTouchReader stopped on " + path + ": " + t);
            }
        } finally {
            evdevReady = false;
            cancelActiveEvdevSession(true);
        }
    }

    private void run() {
        if (!initInputManager()) {
            System.exit(1);
            return;
        }

        try {
            boolean probeOk = injectHoverProbe();
            System.out.println("Startup inject probe: " + (probeOk ? "OK" : "FAILED"));
        } catch (SecurityException se) {
            System.err.println("Startup SecurityException (HyperOS: enable USB Debugging Security Settings): "
                    + se.getMessage());
        } catch (Throwable t) {
            System.err.println("Startup probe exception: " + t);
        }

        initEvdevReader();

        ServerSocket server = null;
        try {
            InetAddress loopback = InetAddress.getByName(BIND_HOST);
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(loopback, PORT), 8);
            System.out.println("MouseBridgeDaemon V5 listening on " + BIND_HOST + ":" + PORT
                    + " (mutual HMAC-SHA256 auth active)");

            // Deliver fresh 256-bit token exclusively to com.touchpadcursor/.BridgeAuthReceiver
            // right after binding the socket so reconnects succeed immediately.
            deliverAuthTokenAsync("startup", true);

            while (running) {
                final Socket client = server.accept();
                if (pendingAuthHandlers.get() >= MAX_PENDING_AUTH_HANDLERS) {
                    try {
                        client.close();
                    } catch (Throwable ignored) {
                        // Safe cleanup: dropping excess pending client socket.
                    }
                    continue;
                }
                client.setTcpNoDelay(true);
                pendingAuthHandlers.incrementAndGet();
                Thread handler = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(client);
                    }
                }, "BridgeClient-" + clientSeq.incrementAndGet());
                handler.setDaemon(true);
                handler.start();
            }
        } catch (Throwable t) {
            if (running) {
                System.err.println("MouseBridgeDaemon server error: " + t);
            }
        } finally {
            if (server != null) {
                try {
                    server.close();
                } catch (Throwable ignored) {
                    // Safe cleanup: server socket shutdown.
                }
            }
        }
    }

    private void deliverAuthTokenAsync(final String reason, boolean force) {
        long now = SystemClock.uptimeMillis();
        synchronized (tokenDeliverLock) {
            if (!force && (now - lastTokenDeliverMs) < TOKEN_REDELIVERY_MIN_INTERVAL_MS) {
                return;
            }
            lastTokenDeliverMs = now;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                deliverAuthTokenToApp(reason);
            }
        }, "BridgeTokenDeliver");
        t.setDaemon(true);
        t.start();
    }

    private void deliverAuthTokenToApp(String reason) {
        // Never print or log sessionAuthToken anywhere.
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
                        "--es", BridgeAuthUtil.EXTRA_TOKEN, sessionAuthToken);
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
                        // Safe cleanup: auth-broadcast subprocess may already have exited.
                    }
                }
            }
        }
    }

    private void handleClient(Socket client) {
        boolean pendingSlotHeld = true;
        boolean authenticated = false;
        try (Socket s = client;
             BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 512);
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))) {

            // Strict mutual HMAC-SHA256 challenge-response handshake with bounded line reads:
            // 1. Server sends fresh 128-bit challenge nonce.
            String serverNonce = BridgeAuthUtil.generateNonce();
            s.setSoTimeout(AUTH_HANDSHAKE_TIMEOUT_MS);
            out.write(AUTH_CHALLENGE_PREFIX);
            out.write(serverNonce);
            out.write('\n');
            out.flush();

            // 2. Client must respond within 300 ms with: AUTH2 <32-hex-client-nonce> <64-hex-hmac>
            String firstLine = BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
            if (firstLine == null) {
                return;
            }
            firstLine = firstLine.trim();

            boolean authProtocolAttempt = firstLine.startsWith(AUTH2_CMD_PREFIX)
                    || firstLine.startsWith("AUTH ");
            String clientNonce = null;
            String clientMac = null;
            if (firstLine.startsWith(AUTH2_CMD_PREFIX)) {
                String[] authParts = firstLine.split(" ");
                if (authParts.length == 3) {
                    clientNonce = authParts[1];
                    clientMac = authParts[2];
                }
            }

            if (!BridgeAuthUtil.verifyClientProof(
                    sessionAuthToken, serverNonce, clientNonce, clientMac)) {
                out.write(AUTH_ERR_REPLY);
                out.write('\n');
                out.flush();
                // Rate-limited re-broadcast ONLY on genuine AUTH protocol attempts so random
                // port-scanners cannot abuse /system/bin/am broadcast.
                if (authProtocolAttempt) {
                    deliverAuthTokenAsync("auth-refresh", false);
                }
                return;
            }

            // 3. Release pending-auth slot immediately so an active client never blocks handshakes.
            authenticated = true;
            if (pendingSlotHeld) {
                pendingSlotHeld = false;
                pendingAuthHandlers.decrementAndGet();
            }
            s.setSoTimeout(0);

            String serverMac = BridgeAuthUtil.computeServerProof(
                    sessionAuthToken, serverNonce, clientNonce);
            if (serverMac == null) {
                return;
            }

            Socket previousSocket;
            synchronized (clientOutLock) {
                previousSocket = activeClientSocket;
                activeClientSocket = s;
                activeClientOut = out;
            }
            if (previousSocket != null && previousSocket != s) {
                try {
                    previousSocket.close();
                } catch (Throwable ignored) {
                    // Safe cleanup: closing superseded client socket.
                }
            }

            sendClientLine(AUTH2_OK_PREFIX + serverMac);

            String line;
            while (running && (line = BridgeAuthUtil.readBoundedLine(
                    in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES)) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }
                String reply = processCommand(line);
                if (reply != null) {
                    sendClientLine(reply);
                }
            }
        } catch (Throwable t) {
            if (running) {
                System.err.println("Client handler error: " + t.getClass().getSimpleName());
            }
        } finally {
            if (pendingSlotHeld) {
                pendingAuthHandlers.decrementAndGet();
            }
            if (authenticated) {
                boolean wasActive = false;
                synchronized (clientOutLock) {
                    if (activeClientSocket == client) {
                        activeClientSocket = null;
                        activeClientOut = null;
                        wasActive = true;
                    }
                }
                if (wasActive) {
                    cancelActiveEvdevSession(false);
                }
            }
        }
    }

    private void sendClientLine(String line) {
        synchronized (clientOutLock) {
            if (activeClientOut == null) {
                return;
            }
            try {
                activeClientOut.write(line);
                activeClientOut.write('\n');
                activeClientOut.flush();
                writeErrLogged = false;
            } catch (Throwable t) {
                if (running && !writeErrLogged) {
                    writeErrLogged = true;
                    System.err.println("Client write failed: " + t.getClass().getSimpleName());
                }
            }
        }
    }

    private String processCommand(String line) {
        String[] parts = line.split(" ");
        String cmd = parts[0];

        try {
            if ("PING".equals(cmd)) {
                boolean ok = injectHoverProbe();
                if (!ok) {
                    return "ERR_INJECT";
                }
                if (evdevReady && evdevSpec != null) {
                    return PROTOCOL_V5_EVDEV_PREFIX + " " + evdevSpec.path
                            + " " + evdevSpec.spanX() + "x" + evdevSpec.spanY();
                }
                return PROTOCOL_V5_BRIDGE_ONLY;
            }
            if ("QUIT".equals(cmd)) {
                running = false;
                return "BYE";
            }
            // Instant click when 0 fingers are down: C <x> <y>
            if ("C".equals(cmd) && parts.length >= 3) {
                cancelActiveEvdevSession(false);
                injectTouchClick(parseCoord(parts[1]), parseCoord(parts[2]), 12L);
                return null;
            }
            // Context-menu long-press when 0 fingers are down: R <x> <y>
            if ("R".equals(cmd) && parts.length >= 3) {
                cancelActiveEvdevSession(false);
                final float x = parseCoord(parts[1]);
                final float y = parseCoord(parts[2]);
                if (activeAsyncOps.incrementAndGet() > MAX_CONCURRENT_ASYNC_OPS) {
                    activeAsyncOps.decrementAndGet();
                    return null;
                }
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            injectTouchClick(x, y, 600L);
                        } catch (Throwable t) {
                            System.err.println(verbose
                                    ? ("Async injectTouchClick failed x=" + x + " y=" + y + ": " + t)
                                    : ("Async injectTouchClick failed: " + t.getClass().getSimpleName()));
                        } finally {
                            activeAsyncOps.decrementAndGet();
                        }
                    }
                }, "BridgeRightClick");
                t.setDaemon(true);
                t.start();
                return null;
            }
            // Smooth fallback swipe (used if evdev is unavailable): SW <sx> <sy> <ex> <ey> <durMs>
            if ("SW".equals(cmd) && parts.length >= 6) {
                cancelActiveEvdevSession(false);
                final float sx = parseCoord(parts[1]);
                final float sy = parseCoord(parts[2]);
                final float ex = parseCoord(parts[3]);
                final float ey = parseCoord(parts[4]);
                final long dur = Math.max(120L, Math.min(800L, Long.parseLong(parts[5])));
                if (activeAsyncOps.incrementAndGet() > MAX_CONCURRENT_ASYNC_OPS) {
                    activeAsyncOps.decrementAndGet();
                    return null;
                }
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            injectSmoothSwipe(sx, sy, ex, ey, dur);
                        } finally {
                            activeAsyncOps.decrementAndGet();
                        }
                    }
                }, "BridgeSwipe");
                t.setDaemon(true);
                t.start();
                return null;
            }
            // Start Evdev-Tracked Live Drag:
            // ED <cursorX> <cursorY> <screenW> <screenH> <rotation> <sensitivity>
            if ("ED".equals(cmd) && parts.length >= 7) {
                startEvdevDrag(
                        parseCoord(parts[1]),
                        parseCoord(parts[2]),
                        parseDisplayDim(parts[3]),
                        parseDisplayDim(parts[4]),
                        parseRotation(parts[5]),
                        clamp(parseFiniteFloat(parts[6]), 0.1f, 10.0f));
                return null;
            }
            // Start Evdev-Tracked Live 2-Finger Scroll:
            // ES <anchorX> <anchorY> <screenW> <screenH> <rotation> <scrollSpeed>
            //    <invert:0|1> <axis:0=V|1=H> <safeInsetPx> <initDx> <initDy>
            if ("ES".equals(cmd) && parts.length >= 12) {
                startEvdevScroll(
                        parseCoord(parts[1]),
                        parseCoord(parts[2]),
                        parseDisplayDim(parts[3]),
                        parseDisplayDim(parts[4]),
                        parseRotation(parts[5]),
                        clamp(parseFiniteFloat(parts[6]), 0.1f, 10.0f),
                        "1".equals(parts[7]),
                        "1".equals(parts[8]),
                        clamp(parseFiniteFloat(parts[9]), 0f, 2000f),
                        clamp(parseFiniteFloat(parts[10]), -2000f, 2000f),
                        clamp(parseFiniteFloat(parts[11]), -2000f, 2000f));
                return null;
            }
            // Cancel any active evdev session: EC
            if ("EC".equals(cmd)) {
                cancelActiveEvdevSession(false);
                return null;
            }
        } catch (SecurityException se) {
            System.err.println("SecurityException during " + cmd + ": " + se.getMessage());
            return "ERR_SECURITY";
        } catch (Throwable t) {
            System.err.println("Error during " + cmd + ": " + t);
        }
        return null;
    }

    // ---- Evdev-Tracked Live Drag ----

    private void startEvdevDrag(
            float cursorX,
            float cursorY,
            int screenW,
            int screenH,
            int rotation,
            float sensitivity) {
        synchronized (evdevLock) {
            if (!evdevReady || evdevTracker == null) {
                sendClientLine(String.format(Locale.US, "E %.1f %.1f", cursorX, cursorY));
                return;
            }
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, false);
            }

            int slot = evdevTracker.findFirstActiveSlot();
            if (slot < 0) {
                if (verbose) {
                    System.out.println("ED skipped: no active evdev finger");
                }
                sendClientLine(String.format(Locale.US, "E %.1f %.1f", cursorX, cursorY));
                return;
            }

            sessScreenW = Math.max(1, screenW);
            sessScreenH = Math.max(1, screenH);
            sessRotation = rotation;

            dragSlot = slot;
            dragLastRawX = evdevTracker.getSlotX(slot);
            dragLastRawY = evdevTracker.getSlotY(slot);
            dragCursorX = clamp(cursorX, 0f, sessScreenW - 1f);
            dragCursorY = clamp(cursorY, 0f, sessScreenH - 1f);
            dragSensitivity = sensitivity;
            dragDirty = false;
            sessionMoveCount = 0;

            long now = SystemClock.uptimeMillis();
            boolean ok = injectTouchEvent(now, now, MotionEvent.ACTION_DOWN, dragCursorX, dragCursorY, 1.0f);
            if (!ok) {
                System.err.println("ED ACTION_DOWN failed at (" + dragCursorX + "," + dragCursorY + ")");
                sendClientLine(String.format(Locale.US, "E %.1f %.1f", dragCursorX, dragCursorY));
                return;
            }

            sessionMode = SESSION_DRAG;
            sessionDownTimeMs = now;
            lastMoveInjectMs = now;
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ED start slot=%d pos=(%.1f,%.1f) rot=%d sens=%.2f",
                        slot, dragCursorX, dragCursorY, rotation, sensitivity));
            }
        }
    }

    // ---- Evdev-Tracked Live 2-Finger Scroll ----

    private void startEvdevScroll(
            float anchorX,
            float anchorY,
            int screenW,
            int screenH,
            int rotation,
            float speed,
            boolean invert,
            boolean horizontal,
            float safeInsetPx,
            float initDx,
            float initDy) {
        synchronized (evdevLock) {
            if (!evdevReady || evdevTracker == null) {
                sendClientLine("SE");
                return;
            }
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, false);
            }

            int count = evdevTracker.findActiveSlots(tmpActiveSlots, 2);
            if (count < 2) {
                if (verbose) {
                    System.out.println("ES skipped: only " + count + " active evdev finger(s)");
                }
                sendClientLine("SE");
                return;
            }

            sessScreenW = Math.max(1, screenW);
            sessScreenH = Math.max(1, screenH);
            sessRotation = rotation;

            scrollSlot0 = tmpActiveSlots[0];
            scrollSlot1 = tmpActiveSlots[1];
            scrollLastMidRawX = 0.5f * (evdevTracker.getSlotX(scrollSlot0) + evdevTracker.getSlotX(scrollSlot1));
            scrollLastMidRawY = 0.5f * (evdevTracker.getSlotY(scrollSlot0) + evdevTracker.getSlotY(scrollSlot1));

            scrollAnchorX = clamp(anchorX, 0f, sessScreenW - 1f);
            scrollAnchorY = clamp(anchorY, 0f, sessScreenH - 1f);
            scrollVirtualX = scrollAnchorX;
            scrollVirtualY = scrollAnchorY;
            scrollSpeed = speed;
            scrollInvert = invert;
            scrollHorizontal = horizontal;

            float inset = Math.max(24f, safeInsetPx);
            scrollSafeLeft = Math.min(inset, sessScreenW * 0.25f);
            scrollSafeRight = Math.max(scrollSafeLeft + 4f, sessScreenW - scrollSafeLeft);
            scrollSafeTop = Math.min(inset, sessScreenH * 0.25f);
            scrollSafeBottom = Math.max(scrollSafeTop + 4f, sessScreenH - scrollSafeTop);

            scrollPendingDx = 0f;
            scrollPendingDy = 0f;
            scrollTotalTravelPx = 0f;
            sessionMoveCount = 0;
            sessionReanchorCount = 0;

            long now = SystemClock.uptimeMillis();
            boolean ok = injectTouchEvent(now, now, MotionEvent.ACTION_DOWN, scrollAnchorX, scrollAnchorY, 1.0f);
            if (!ok) {
                System.err.println("ES ACTION_DOWN failed at (" + scrollAnchorX + "," + scrollAnchorY + ")");
                sendClientLine("SE");
                return;
            }

            sessionMode = SESSION_SCROLL;
            sessionDownTimeMs = now;
            lastMoveInjectMs = now;

            // Apply initial axis-lock movement right away so there is zero dead-zone feel
            if (initDx != 0f || initDy != 0f) {
                applyScrollStepLocked(initDx, initDy, SystemClock.uptimeMillis());
            }

            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ES start slots=(%d,%d) anchor=(%.1f,%.1f) axis=%s rot=%d spd=%.2f",
                        scrollSlot0, scrollSlot1, scrollAnchorX, scrollAnchorY,
                        horizontal ? "H" : "V", rotation, speed));
            }
        }
    }

    private void onEvdevFrameLocked() {
        if (sessionMode == SESSION_DRAG) {
            handleEvdevDragFrameLocked();
        } else if (sessionMode == SESSION_SCROLL) {
            handleEvdevScrollFrameLocked();
        }
    }

    private void handleEvdevDragFrameLocked() {
        if (!evdevTracker.isSlotActive(dragSlot)) {
            if (dragDirty) {
                long now = SystemClock.uptimeMillis();
                injectTouchEvent(sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, dragCursorX, dragCursorY, 1.0f);
                dragDirty = false;
            }
            finishActiveSessionLocked(false, true);
            return;
        }

        int rx = evdevTracker.getSlotX(dragSlot);
        int ry = evdevTracker.getSlotY(dragSlot);
        int dRawX = rx - dragLastRawX;
        int dRawY = ry - dragLastRawY;
        dragLastRawX = rx;
        dragLastRawY = ry;

        if (dRawX == 0 && dRawY == 0) {
            return;
        }

        evdevTracker.rawDeltaToScreenDelta(dRawX, dRawY, sessScreenW, sessScreenH, sessRotation, tmpScreenDelta);
        float maxSpike = Math.max(sessScreenW, sessScreenH) * 0.35f;
        if (Math.hypot(tmpScreenDelta[0], tmpScreenDelta[1]) > maxSpike) {
            return;
        }

        float nextX = clamp(dragCursorX + tmpScreenDelta[0] * dragSensitivity, 0f, sessScreenW - 1f);
        float nextY = clamp(dragCursorY + tmpScreenDelta[1] * dragSensitivity, 0f, sessScreenH - 1f);
        if (nextX != dragCursorX || nextY != dragCursorY) {
            dragCursorX = nextX;
            dragCursorY = nextY;
            dragDirty = true;
        }

        long now = SystemClock.uptimeMillis();
        if (dragDirty && (now - lastMoveInjectMs) >= MIN_MOVE_INJECT_INTERVAL_MS) {
            injectTouchEvent(sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, dragCursorX, dragCursorY, 1.0f);
            sendClientLine(String.format(Locale.US, "P %.1f %.1f", dragCursorX, dragCursorY));
            lastMoveInjectMs = now;
            dragDirty = false;
            sessionMoveCount++;
        }
    }

    private void handleEvdevScrollFrameLocked() {
        if (!evdevTracker.isSlotActive(scrollSlot0) || !evdevTracker.isSlotActive(scrollSlot1)) {
            if (scrollPendingDx != 0f || scrollPendingDy != 0f) {
                applyScrollStepLocked(scrollPendingDx, scrollPendingDy, SystemClock.uptimeMillis());
                scrollPendingDx = 0f;
                scrollPendingDy = 0f;
            }
            boolean cancelInsteadOfUp = (scrollTotalTravelPx < MIN_SCROLL_COMMIT_TRAVEL_PX);
            finishActiveSessionLocked(cancelInsteadOfUp, true);
            return;
        }

        float midRawX = 0.5f * (evdevTracker.getSlotX(scrollSlot0) + evdevTracker.getSlotX(scrollSlot1));
        float midRawY = 0.5f * (evdevTracker.getSlotY(scrollSlot0) + evdevTracker.getSlotY(scrollSlot1));
        float dRawX = midRawX - scrollLastMidRawX;
        float dRawY = midRawY - scrollLastMidRawY;
        scrollLastMidRawX = midRawX;
        scrollLastMidRawY = midRawY;

        if (dRawX == 0f && dRawY == 0f) {
            return;
        }

        evdevTracker.rawDeltaToScreenDelta(dRawX, dRawY, sessScreenW, sessScreenH, sessRotation, tmpScreenDelta);
        float maxSpike = Math.max(sessScreenW, sessScreenH) * 0.35f;
        if (Math.hypot(tmpScreenDelta[0], tmpScreenDelta[1]) > maxSpike) {
            return;
        }

        float dx = scrollHorizontal ? (tmpScreenDelta[0] * scrollSpeed) : 0f;
        float dy = scrollHorizontal ? 0f : (tmpScreenDelta[1] * scrollSpeed);
        if (scrollInvert) {
            dx = -dx;
            dy = -dy;
        }

        scrollPendingDx += dx;
        scrollPendingDy += dy;

        long now = SystemClock.uptimeMillis();
        if ((now - lastMoveInjectMs) >= MIN_MOVE_INJECT_INTERVAL_MS
                && (Math.abs(scrollPendingDx) >= 0.5f || Math.abs(scrollPendingDy) >= 0.5f)) {
            applyScrollStepLocked(scrollPendingDx, scrollPendingDy, now);
            scrollPendingDx = 0f;
            scrollPendingDy = 0f;
            lastMoveInjectMs = now;
        }
    }

    private void applyScrollStepLocked(float deltaX, float deltaY, long now) {
        float nextX = scrollVirtualX + deltaX;
        float nextY = scrollVirtualY + deltaY;
        scrollTotalTravelPx += (float) Math.hypot(deltaX, deltaY);

        boolean hitEdge = (nextX < scrollSafeLeft || nextX > scrollSafeRight
                || nextY < scrollSafeTop || nextY > scrollSafeBottom);
        if (hitEdge) {
            float edgeX = clamp(nextX, scrollSafeLeft, scrollSafeRight);
            float edgeY = clamp(nextY, scrollSafeTop, scrollSafeBottom);
            float remX = nextX - edgeX;
            float remY = nextY - edgeY;

            injectTouchEvent(sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, edgeX, edgeY, 1.0f);
            injectTouchEvent(sessionDownTimeMs, now + 1L, MotionEvent.ACTION_UP, edgeX, edgeY, 0.0f);

            // Re-anchor cleanly inside the open hole for seamless infinite scrolling
            long newDown = SystemClock.uptimeMillis();
            if (newDown <= now + 1L) {
                newDown = now + 2L;
            }
            sessionDownTimeMs = newDown;
            scrollVirtualX = scrollAnchorX;
            scrollVirtualY = scrollAnchorY;
            injectTouchEvent(sessionDownTimeMs, newDown, MotionEvent.ACTION_DOWN, scrollAnchorX, scrollAnchorY, 1.0f);
            sessionReanchorCount++;

            if (remX != 0f || remY != 0f) {
                scrollVirtualX = clamp(scrollAnchorX + remX, scrollSafeLeft, scrollSafeRight);
                scrollVirtualY = clamp(scrollAnchorY + remY, scrollSafeTop, scrollSafeBottom);
                injectTouchEvent(sessionDownTimeMs, newDown + 1L, MotionEvent.ACTION_MOVE,
                        scrollVirtualX, scrollVirtualY, 1.0f);
            }
            sessionMoveCount++;
            return;
        }

        scrollVirtualX = nextX;
        scrollVirtualY = nextY;
        injectTouchEvent(sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, scrollVirtualX, scrollVirtualY, 1.0f);
        sessionMoveCount++;
    }

    private void cancelActiveEvdevSession(boolean notifyClient) {
        synchronized (evdevLock) {
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, notifyClient);
            }
        }
    }

    private void finishActiveSessionLocked(boolean cancelAction, boolean notifyClient) {
        int prevMode = sessionMode;
        sessionMode = SESSION_NONE;

        long now = SystemClock.uptimeMillis();
        int action = cancelAction ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;

        if (prevMode == SESSION_DRAG) {
            injectTouchEvent(sessionDownTimeMs, now, action, dragCursorX, dragCursorY, 0.0f);
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ED end action=%s moves=%d final=(%.1f,%.1f)",
                        cancelAction ? "CANCEL" : "UP", sessionMoveCount, dragCursorX, dragCursorY));
            }
            if (notifyClient) {
                sendClientLine(String.format(Locale.US, "E %.1f %.1f", dragCursorX, dragCursorY));
            }
        } else if (prevMode == SESSION_SCROLL) {
            injectTouchEvent(sessionDownTimeMs, now, action, scrollVirtualX, scrollVirtualY, 0.0f);
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ES end action=%s moves=%d reanchors=%d travel=%.1f",
                        cancelAction ? "CANCEL" : "UP", sessionMoveCount, sessionReanchorCount, scrollTotalTravelPx));
            }
            if (notifyClient) {
                sendClientLine("SE");
            }
        }
    }

    // ---- Standard single-pointer injection helpers ----

    private boolean injectHoverProbe() {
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

    private void injectTouchClick(float x, float y, long holdMs) {
        long downTime = SystemClock.uptimeMillis();
        injectTouchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 1.0f);
        if (holdMs > 0L) {
            SystemClock.sleep(holdMs);
        }
        long upTime = SystemClock.uptimeMillis();
        injectTouchEvent(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0.0f);
    }

    private void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs) {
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

    private boolean injectTouchEvent(long downTime, long eventTime, int action, float x, float y, float pressure) {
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
                // Hot inject path: optional display-id override is best-effort; avoid per-event spam.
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

    private static float parseFiniteFloat(String s) {
        float v = Float.parseFloat(s);
        if (!Float.isFinite(v)) {
            throw new IllegalArgumentException("Non-finite float value");
        }
        return v;
    }

    private static float parseCoord(String s) {
        float v = parseFiniteFloat(s);
        if (v < MIN_COORD_BOUND || v > MAX_COORD_BOUND) {
            throw new IllegalArgumentException("Coordinate out of bounds");
        }
        return v;
    }

    private static int parseDisplayDim(String s) {
        int v = Integer.parseInt(s);
        if (v < 1 || v > MAX_DISPLAY_DIM) {
            throw new IllegalArgumentException("Display dimension out of bounds");
        }
        return v;
    }

    private static int parseRotation(String s) {
        int v = Integer.parseInt(s);
        if (v < 0 || v > 3) {
            throw new IllegalArgumentException("Display rotation out of bounds");
        }
        return v;
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    public static String getAdbStartCommand() {
        return "adb shell 'pkill -f \"[M]ouseBridgeDaemon\" 2>/dev/null || true' && "
                + "adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d \"\\r\" | cut -d: -f2); "
                + "setsid app_process -Djava.class.path=\"$APK\" / "
                + "com.touchpadcursor.MouseBridgeDaemon "
                + "</dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &' && "
                + "sleep 1 && adb shell 'cat /data/local/tmp/touchpad-bridge.log'";
    }
}
