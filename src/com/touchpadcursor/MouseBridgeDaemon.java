package com.touchpadcursor;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Self-contained shell daemon launched via app_process (UID 2000, no root):
 *   adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
 *   adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); \
 *     setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon \
 *     </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &'
 *
 * Protocol V5 — Mutually Authenticated Kernel Evdev-Tracked Live Drag & Live Scroll Engine:
 * - Security hardening: generates a fresh 256-bit cryptographically random session token on
 *   startup (never logged) and delivers it exclusively to com.touchpadcursor/.BridgeAuthReceiver
 *   via an explicit DUMP-permission-protected broadcast.
 * - Mutual HMAC-SHA256 challenge-response on 127.0.0.1:41973 within {@link #AUTH_HANDSHAKE_TIMEOUT_MS}
 *   (300 ms) using bounded {@link BridgeAuthUtil#MAX_PROTOCOL_LINE_BYTES} (256-byte) line reads:
 *     1. Server -> Client: {@link #AUTH_CHALLENGE_PREFIX} + 32-hex serverNonce
 *     2. Client -> Server: {@link #AUTH2_CMD_PREFIX} + 32-hex clientNonce + " " + 64-hex clientHmac
 *     3. Server -> Client: {@link #AUTH2_OK_PREFIX} + 64-hex serverHmac (or {@link #AUTH_ERR_REPLY})
 * - The raw 256-bit token never crosses the TCP socket. Unauthenticated/rogue local apps are
 *   rejected immediately with {@link #AUTH_ERR_REPLY} and cannot displace an active session.
 * - Delegates evdev live drag/scroll state to {@link EvdevSessionController} (up to ~120 Hz /
 *   8 ms cap) and command parsing/bounds validation to {@link BridgeProtocol}.
 */
public final class MouseBridgeDaemon {

    /**
     * Injectable OS/input backend seam so MouseBridgeDaemon's TCP socket server, mutual HMAC-SHA256
     * handshake, bounded framing, slot caps, and command parser can run end-to-end on a plain JVM
     * without Android runtime stubs.
     */
    interface DaemonBackend {
        long uptimeMillis();
        boolean injectHoverProbe();
        void injectTouchClick(float x, float y, long holdMs);
        void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs);
        boolean injectTouchEvent(
                long downTime, long eventTime, int action, float x, float y, float pressure);
        void deliverAuthToken(String reason, String token);
    }

    /** Injectable client-socket setup seam so per-client setup exceptions can be tested deterministically. */
    interface ClientSocketConfigurer {
        void configure(Socket client) throws IOException;
    }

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

    static final int AUTH_HANDSHAKE_TIMEOUT_MS = 300;
    static final int MAX_PENDING_AUTH_HANDLERS = 6;
    /** Exponential backoff schedule for unforced auth-refresh token re-deliveries (10s -> 60s -> 300s). */
    static final long[] TOKEN_REDELIVERY_BACKOFF_MS = new long[]{10_000L, 60_000L, 300_000L};

    private static final int MAX_CONCURRENT_ASYNC_OPS = 2;
    private static final int MAX_CONSECUTIVE_ACCEPT_ERRORS = 10;
    private static final long ACCEPT_ERROR_BACKOFF_MS = 50L;

    private static final ClientSocketConfigurer DEFAULT_SOCKET_CONFIGURER =
            new ClientSocketConfigurer() {
                @Override
                public void configure(Socket client) throws IOException {
                    client.setTcpNoDelay(true);
                }
            };

    private final boolean verbose;
    private final int bindPort;
    private final String sessionAuthToken;
    private final DaemonBackend backend;
    private final long[] redeliveryBackoffMs;
    private final EvdevSessionController evdevSession;

    private final AtomicInteger pendingAuthHandlers = new AtomicInteger(0);
    private final AtomicInteger maxObservedPendingAuth = new AtomicInteger(0);
    private final AtomicInteger activeAsyncOps = new AtomicInteger(0);
    private final AtomicInteger clientSeq = new AtomicInteger(0);

    private final Object tokenDeliverLock = new Object();
    private long lastTokenDeliverMs = -1L;
    private int consecutiveAuthRefreshCount = 0;

    private volatile ServerSocket serverSocket = null;
    private volatile ClientSocketConfigurer clientSocketConfigurer = DEFAULT_SOCKET_CONFIGURER;

    // Bidirectional authenticated client socket output (protected by clientOutLock)
    private final Object clientOutLock = new Object();
    private Socket activeClientSocket = null;
    private BufferedWriter activeClientOut = null;

    private int evdevRecordSize = EvdevTouchTracker.RECORD_SIZE_64;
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
        AndroidInputBackend androidBackend = new AndroidInputBackend();
        if (!androidBackend.initInputManager()) {
            System.exit(1);
            return;
        }
        MouseBridgeDaemon daemon = new MouseBridgeDaemon(
                verboseMode, PORT, BridgeAuthUtil.generateToken(),
                androidBackend, TOKEN_REDELIVERY_BACKOFF_MS);
        daemon.runAndroidMain();
    }

    private MouseBridgeDaemon(
            boolean verbose,
            int bindPort,
            String sessionAuthToken,
            DaemonBackend backend,
            long[] redeliveryBackoffMs) {
        this.verbose = verbose;
        this.bindPort = bindPort;
        this.sessionAuthToken = sessionAuthToken;
        this.backend = backend;
        this.redeliveryBackoffMs = (redeliveryBackoffMs != null && redeliveryBackoffMs.length > 0)
                ? redeliveryBackoffMs
                : TOKEN_REDELIVERY_BACKOFF_MS;
        this.evdevSession = new EvdevSessionController(
                backend,
                new EvdevSessionController.LineSender() {
                    @Override
                    public void sendLine(String line) {
                        sendClientLine(line);
                    }
                },
                verbose);
    }

    /** Package-private factory for loopback integration tests on a plain JVM (bindPort=0 for ephemeral). */
    static MouseBridgeDaemon createForTest(
            int bindPort,
            String sessionAuthToken,
            DaemonBackend backend,
            boolean evdevReady,
            EvdevTouchTracker.DeviceSpec evdevSpec) {
        return createForTest(bindPort, sessionAuthToken, backend, evdevReady, evdevSpec,
                TOKEN_REDELIVERY_BACKOFF_MS);
    }

    static MouseBridgeDaemon createForTest(
            int bindPort,
            String sessionAuthToken,
            DaemonBackend backend,
            boolean evdevReady,
            EvdevTouchTracker.DeviceSpec evdevSpec,
            long[] redeliveryBackoffMs) {
        MouseBridgeDaemon d = new MouseBridgeDaemon(
                false, bindPort, sessionAuthToken, backend, redeliveryBackoffMs);
        if (evdevReady && evdevSpec != null) {
            d.evdevSession.attachEvdevDevice(evdevSpec, new EvdevTouchTracker(evdevSpec));
        }
        return d;
    }

    void setClientSocketConfigurerForTest(ClientSocketConfigurer configurer) {
        this.clientSocketConfigurer = configurer != null ? configurer : DEFAULT_SOCKET_CONFIGURER;
    }

    /** Binds the loopback socket synchronously and starts the accept loop on a daemon thread. */
    int startServerAsync() throws IOException {
        InetAddress loopback = InetAddress.getByName(BIND_HOST);
        final ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(loopback, bindPort), 16);
        serverSocket = server;
        int boundPort = server.getLocalPort();

        Thread acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runAcceptLoop(server);
            }
        }, "BridgeAccept-" + boundPort);
        acceptThread.setDaemon(true);
        acceptThread.start();
        return boundPort;
    }

    void stopServer() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (Throwable ignored) {
                // Cleanup path: server socket may already be closed.
            }
        }
        Socket active;
        synchronized (clientOutLock) {
            active = activeClientSocket;
            activeClientSocket = null;
            activeClientOut = null;
        }
        closeSocketQuietly(active);
    }

    int getPendingAuthCountForTest() {
        return pendingAuthHandlers.get();
    }

    int getMaxObservedPendingAuthForTest() {
        return maxObservedPendingAuth.get();
    }

    boolean hasActiveClientForTest() {
        synchronized (clientOutLock) {
            return activeClientSocket != null && !activeClientSocket.isClosed();
        }
    }

    boolean isRunningForTest() {
        return running;
    }

    private void runAndroidMain() {
        try {
            boolean probeOk = backend.injectHoverProbe();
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
            server.bind(new InetSocketAddress(loopback, bindPort), 8);
            serverSocket = server;
            System.out.println("MouseBridgeDaemon V5 listening on " + BIND_HOST + ":" + bindPort
                    + " (mutual HMAC-SHA256 auth active)");

            // Deliver fresh 256-bit token exclusively to com.touchpadcursor/.BridgeAuthReceiver
            // right after binding the socket so reconnects succeed immediately.
            deliverAuthTokenAsync("startup", true);

            runAcceptLoop(server);
        } catch (Throwable t) {
            if (running) {
                System.err.println("MouseBridgeDaemon server error: " + t);
            }
        } finally {
            serverSocket = null;
            if (server != null) {
                try {
                    server.close();
                } catch (Throwable ignored) {
                    // Cleanup path: server socket closing on exit.
                }
            }
        }
    }

    private void runAcceptLoop(ServerSocket server) {
        int consecutiveAcceptErrors = 0;
        try {
            while (running && !server.isClosed()) {
                final Socket client;
                try {
                    client = server.accept();
                    consecutiveAcceptErrors = 0;
                } catch (Throwable acceptErr) {
                    if (!running || server.isClosed()) {
                        break;
                    }
                    consecutiveAcceptErrors++;
                    System.err.println("MouseBridgeDaemon transient accept error (#"
                            + consecutiveAcceptErrors + "): " + acceptErr);
                    if (consecutiveAcceptErrors >= MAX_CONSECUTIVE_ACCEPT_ERRORS) {
                        break;
                    }
                    try {
                        Thread.sleep(ACCEPT_ERROR_BACKOFF_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }

                // Atomic slot reservation prevents TOCTOU overshoot under concurrent connects.
                int reserved = pendingAuthHandlers.incrementAndGet();
                if (reserved > MAX_PENDING_AUTH_HANDLERS) {
                    pendingAuthHandlers.decrementAndGet();
                    closeSocketQuietly(client);
                    continue;
                }
                recordMaxPendingAuth(reserved);

                // Isolate per-client setup errors (e.g. client RST before setTcpNoDelay) so a
                // single abrupt peer can never kill the daemon's accept loop or leak a slot.
                boolean handedOff = false;
                try {
                    clientSocketConfigurer.configure(client);
                    Thread handler = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            handleClient(client);
                        }
                    }, "BridgeClient-" + clientSeq.incrementAndGet());
                    handler.setDaemon(true);
                    handler.start();
                    handedOff = true;
                } catch (Throwable perClientErr) {
                    if (verbose) {
                        System.err.println("Client setup failed before handshake: "
                                + perClientErr.getClass().getSimpleName());
                    }
                } finally {
                    if (!handedOff) {
                        pendingAuthHandlers.decrementAndGet();
                        closeSocketQuietly(client);
                    }
                }
            }
        } finally {
            try {
                server.close();
            } catch (Throwable ignored) {
                // Cleanup path: server socket closing on accept loop exit.
            }
        }
    }

    private void recordMaxPendingAuth(int value) {
        while (true) {
            int cur = maxObservedPendingAuth.get();
            if (value <= cur) {
                return;
            }
            if (maxObservedPendingAuth.compareAndSet(cur, value)) {
                return;
            }
        }
    }

    private static void closeSocketQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
                // Cleanup path: socket may already be closed or reset by peer.
            }
        }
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
                evdevSession.attachEvdevDevice(spec, new EvdevTouchTracker(spec));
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
                        // Cleanup path: getevent process already exited.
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
                    evdevSession.processRawRecord(buf, offset, recSize);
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
            evdevSession.detachEvdevAndCancel();
        }
    }

    private void deliverAuthTokenAsync(final String reason, boolean force) {
        synchronized (tokenDeliverLock) {
            if (!force && hasActiveClientForTest()) {
                // An authenticated Touchpad Cursor client is already active and clearly holds the
                // session token. Suppress unauthenticated auth-refresh broadcasts to prevent churn.
                return;
            }
            long now = backend.uptimeMillis();
            if (!force) {
                if (lastTokenDeliverMs >= 0L) {
                    int step = Math.min(consecutiveAuthRefreshCount, redeliveryBackoffMs.length - 1);
                    long requiredInterval = redeliveryBackoffMs[step];
                    if ((now - lastTokenDeliverMs) < requiredInterval) {
                        return;
                    }
                    consecutiveAuthRefreshCount++;
                } else {
                    consecutiveAuthRefreshCount = 0;
                }
            } else {
                consecutiveAuthRefreshCount = 0;
            }
            lastTokenDeliverMs = now;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                backend.deliverAuthToken(reason, sessionAuthToken);
            }
        }, "BridgeTokenDeliver");
        t.setDaemon(true);
        t.start();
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
            synchronized (tokenDeliverLock) {
                synchronized (clientOutLock) {
                    previousSocket = activeClientSocket;
                    activeClientSocket = s;
                    activeClientOut = out;
                }
                consecutiveAuthRefreshCount = 0;
                lastTokenDeliverMs = -1L;
            }
            if (previousSocket != null && previousSocket != s) {
                evdevSession.cancelActiveSession(false);
                closeSocketQuietly(previousSocket);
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
            if (verbose) {
                System.err.println("BridgeClient handler ended: " + t.getClass().getSimpleName());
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
                    evdevSession.cancelActiveSession(false);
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
            } catch (Throwable t) {
                if (verbose) {
                    System.err.println("sendClientLine write failed: " + t.getClass().getSimpleName());
                }
            }
        }
    }

    private String processCommand(String line) {
        String[] parts = line.split(" ");
        String cmd = parts[0];

        try {
            if ("PING".equals(cmd)) {
                boolean ok = backend.injectHoverProbe();
                if (!ok) {
                    return "ERR_INJECT";
                }
                EvdevTouchTracker.DeviceSpec spec = evdevSession.getEvdevSpec();
                if (evdevSession.isEvdevReady() && spec != null) {
                    return PROTOCOL_V5_EVDEV_PREFIX + " " + spec.path
                            + " " + spec.spanX() + "x" + spec.spanY();
                }
                return PROTOCOL_V5_BRIDGE_ONLY;
            }
            if ("QUIT".equals(cmd)) {
                running = false;
                ServerSocket ss = serverSocket;
                if (ss != null) {
                    try {
                        ss.close();
                    } catch (Throwable ignored) {
                        // Cleanup path: unblocking accept() during graceful QUIT.
                    }
                }
                return "BYE";
            }
            // Instant click when 0 fingers are down: C <x> <y>
            if ("C".equals(cmd) && parts.length >= 3) {
                evdevSession.cancelActiveSession(false);
                backend.injectTouchClick(
                        BridgeProtocol.parseCoord(parts[1]),
                        BridgeProtocol.parseCoord(parts[2]),
                        12L);
                return null;
            }
            // Context-menu long-press when 0 fingers are down: R <x> <y>
            if ("R".equals(cmd) && parts.length >= 3) {
                evdevSession.cancelActiveSession(false);
                final float x = BridgeProtocol.parseCoord(parts[1]);
                final float y = BridgeProtocol.parseCoord(parts[2]);
                if (activeAsyncOps.incrementAndGet() > MAX_CONCURRENT_ASYNC_OPS) {
                    activeAsyncOps.decrementAndGet();
                    return null;
                }
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            backend.injectTouchClick(x, y, 600L);
                        } catch (Throwable err) {
                            System.err.println("BridgeRightClick error: " + err.getClass().getSimpleName());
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
                evdevSession.cancelActiveSession(false);
                final BridgeProtocol.SwipeArgs sw = BridgeProtocol.parseSwipeArgs(parts);
                if (activeAsyncOps.incrementAndGet() > MAX_CONCURRENT_ASYNC_OPS) {
                    activeAsyncOps.decrementAndGet();
                    return null;
                }
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            backend.injectSmoothSwipe(sw.startX, sw.startY, sw.endX, sw.endY, sw.durationMs);
                        } catch (Throwable err) {
                            System.err.println("BridgeSwipe error: " + err.getClass().getSimpleName());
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
                evdevSession.startDrag(BridgeProtocol.parseDragStartArgs(parts));
                return null;
            }
            // Start Evdev-Tracked Live 2-Finger Scroll:
            // ES <anchorX> <anchorY> <screenW> <screenH> <rotation> <scrollSpeed>
            //    <invert:0|1> <axis:0=V|1=H> <safeInsetPx> <initDx> <initDy>
            if ("ES".equals(cmd) && parts.length >= 12) {
                evdevSession.startScroll(BridgeProtocol.parseScrollStartArgs(parts));
                return null;
            }
            // Cancel any active evdev session: EC
            if ("EC".equals(cmd)) {
                evdevSession.cancelActiveSession(false);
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

    public static String getAdbStartCommand() {
        return "adb shell 'pkill -f \"[M]ouseBridgeDaemon\" 2>/dev/null || true' && "
                + "adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d \"\\r\" | cut -d: -f2); "
                + "setsid app_process -Djava.class.path=\"$APK\" / "
                + "com.touchpadcursor.MouseBridgeDaemon "
                + "</dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &' && "
                + "sleep 1 && adb shell 'cat /data/local/tmp/touchpad-bridge.log'";
    }
}
