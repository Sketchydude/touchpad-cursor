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
 *   P <x> <y> - live cursor position update during evdev drag (moves 4-way cross at 120 FPS)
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

    private static final int CONNECT_TIMEOUT_MS = 350;
    private static final int AUTH_READ_TIMEOUT_MS = 400;
    private static final int READ_TIMEOUT_MS = 1000;

    private final BridgeCallback callback;
    private final TokenProvider tokenProvider;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(64);

    private final AtomicInteger clickCount = new AtomicInteger(0);
    private final AtomicInteger dragCount = new AtomicInteger(0);
    private final AtomicInteger scrollCount = new AtomicInteger(0);

    private volatile Status status = Status.DISCONNECTED;
    private volatile String statusDetail = "";
    private volatile boolean stopped = false;
    private volatile boolean cursorPostErrLogged = false;

    private Thread workerThread;
    private volatile Socket socket;

    public MouseBridgeClient(BridgeCallback callback, TokenProvider tokenProvider) {
        this.callback = callback;
        this.tokenProvider = tokenProvider;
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

    public synchronized void startOrReconnect() {
        stopped = false;
        closeSocketQuietly();
        if (workerThread != null && workerThread.isAlive()) {
            workerThread.interrupt();
        }
        queue.clear();
        workerThread = new Thread(new WorkerRunnable(), "MouseBridgeClient");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public synchronized void shutdown() {
        stopped = true;
        queue.clear();
        closeSocketQuietly();
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        updateStatus(Status.DISCONNECTED, "");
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
        queue.offer(cmd);
    }

    private void updateStatus(final Status next, final String detail) {
        final String safeDetail = detail != null ? detail : "";
        if (this.status == next && safeDetail.equals(this.statusDetail)) {
            return;
        }
        this.status = next;
        this.statusDetail = safeDetail;
        Diag.info("BridgeClient", "status=" + next.name());
        if (callback != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onBridgeStatusChanged(next, safeDetail);
                }
            });
        }
    }

    private void handleIncomingLine(String line) {
        if (line == null || line.isEmpty() || callback == null) {
            return;
        }
        if ("SE".equals(line)) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    callback.onRemoteScrollEnded();
                }
            });
            return;
        }
        if (line.startsWith("P ")) {
            String[] parts = line.split(" ");
            if (parts.length >= 3) {
                float px = Float.NaN;
                float py = Float.NaN;
                try {
                    final float x = Float.parseFloat(parts[1]);
                    final float y = Float.parseFloat(parts[2]);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) {
                        return;
                    }
                    px = x;
                    py = y;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onRemoteCursorMoved(x, y);
                        }
                    });
                    cursorPostErrLogged = false;
                } catch (Throwable t) {
                    if (!stopped && !cursorPostErrLogged) {
                        cursorPostErrLogged = true;
                        String msg = (Diag.isVerbose() && Float.isFinite(px) && Float.isFinite(py))
                                ? "handle P failed x=" + px + " y=" + py
                                : "handle P failed";
                        Diag.log("BridgeClient", msg, t);
                    }
                }
            }
            return;
        }
        if (line.startsWith("E ")) {
            String[] parts = line.split(" ");
            if (parts.length >= 3) {
                float ex = Float.NaN;
                float ey = Float.NaN;
                try {
                    final float x = Float.parseFloat(parts[1]);
                    final float y = Float.parseFloat(parts[2]);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) {
                        return;
                    }
                    ex = x;
                    ey = y;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onRemoteDragEnded(x, y);
                        }
                    });
                } catch (Throwable t) {
                    if (!stopped) {
                        String msg = (Diag.isVerbose() && Float.isFinite(ex) && Float.isFinite(ey))
                                ? "handle E failed x=" + ex + " y=" + ey
                                : "handle E failed";
                        Diag.log("BridgeClient", msg, t);
                    }
                }
            }
        }
    }

    private void closeSocketQuietly() {
        Socket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
                // Safe cleanup: socket may already be closed or reset by the daemon.
            }
        }
    }

    private final class WorkerRunnable implements Runnable {
        @Override
        public void run() {
            Socket s = null;
            Thread readerThread = null;
            try {
                s = new Socket();
                s.connect(new InetSocketAddress(MouseBridgeDaemon.BIND_HOST, MouseBridgeDaemon.PORT),
                        CONNECT_TIMEOUT_MS);
                s.setTcpNoDelay(true);
                s.setSoTimeout(READ_TIMEOUT_MS);
                socket = s;

                BufferedWriter out = new BufferedWriter(
                        new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                final BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 512);

                // Step 1: Protocol V5 mutual HMAC-SHA256 challenge-response handshake
                // 1a. Wait for server challenge: "CHAL <32-hex-server-nonce>"
                s.setSoTimeout(AUTH_READ_TIMEOUT_MS);
                String challengeLine;
                try {
                    challengeLine = BridgeAuthUtil.readBoundedLine(
                            in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                } catch (SocketTimeoutException timeout) {
                    // Older V1-V4 or early V5.0 daemons do not emit CHAL first; probe with PING.
                    s.setSoTimeout(READ_TIMEOUT_MS);
                    out.write("PING\n");
                    out.flush();
                    String legacyResp = BridgeAuthUtil.readBoundedLine(
                            in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    if (isLegacyDaemonReply(legacyResp)
                            || MouseBridgeDaemon.AUTH_ERR_REPLY.equals(legacyResp)) {
                        updateStatus(Status.OUTDATED_DAEMON, legacyResp);
                    } else {
                        updateStatus(Status.DISCONNECTED, "");
                    }
                    return;
                }

                if (challengeLine == null) {
                    updateStatus(Status.DISCONNECTED, "");
                    return;
                }
                challengeLine = challengeLine.trim();
                if (!challengeLine.startsWith(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX)) {
                    if (isLegacyDaemonReply(challengeLine)) {
                        updateStatus(Status.OUTDATED_DAEMON, challengeLine);
                    } else {
                        updateStatus(Status.DISCONNECTED, "");
                    }
                    return;
                }

                String serverNonce = challengeLine.substring(
                        MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX.length()).trim();
                if (!BridgeAuthUtil.isValidNonceFormat(serverNonce)) {
                    updateStatus(Status.AUTH_FAILED, "bad-challenge");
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
                if (MouseBridgeDaemon.AUTH_ERR_REPLY.equals(authResp)) {
                    // Daemon rejected proof and rate-limitedly re-broadcasted the current token to
                    // BridgeAuthReceiver, which will trigger automatic reconnect on arrival.
                    updateStatus(Status.AUTH_FAILED, "auth");
                    return;
                }
                if (authResp == null || !authResp.startsWith(MouseBridgeDaemon.AUTH2_OK_PREFIX)) {
                    if (isLegacyDaemonReply(authResp)) {
                        updateStatus(Status.OUTDATED_DAEMON, authResp);
                    } else {
                        updateStatus(Status.DISCONNECTED, "");
                    }
                    return;
                }

                String serverMac = authResp.substring(MouseBridgeDaemon.AUTH2_OK_PREFIX.length()).trim();
                if (!BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, serverMac)) {
                    updateStatus(Status.AUTH_FAILED, "server-verify-failed");
                    return;
                }

                // Step 2: Mutually authenticated INJECT_EVENTS + evdev probe
                s.setSoTimeout(READ_TIMEOUT_MS);
                out.write("PING\n");
                out.flush();
                String resp = BridgeAuthUtil.readBoundedLine(
                        in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                if ("ERR_SECURITY".equals(resp)) {
                    updateStatus(Status.SECURITY_BLOCKED, "");
                    return;
                }
                if (isLegacyDaemonReply(resp)) {
                    updateStatus(Status.OUTDATED_DAEMON, resp);
                    return;
                }
                if (resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX)) {
                    String detail = resp.length() > MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX.length()
                            ? resp.substring(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX.length()).trim()
                            : "evdev";
                    s.setSoTimeout(0);
                    updateStatus(Status.CONNECTED, detail);
                } else if (MouseBridgeDaemon.PROTOCOL_V5_BRIDGE_ONLY.equals(resp)) {
                    s.setSoTimeout(0);
                    updateStatus(Status.CONNECTED_NO_EVDEV, "no-evdev");
                } else {
                    updateStatus(Status.DISCONNECTED, "");
                    return;
                }

                // Async reader thread receives P <x> <y>, E <x> <y>, SE events from daemon
                final Thread writerRef = Thread.currentThread();
                readerThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String line;
                            while (!stopped && (line = BridgeAuthUtil.readBoundedLine(
                                    in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES)) != null) {
                                handleIncomingLine(line.trim());
                            }
                        } catch (Throwable t) {
                            if (!stopped) {
                                Diag.log("BridgeClient", "reader loop error", t);
                            }
                        } finally {
                            if (!stopped) {
                                closeSocketQuietly();
                                writerRef.interrupt();
                            }
                        }
                    }
                }, "MouseBridgeReader");
                readerThread.setDaemon(true);
                readerThread.start();

                while (!stopped && !Thread.currentThread().isInterrupted()) {
                    String cmd = queue.take();
                    out.write(cmd);
                    out.write('\n');
                    out.flush();
                }
            } catch (Throwable t) {
                if (!stopped) {
                    Diag.log("BridgeClient", "writer/connect error", t);
                }
                if (!stopped
                        && status != Status.SECURITY_BLOCKED
                        && status != Status.OUTDATED_DAEMON
                        && status != Status.AUTH_FAILED) {
                    updateStatus(Status.DISCONNECTED, "");
                }
            } finally {
                closeSocketQuietly();
                if (readerThread != null) {
                    readerThread.interrupt();
                }
                if (!stopped && isBridgeConnected()) {
                    updateStatus(Status.DISCONNECTED, "");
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
