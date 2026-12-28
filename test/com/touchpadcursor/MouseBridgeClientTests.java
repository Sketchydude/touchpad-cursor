package com.touchpadcursor;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-JVM loopback integration tests for {@link MouseBridgeClient} (Protocol V5).
 *
 * Verifies mutual HMAC-SHA256 client authentication, rogue-server rejection, legacy V4 daemon
 * detection, incoming async event parsing, and generation-scoped reconnect isolation (Issue #1:
 * stale worker/reader threads must never close a newer generation's socket or clobber CONNECTED).
 */
public final class MouseBridgeClientTests {

    private static final MouseBridgeClient.CallbackDispatcher INLINE_DISPATCHER =
            new MouseBridgeClient.CallbackDispatcher() {
                @Override
                public void dispatch(Runnable runnable) {
                    runnable.run();
                }
            };

    private static final class RecordingDaemonBackend implements MouseBridgeDaemon.DaemonBackend {
        final AtomicInteger clickCount = new AtomicInteger(0);
        volatile float lastClickX = Float.NaN;
        volatile float lastClickY = Float.NaN;
        private long clockMs = 1000L;

        @Override
        public synchronized long uptimeMillis() {
            clockMs += 10L;
            return clockMs;
        }

        @Override
        public boolean injectHoverProbe() {
            return true;
        }

        @Override
        public void injectTouchClick(float x, float y, long holdMs) {
            lastClickX = x;
            lastClickY = y;
            clickCount.incrementAndGet();
        }

        @Override
        public void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs) {
        }

        @Override
        public boolean injectTouchEvent(
                long downTime, long eventTime, int action, float x, float y, float pressure) {
            return true;
        }

        @Override
        public void deliverAuthToken(String reason, String token) {
        }
    }

    private static final class RecordingCallback implements MouseBridgeClient.BridgeCallback {
        final List<MouseBridgeClient.Status> statusHistory =
                Collections.synchronizedList(new ArrayList<MouseBridgeClient.Status>());
        final List<String> detailHistory =
                Collections.synchronizedList(new ArrayList<String>());
        final AtomicInteger moveEvents = new AtomicInteger(0);
        final AtomicInteger dragEndEvents = new AtomicInteger(0);
        final AtomicInteger scrollEndEvents = new AtomicInteger(0);
        volatile float lastMoveX = Float.NaN;
        volatile float lastMoveY = Float.NaN;
        volatile float lastDragEndX = Float.NaN;
        volatile float lastDragEndY = Float.NaN;

        @Override
        public void onBridgeStatusChanged(MouseBridgeClient.Status status, String detail) {
            statusHistory.add(status);
            detailHistory.add(detail);
        }

        @Override
        public void onRemoteCursorMoved(float x, float y) {
            lastMoveX = x;
            lastMoveY = y;
            moveEvents.incrementAndGet();
        }

        @Override
        public void onRemoteDragEnded(float x, float y) {
            lastDragEndX = x;
            lastDragEndY = y;
            dragEndEvents.incrementAndGet();
        }

        @Override
        public void onRemoteScrollEnded() {
            scrollEndEvents.incrementAndGet();
        }
    }

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testMutualAuthConnectedAndClickDelivery();
        testWrongTokenReportsAuthFailed();
        testRogueServerBadHmacRejected();
        testLegacyV4ServerDetectedAsOutdatedDaemon();
        testReconnectRacePreventsStaleCloseAndStatusClobber();
        testRapidReconnectBurstStabilizesConnected();
        testIncomingRemoteEventsForwardedAndMalformedIgnored();

        System.out.println("ALL " + passed + " CLIENT INTEGRATION TESTS PASSED.");
    }

    private static EvdevTouchTracker.DeviceSpec sampleSpec() {
        return new EvdevTouchTracker.DeviceSpec(
                "/dev/input/event4", "fts_ts", 0, 10800, 0, 24000, true, 3900);
    }

    private static void waitUntilStatus(
            MouseBridgeClient client, MouseBridgeClient.Status expected, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (client.getStatus() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
    }

    private static void waitUntilClicks(RecordingDaemonBackend backend, int expected, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (backend.clickCount.get() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
    }

    private static void testMutualAuthConnectedAndClickDelivery() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        RecordingDaemonBackend backend = new RecordingDaemonBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            client.startOrReconnect();
            waitUntilStatus(client, MouseBridgeClient.Status.CONNECTED, 1500L);
            assertTrue(client.getStatus() == MouseBridgeClient.Status.CONNECTED,
                    "client reaches CONNECTED, got: " + client.getStatus());
            assertTrue(client.isEvdevConnected() && client.isBridgeConnected(),
                    "evdev & bridge connected flags true");

            client.sendClick(312.5f, 640.0f);
            waitUntilClicks(backend, 1, 1000L);
            assertEq(1, backend.clickCount.get(), "click delivered over authenticated loopback socket");
            assertTrue(Math.abs(backend.lastClickX - 312.5f) < 0.01f
                    && Math.abs(backend.lastClickY - 640.0f) < 0.01f, "click coordinates match");
        } finally {
            client.shutdown();
            daemon.stopServer();
        }
        pass("testMutualAuthConnectedAndClickDelivery");
    }

    private static void testWrongTokenReportsAuthFailed() throws Exception {
        final String serverToken = BridgeAuthUtil.generateToken();
        final String wrongToken = BridgeAuthUtil.generateToken();
        RecordingDaemonBackend backend = new RecordingDaemonBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, serverToken, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return wrongToken;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            client.startOrReconnect();
            waitUntilStatus(client, MouseBridgeClient.Status.AUTH_FAILED, 1500L);
            assertTrue(client.getStatus() == MouseBridgeClient.Status.AUTH_FAILED,
                    "wrong token results in AUTH_FAILED, got: " + client.getStatus());
            assertTrue("auth".equals(client.getStatusDetail()),
                    "detail is auth, got: " + client.getStatusDetail());
        } finally {
            client.shutdown();
            daemon.stopServer();
        }
        pass("testWrongTokenReportsAuthFailed");
    }

    private static void testRogueServerBadHmacRejected() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        final ServerSocket rogueServer = new ServerSocket(
                0, 4, InetAddress.getByName(MouseBridgeDaemon.BIND_HOST));
        int port = rogueServer.getLocalPort();
        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try (Socket s = rogueServer.accept()) {
                    BufferedWriter out = new BufferedWriter(
                            new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                    BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 256);
                    out.write(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX + BridgeAuthUtil.generateNonce() + "\n");
                    out.flush();
                    BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    // Reply with forged server HMAC
                    out.write(MouseBridgeDaemon.AUTH2_OK_PREFIX + BridgeAuthUtil.generateToken() + "\n");
                    out.flush();
                    Thread.sleep(100L);
                } catch (Throwable ignored) {
                    // Expected on disconnect.
                }
            }
        }, "RogueServer");
        serverThread.setDaemon(true);
        serverThread.start();

        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            client.startOrReconnect();
            waitUntilStatus(client, MouseBridgeClient.Status.AUTH_FAILED, 1500L);
            assertTrue(client.getStatus() == MouseBridgeClient.Status.AUTH_FAILED,
                    "rogue server rejected with AUTH_FAILED, got: " + client.getStatus());
            assertTrue("server-verify-failed".equals(client.getStatusDetail()),
                    "rogue server detail is server-verify-failed, got: " + client.getStatusDetail());
        } finally {
            client.shutdown();
            rogueServer.close();
        }
        pass("testRogueServerBadHmacRejected");
    }

    private static void testLegacyV4ServerDetectedAsOutdatedDaemon() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        final ServerSocket legacyServer = new ServerSocket(
                0, 4, InetAddress.getByName(MouseBridgeDaemon.BIND_HOST));
        int port = legacyServer.getLocalPort();
        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try (Socket s = legacyServer.accept()) {
                    BufferedWriter out = new BufferedWriter(
                            new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                    BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 256);
                    // Legacy V4 does NOT emit CHAL; it waits for PING and replies OK V4
                    String cmd = BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    if ("PING".equals(cmd)) {
                        out.write("OK V4\n");
                        out.flush();
                    }
                    Thread.sleep(100L);
                } catch (Throwable ignored) {
                    // Expected on disconnect.
                }
            }
        }, "LegacyV4Server");
        serverThread.setDaemon(true);
        serverThread.start();

        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            client.startOrReconnect();
            waitUntilStatus(client, MouseBridgeClient.Status.OUTDATED_DAEMON, 2000L);
            assertTrue(client.getStatus() == MouseBridgeClient.Status.OUTDATED_DAEMON,
                    "legacy V4 server detected as OUTDATED_DAEMON, got: " + client.getStatus());
        } finally {
            client.shutdown();
            legacyServer.close();
        }
        pass("testLegacyV4ServerDetectedAsOutdatedDaemon");
    }

    /**
     * Deterministic regression test for Issue #1:
     * Generation 1 connects, then Generation 2 starts while Generation 1's worker and reader
     * threads are paused right before their finally cleanup blocks. Generation 2 reaches CONNECTED
     * first; only then are Generation 1's stale cleanup blocks released. Generation 2 MUST remain
     * CONNECTED with an intact socket that continues delivering commands.
     */
    private static void testReconnectRacePreventsStaleCloseAndStatusClobber() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        RecordingDaemonBackend backend = new RecordingDaemonBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();

        final CountDownLatch gen1WorkerEnteringFinally = new CountDownLatch(1);
        final CountDownLatch gen1ReaderEnteringFinally = new CountDownLatch(1);
        final CountDownLatch gen2Connected = new CountDownLatch(1);
        final CountDownLatch releaseGen1Cleanup = new CountDownLatch(1);
        final CountDownLatch gen1CleanupDone = new CountDownLatch(2);

        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);

        client.setCleanupHookForTest(new MouseBridgeClient.GenerationCleanupHookForTest() {
            @Override
            public void beforeCleanup(long generation, boolean isReader) {
                if (generation == 1L) {
                    if (isReader) {
                        gen1ReaderEnteringFinally.countDown();
                    } else {
                        gen1WorkerEnteringFinally.countDown();
                    }
                    try {
                        releaseGen1Cleanup.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        // Proceed with cleanup.
                    } finally {
                        gen1CleanupDone.countDown();
                    }
                }
            }

            @Override
            public void onConnected(long generation) {
                if (generation == 2L) {
                    gen2Connected.countDown();
                }
            }
        });

        try {
            // Start Generation 1 and wait until CONNECTED
            client.startOrReconnect();
            waitUntilStatus(client, MouseBridgeClient.Status.CONNECTED, 1500L);
            assertEq(1L, client.getCurrentGenerationForTest(), "generation 1 active");

            // Start Generation 2 — forces Generation 1's worker & reader into finally (paused at latch)
            cb.statusHistory.clear();
            client.startOrReconnect();
            assertEq(2L, client.getCurrentGenerationForTest(), "generation 2 started");

            // Wait for BOTH Gen 1 worker & reader to be poised right before cleanup
            assertTrue(gen1WorkerEnteringFinally.await(2, TimeUnit.SECONDS),
                    "gen 1 worker reached finally");
            assertTrue(gen1ReaderEnteringFinally.await(2, TimeUnit.SECONDS),
                    "gen 1 reader reached finally");

            // Wait for explicit signal that Generation 2 (NOT Generation 1) reached CONNECTED
            assertTrue(gen2Connected.await(2, TimeUnit.SECONDS),
                    "gen 2 explicitly reached CONNECTED prior to releasing gen 1 stale cleanup");
            assertTrue(client.getStatus() == MouseBridgeClient.Status.CONNECTED,
                    "gen 2 is CONNECTED prior to gen 1 stale cleanup");

            // Release Generation 1's delayed stale worker & reader finally blocks!
            releaseGen1Cleanup.countDown();
            assertTrue(gen1CleanupDone.await(2, TimeUnit.SECONDS), "gen 1 cleanup threads exited");
            Thread.sleep(60L);

            // Generation 2 MUST still be CONNECTED, never clobbered to DISCONNECTED
            assertTrue(client.getStatus() == MouseBridgeClient.Status.CONNECTED,
                    "gen 2 status remained CONNECTED after stale gen 1 cleanup, got: " + client.getStatus());
            assertTrue(!cb.statusHistory.contains(MouseBridgeClient.Status.DISCONNECTED),
                    "stale gen 1 cleanup must never emit DISCONNECTED callback: " + cb.statusHistory);

            // Prove Generation 2's socket was NOT closed by Generation 1's cleanup
            client.sendClick(512.0f, 900.0f);
            waitUntilClicks(backend, 1, 1000L);
            assertEq(1, backend.clickCount.get(),
                    "gen 2 socket remains open and delivers clicks after stale gen 1 exit");
        } finally {
            releaseGen1Cleanup.countDown();
            client.shutdown();
            daemon.stopServer();
        }
        pass("testReconnectRacePreventsStaleCloseAndStatusClobber");
    }

    private static void testRapidReconnectBurstStabilizesConnected() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        RecordingDaemonBackend backend = new RecordingDaemonBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            for (int i = 0; i < 8; i++) {
                client.startOrReconnect();
                Thread.sleep(15L);
            }
            waitUntilStatus(client, MouseBridgeClient.Status.CONNECTED, 2000L);
            Thread.sleep(150L);
            assertTrue(client.getStatus() == MouseBridgeClient.Status.CONNECTED,
                    "client stays CONNECTED after rapid 8x reconnect burst, got: " + client.getStatus());

            client.sendClick(100.0f, 200.0f);
            waitUntilClicks(backend, 1, 1000L);
            assertEq(1, backend.clickCount.get(), "final generation socket delivers click cleanly");
        } finally {
            client.shutdown();
            daemon.stopServer();
        }
        pass("testRapidReconnectBurstStabilizesConnected");
    }

    private static void testIncomingRemoteEventsForwardedAndMalformedIgnored() throws Exception {
        final String token = BridgeAuthUtil.generateToken();
        final ServerSocket mockServer = new ServerSocket(
                0, 4, InetAddress.getByName(MouseBridgeDaemon.BIND_HOST));
        int port = mockServer.getLocalPort();
        final AtomicReference<Throwable> serverError = new AtomicReference<>();

        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try (Socket s = mockServer.accept()) {
                    BufferedWriter out = new BufferedWriter(
                            new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                    BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 512);
                    String serverNonce = BridgeAuthUtil.generateNonce();
                    out.write(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX + serverNonce + "\n");
                    out.flush();

                    String authLine = BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    String[] parts = authLine.substring(MouseBridgeDaemon.AUTH2_CMD_PREFIX.length()).split(" ");
                    String clientNonce = parts[0];
                    String serverProof = BridgeAuthUtil.computeServerProof(token, serverNonce, clientNonce);
                    out.write(MouseBridgeDaemon.AUTH2_OK_PREFIX + serverProof + "\n");
                    out.flush();

                    String ping = BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
                    if ("PING".equals(ping)) {
                        out.write("OK V5 EVDEV /dev/input/event4 10800x24000\n");
                        out.flush();
                    }

                    // Stream valid + malformed async events back to client
                    out.write("P NaN 100.0\n");
                    out.write("P 250.5 480.25\n");
                    out.write("E Infinity 10.0\n");
                    out.write("E 300.0 520.0\n");
                    out.write("SE\n");
                    out.flush();
                    Thread.sleep(300L);
                } catch (Throwable t) {
                    serverError.set(t);
                }
            }
        }, "MockEventServer");
        serverThread.setDaemon(true);
        serverThread.start();

        RecordingCallback cb = new RecordingCallback();
        MouseBridgeClient client = new MouseBridgeClient(
                cb,
                new MouseBridgeClient.TokenProvider() {
                    @Override
                    public String getAuthToken() {
                        return token;
                    }
                },
                MouseBridgeDaemon.BIND_HOST,
                port,
                INLINE_DISPATCHER);
        try {
            client.startOrReconnect();
            long deadline = System.currentTimeMillis() + 1500L;
            while (cb.scrollEndEvents.get() < 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue(serverError.get() == null, "mock server had no errors: " + serverError.get());
            assertEq(1, cb.moveEvents.get(), "valid P forwarded once and NaN P ignored");
            assertTrue(Math.abs(cb.lastMoveX - 250.5f) < 0.01f
                    && Math.abs(cb.lastMoveY - 480.25f) < 0.01f, "P coordinates match");
            assertEq(1, cb.dragEndEvents.get(), "valid E forwarded once and Infinity E ignored");
            assertTrue(Math.abs(cb.lastDragEndX - 300.0f) < 0.01f
                    && Math.abs(cb.lastDragEndY - 520.0f) < 0.01f, "E coordinates match");
            assertEq(1, cb.scrollEndEvents.get(), "SE forwarded");
        } finally {
            client.shutdown();
            mockServer.close();
        }
        pass("testIncomingRemoteEventsForwardedAndMalformedIgnored");
    }

    private static void pass(String name) {
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    private static void assertEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + " — expected: " + expected + ", actual: " + actual);
        }
    }
}
