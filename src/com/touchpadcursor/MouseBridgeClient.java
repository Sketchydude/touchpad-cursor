package com.touchpadcursor;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bidirectional non-blocking loopback client connecting TouchpadAccessibilityService to
 * MouseBridgeDaemon V5 on 127.0.0.1:41973 with mutual HMAC-SHA256 challenge-response auth.
 *
 * Handshake:
 *   Server -> Client: CHAL <32-hex-server-nonce>
 *   Client -> Server: AUTH2 <32-hex-client-nonce> <64-hex-client-hmac>
 *   Server -> Client: OK AUTH2 <64-hex-server-hmac>
 *   Client verifies server HMAC in constant time before sending PING or trusting any events.
 *
 * Outbound commands:
 *   PING                         - probes INJECT_EVENTS + kernel evdev availability
 *   C <x> <y>                    - instant touch click
 *   R <x> <y>                    - 600 ms right-click long-press
 *   SW <sx> <sy> <ex> <ey> <dur> - smooth fallback swipe (when evdev unavailable)
 *   ED <cx> <cy> <w> <h> <rot> <sens> - start kernel evdev-tracked live drag
 *   ES <ax> <ay> <w> <h> <rot> <spd> <inv> <axis> <inset> <idx> <idy> - start evdev live scroll
 *   EC                           - cancel active evdev drag/scroll session
 *
 * Inbound async events from daemon:
 *   P <x> <y> - live cursor position update during evdev drag (moves 4-way cross in real time)
 *   E <x> <y> - evdev drag finished at (x, y) (restores arrow cursor)
 *   SE        - evdev scroll finished
 */
public final class MouseBridgeClient {

    public enum Status {
        DISCONNECTED,
        CONNECTED,
        CONNECTED_NO_EVDEV,
        OUTDATED_DAEMON,
        AUTH_FAILED,
        SECURITY_BLOCKED
    }

    public interface TokenProvider {
        String getAuthToken();
    }

    public interface BridgeCallback {
        void onBridgeStatusChanged(Status status, String detail);
        void onRemoteCursorMoved(float x, float y);
        void onRemoteDragEnded(float x, float y);
        void onRemoteScrollEnded();
    }

    /** Callback delivery seam (main-looper Handler in production, inline in pure-JVM tests). */
    interface CallbackDispatcher {
        void dispatch(Runnable runnable);
    }

    /** Package-private lifecycle hook for deterministic reconnect-race tests. */
    interface GenerationCleanupHookForTest {
        void beforeCleanup(long generation, boolean isReader);
        default void onConnected(long generation) {
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 350;
    private static final int AUTH_READ_TIMEOUT_MS = 400;
    private static final int READ_TIMEOUT_MS = 1000;

    private final BridgeCallback callback;
    private final TokenProvider tokenProvider;
    private final String host;
    private final int port;
    private final CallbackDispatcher dispatcher;

    private final AtomicLong connectionSeq = new AtomicLong(0L);
    private final Object stateLock = new Object();

    private final AtomicInteger clickCount = new AtomicInteger(0);
    private final AtomicInteger dragCount = new AtomicInteger(0);
    private final AtomicInteger scrollCount = new AtomicInteger(0);

    private volatile Status status = Status.DISCONNECTED;
    private volatile String statusDetail = "";
    private volatile boolean stopped = false;
    private volatile LinkedBlockingQueue<String> activeQueue;
    private volatile GenerationCleanupHookForTest cleanupHookForTest;

    private Thread workerThread;
    private Socket activeSocket;

    public MouseBridgeClient(BridgeCallback callback, TokenProvider tokenProvider) {
        this(callback, tokenProvider, MouseBridgeDaemon.BIND_HOST, MouseBridgeDaemon.PORT,
                createMainLooperDispatcher());
    }

    /** Package-private constructor for pure-JVM loopback tests without Android Looper/Handler. */
    MouseBridgeClient(
            BridgeCallback callback,
            TokenProvider tokenProvider,
            String host,
            int port,
            CallbackDispatcher dispatcher) {
        this.callback = callback;
        this.tokenProvider = tokenProvider;
        this.host = host;
        this.port = port;
        this.dispatcher = dispatcher != null ? dispatcher : new CallbackDispatcher() {
            @Override
            public void dispatch(Runnable runnable) {
                runnable.run();
            }
        };
    }

    private static CallbackDispatcher createMainLooperDispatcher() {
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        return new CallbackDispatcher() {
            @Override
            public void dispatch(Runnable runnable) {
                mainHandler.post(runnable);
            }
        };
    }

    void setCleanupHookForTest(GenerationCleanupHookForTest hook) {
        this.cleanupHookForTest = hook;
    }

    long getCurrentGenerationForTest() {
        return connectionSeq.get();
    }

    public Status getStatus() {
        return status;
    }

    public String getStatusDetail() {
        return statusDetail;
    }

    /** True when V5 daemon is connected WITH kernel evdev live drag + scroll support. */
    public boolean isEvdevConnected() {
        return status == Status.CONNECTED;
    }

    /** True when V5 daemon is connected (with or without evdev) for fast clicks & swipes. */
    public boolean isBridgeConnected() {
        return status == Status.CONNECTED || status == Status.CONNECTED_NO_EVDEV;
    }

    public int getClickCount() {
        return clickCount.get();
    }

    public int getDragCount() {
        return dragCount.get();
    }

    public int getScrollCount() {
        return scrollCount.get();
    }

    public void startOrReconnect() {
        Socket previousSocket;
        Thread previousWorker;
        long generation;
        LinkedBlockingQueue<String> nextQueue = new LinkedBlockingQueue<>(64);
        Thread nextWorker;

        synchronized (stateLock) {
            stopped = false;
            generation = connectionSeq.incrementAndGet();
            previousSocket = activeSocket;
            activeSocket = null;
            previousWorker = workerThread;
            activeQueue = nextQueue;
            nextWorker = new Thread(
                    new WorkerRunnable(generation, nextQueue),
                    "MouseBridgeClient-" + generation);
            nextWorker.setDaemon(true);
            workerThread = nextWorker;
        }

        closeSocketQuietly(previousSocket);
        if (previousWorker != null && previousWorker.isAlive()) {
            previousWorker.interrupt();
        }
        nextWorker.start();
    }

    public void shutdown() {
        Socket previousSocket;
        Thread previousWorker;
        long shutdownGen;

        synchronized (stateLock) {
            stopped = true;
            shutdownGen = connectionSeq.incrementAndGet();
            activeQueue = null;
            previousSocket = activeSocket;
            activeSocket = null;
            previousWorker = workerThread;
            workerThread = null;
        }

        closeSocketQuietly(previousSocket);
        if (previousWorker != null) {
            previousWorker.interrupt();
        }
        updateStatus(shutdownGen, Status.DISCONNECTED, "");
    }

    public void sendClick(float x, float y) {
        clickCount.incrementAndGet();
        enqueue(String.format(Locale.US, "C %.1f %.1f", x, y));
    }

    public void sendRightClick(float x, float y) {
        clickCount.incrementAndGet();
        enqueue(String.format(Locale.US, "R %.1f %.1f", x, y));
    }

    public void sendSwipe(float sx, float sy, float ex, float ey, long durationMs) {
        scrollCount.incrementAndGet();
        enqueue(String.format(Locale.US, "SW %.1f %.1f %.1f %.1f %d", sx, sy, ex, ey, durationMs));
    }

    public void sendEvdevDragStart(
            float cursorX,
            float cursorY,
            int screenW,
            int screenH,
            int rotation,
            float sensitivity) {
        dragCount.incrementAndGet();
        enqueue(String.format(
                Locale.US, "ED %.1f %.1f %d %d %d %.3f",
                cursorX, cursorY, screenW, screenH, rotation, sensitivity));
    }

    public void sendEvdevScrollStart(
            float anchorX,
            float anchorY,
            int screenW,
            int screenH,
            int rotation,
            float scrollSpeed,
            boolean invert,
            boolean horizontal,
            float safeInsetPx,
            float initDx,
            float initDy) {
        scrollCount.incrementAndGet();
        enqueue(String.format(
                Locale.US, "ES %.1f %.1f %d %d %d %.3f %d %d %.1f %.1f %.1f",
                anchorX, anchorY, screenW, screenH, rotation, scrollSpeed,
                invert ? 1 : 0, horizontal ? 1 : 0, safeInsetPx, initDx, initDy));
    }

    public void sendEvdevCancel() {
        enqueue("EC");
    }

    private void enqueue(String cmd) {
        if (!isBridgeConnected()) {
            return;
        }
        LinkedBlockingQueue<String> q = activeQueue;
        if (q != null) {
            q.offer(cmd);
        }
    }

    private boolean isCurrentGeneration(long generation) {
        return connectionSeq.get() == generation;
    }

    private boolean attachSocketIfCurrent(long generation, Socket candidate) {
        synchronized (stateLock) {
            if (stopped || connectionSeq.get() != generation) {
                return false;
            }
            activeSocket = candidate;
            return true;
        }
    }

    private void closeOwnedSocket(Socket ownedSocket) {
        if (ownedSocket == null) {
            return;
        }
        synchronized (stateLock) {
            if (activeSocket == ownedSocket) {
                activeSocket = null;
            }
        }
        closeSocketQuietly(ownedSocket);
    }

    private void updateStatus(final long generation, final Status next, final String detail) {
        final String safeDetail = detail != null ? detail : "";
        boolean changed;
        synchronized (stateLock) {
            if (connectionSeq.get() != generation) {
                return;
            }
            changed = (this.status != next || !safeDetail.equals(this.statusDetail));
            if (changed) {
                this.status = next;
                this.statusDetail = safeDetail;
            }
        }
        if (next == Status.CONNECTED) {
            GenerationCleanupHookForTest hook = cleanupHookForTest;
            if (hook != null) {
                hook.onConnected(generation);
            }
        }
        if (!changed) {
            return;
        }
        Diag.log("BridgeClient", "status=" + next.name()
                + (safeDetail.isEmpty() ? "" : " (" + safeDetail + ")"));
        if (callback != null) {
            dispatcher.dispatch(new Runnable() {
                @Override
                public void run() {
                    if (connectionSeq.get() == generation) {
                        callback.onBridgeStatusChanged(next, safeDetail);
                    }
                }
            });
        }
    }

    private void handleIncomingLine(final long generation, String line) {
        if (line == null || line.isEmpty() || callback == null || !isCurrentGeneration(generation)) {
            return;
        }
        if ("SE".equals(line)) {
            dispatcher.dispatch(new Runnable() {
                @Override
                public void run() {
                    if (isCurrentGeneration(generation)) {
                        callback.onRemoteScrollEnded();
                    }
                }
            });
            return;
        }
        if (line.startsWith("P ")) {
            String[] parts = line.split(" ");
            if (parts.length >= 3) {
                try {
                    final float x = Float.parseFloat(parts[1]);
                    final float y = Float.parseFloat(parts[2]);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) {
                        return;
                    }
                    dispatcher.dispatch(new Runnable() {
                        @Override
                        public void run() {
                            if (isCurrentGeneration(generation)) {
                                callback.onRemoteCursorMoved(x, y);
                            }
                        }
                    });
                } catch (Throwable t) {
                    Diag.verbose("BridgeClient", "malformed P event: " + t.getClass().getSimpleName());
                }
            }
            return;
        }
        if (line.startsWith("E ")) {
            String[] parts = line.split(" ");
            if (parts.length >= 3) {
                try {
                    final float x = Float.parseFloat(parts[1]);
                    final float y = Float.parseFloat(parts[2]);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) {
                        return;
                    }
                    dispatcher.dispatch(new Runnable() {
                        @Override
                        public void run() {
                            if (isCurrentGeneration(generation)) {
                                callback.onRemoteDragEnded(x, y);
                            }
                        }
                    });
                } catch (Throwable t) {
                    Diag.verbose("BridgeClient", "malformed E event: " + t.getClass().getSimpleName());
                }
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

    private final class WorkerRunnable implements Runnable {
        private final long generation;
        private final LinkedBlockingQueue<String> cmdQueue;

        WorkerRunnable(long generation, LinkedBlockingQueue<String> cmdQueue) {
            this.generation = generation;
            this.cmdQueue = cmdQueue;
        }

        @Override
        public void run() {
            Socket ownedSocket = null;
            Thread readerThread = null;
            try {
                if (stopped || !isCurrentGeneration(generation)) {
                    return;
                }
                ownedSocket = new Socket();
                if (!attachSocketIfCurrent(generation, ownedSocket)) {
                    closeSocketQuietly(ownedSocket);
                    ownedSocket = null;
                    return;
                }
                ownedSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                if (stopped || !isCurrentGeneration(generation)) {
                    return;
                }
                ownedSocket.setTcpNoDelay(true);
                ownedSocket.setSoTimeout(READ_TIMEOUT_MS);

                BufferedWriter out = new BufferedWriter(
                        new OutputStreamWriter(ownedSocket.getOutputStream(), StandardCharsets.UTF_8));
                final BufferedInputStream in = new BufferedInputStream(ownedSocket.getInputStream(), 512);

                // Step 1: Protocol V5 mutual HMAC-SHA256 challenge-response handshake
                // 1a. Wait for server challenge: "CHAL <32-hex-server-nonce>"
                ownedSocket.setSoTimeout(AUTH_READ_TIMEOUT_MS);
                String challengeLine;
                try {
                    challengeLine = BridgeAuthUtil.readBoundedLine(
                            in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                } catch (SocketTimeoutException timeout) {
                    if (stopped || !isCurrentGeneration(generation)) {
                        return;
                    }
                    // Older V1-V4 or early V5.0 daemons do not emit CHAL first; probe with PING.
                    ownedSocket.setSoTimeout(READ_TIMEOUT_MS);
                    out.write("PING\n");
                    out.flush();
                    String legacyResp = BridgeAuthUtil.readBoundedLine(
                            in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    if (isLegacyDaemonReply(legacyResp)
                            || MouseBridgeDaemon.AUTH_ERR_REPLY.equals(legacyResp)) {
                        updateStatus(generation, Status.OUTDATED_DAEMON, legacyResp);
                    } else {
                        updateStatus(generation, Status.DISCONNECTED, "");
                    }
                    return;
                }

                if (stopped || !isCurrentGeneration(generation)) {
                    return;
                }
                if (challengeLine == null) {
                    updateStatus(generation, Status.DISCONNECTED, "");
                    return;
                }
                challengeLine = challengeLine.trim();
                if (!challengeLine.startsWith(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX)) {
                    if (isLegacyDaemonReply(challengeLine)) {
                        updateStatus(generation, Status.OUTDATED_DAEMON, challengeLine);
                    } else {
                        updateStatus(generation, Status.DISCONNECTED, "");
                    }
                    return;
                }

                String serverNonce = challengeLine.substring(
                        MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX.length()).trim();
                if (!BridgeAuthUtil.isValidNonceFormat(serverNonce)) {
                    updateStatus(generation, Status.AUTH_FAILED, "bad-challenge");
                    return;
                }

                // 1b. Compute client proof (raw token NEVER leaves this device process over TCP)
                String token = tokenProvider != null ? tokenProvider.getAuthToken() : "";
                String clientNonce = BridgeAuthUtil.generateNonce();
                String clientProof = BridgeAuthUtil.computeClientProof(token, serverNonce, clientNonce);
                String wireProof = clientProof != null ? clientProof : "-";

                out.write(MouseBridgeDaemon.AUTH2_CMD_PREFIX);
                out.write(clientNonce);
                out.write(' ');
                out.write(wireProof);
                out.write('\n');
                out.flush();

                // 1c. Verify server proof in constant time (blocks rogue servers on port 41973)
                String authResp = BridgeAuthUtil.readBoundedLine(
                        in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                if (stopped || !isCurrentGeneration(generation)) {
                    return;
                }
                if (MouseBridgeDaemon.AUTH_ERR_REPLY.equals(authResp)) {
                    // Daemon rejected proof and may re-broadcast the token with backoff to
                    // BridgeAuthReceiver, which will trigger reconnect on arrival.
                    updateStatus(generation, Status.AUTH_FAILED, "auth");
                    return;
                }
                if (authResp == null || !authResp.startsWith(MouseBridgeDaemon.AUTH2_OK_PREFIX)) {
                    if (isLegacyDaemonReply(authResp)) {
                        updateStatus(generation, Status.OUTDATED_DAEMON, authResp);
                    } else {
                        updateStatus(generation, Status.DISCONNECTED, "");
                    }
                    return;
                }

                String serverMac = authResp.substring(MouseBridgeDaemon.AUTH2_OK_PREFIX.length()).trim();
                if (!BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, serverMac)) {
                    updateStatus(generation, Status.AUTH_FAILED, "server-verify-failed");
                    return;
                }

                // Step 2: Mutually authenticated INJECT_EVENTS + evdev probe
                ownedSocket.setSoTimeout(READ_TIMEOUT_MS);
                out.write("PING\n");
                out.flush();
                String resp = BridgeAuthUtil.readBoundedLine(
                        in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                if (stopped || !isCurrentGeneration(generation)) {
                    return;
                }
                if ("ERR_SECURITY".equals(resp)) {
                    updateStatus(generation, Status.SECURITY_BLOCKED, "");
                    return;
                }
                if (isLegacyDaemonReply(resp)) {
                    updateStatus(generation, Status.OUTDATED_DAEMON, resp);
                    return;
                }
                if (resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX)) {
                    String detail = resp.length() > MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX.length()
                            ? resp.substring(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX.length()).trim()
                            : "evdev";
                    ownedSocket.setSoTimeout(0);
                    updateStatus(generation, Status.CONNECTED, detail);
                } else if (MouseBridgeDaemon.PROTOCOL_V5_BRIDGE_ONLY.equals(resp)) {
                    ownedSocket.setSoTimeout(0);
                    updateStatus(generation, Status.CONNECTED_NO_EVDEV, "no-evdev");
                } else {
                    updateStatus(generation, Status.DISCONNECTED, "");
                    return;
                }

                // Async reader thread receives P <x> <y>, E <x> <y>, SE events from daemon
                final Thread writerRef = Thread.currentThread();
                final Socket readerSocket = ownedSocket;
                readerThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String line;
                            while (!stopped && isCurrentGeneration(generation)
                                    && (line = BridgeAuthUtil.readBoundedLine(
                                    in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES)) != null) {
                                handleIncomingLine(generation, line.trim());
                            }
                        } catch (Throwable t) {
                            if (!stopped && isCurrentGeneration(generation)) {
                                Diag.error("BridgeClient", "reader stream closed", t);
                            }
                        } finally {
                            GenerationCleanupHookForTest hook = cleanupHookForTest;
                            if (hook != null) {
                                hook.beforeCleanup(generation, true);
                            }
                            closeOwnedSocket(readerSocket);
                            if (!stopped && isCurrentGeneration(generation)) {
                                writerRef.interrupt();
                            }
                        }
                    }
                }, "MouseBridgeReader-" + generation);
                readerThread.setDaemon(true);
                readerThread.start();

                while (!stopped && isCurrentGeneration(generation)
                        && !Thread.currentThread().isInterrupted()) {
                    String cmd = cmdQueue.take();
                    if (stopped || !isCurrentGeneration(generation)) {
                        break;
                    }
                    out.write(cmd);
                    out.write('\n');
                    out.flush();
                }
            } catch (Throwable t) {
                if (!stopped && isCurrentGeneration(generation)) {
                    Diag.error("BridgeClient", "worker connection error", t);
                    if (status != Status.SECURITY_BLOCKED
                            && status != Status.OUTDATED_DAEMON
                            && status != Status.AUTH_FAILED) {
                        updateStatus(generation, Status.DISCONNECTED, "");
                    }
                }
            } finally {
                GenerationCleanupHookForTest hook = cleanupHookForTest;
                if (hook != null) {
                    hook.beforeCleanup(generation, false);
                }
                closeOwnedSocket(ownedSocket);
                if (readerThread != null) {
                    readerThread.interrupt();
                }
                if (!stopped && isCurrentGeneration(generation) && isBridgeConnected()) {
                    updateStatus(generation, Status.DISCONNECTED, "");
                }
            }
        }
    }

    private static boolean isLegacyDaemonReply(String resp) {
        if (resp == null) {
            return false;
        }
        return "OK".equals(resp)
                || "OK V3".equals(resp)
                || resp.startsWith("OK V4");
    }
}
