package com.touchpadcursor;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-JVM loopback TCP integration tests for {@link MouseBridgeDaemon} (Protocol V5).
 *
 * Binds real ServerSockets on 127.0.0.1:0 (ephemeral ports) using a no-op/recording
 * {@link MouseBridgeDaemon.DaemonBackend} so the real socket accept loop, mutual HMAC-SHA256
 * handshake, 256-byte bounded framing, pending-auth slot cap, and command parser/validator are
 * verified end-to-end in CI without requiring an Android device.
 */
public final class MouseBridgeDaemonTests {

    private static final class RecordingBackend implements MouseBridgeDaemon.DaemonBackend {
        final AtomicBoolean hoverProbeResult = new AtomicBoolean(true);
        final AtomicBoolean throwSecurityOnProbe = new AtomicBoolean(false);
        final AtomicInteger hoverProbeCount = new AtomicInteger(0);
        final AtomicInteger clickCount = new AtomicInteger(0);
        final AtomicInteger swipeCount = new AtomicInteger(0);
        final AtomicInteger touchEventCount = new AtomicInteger(0);
        final AtomicInteger tokenDeliverCount = new AtomicInteger(0);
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
            hoverProbeCount.incrementAndGet();
            if (throwSecurityOnProbe.get()) {
                throw new SecurityException("INJECT_EVENTS denied");
            }
            return hoverProbeResult.get();
        }

        @Override
        public void injectTouchClick(float x, float y, long holdMs) {
            lastClickX = x;
            lastClickY = y;
            clickCount.incrementAndGet();
        }

        @Override
        public void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs) {
            swipeCount.incrementAndGet();
        }

        @Override
        public boolean injectTouchEvent(
                long downTime, long eventTime, int action, float x, float y, float pressure) {
            touchEventCount.incrementAndGet();
            return true;
        }

        @Override
        public void deliverAuthToken(String reason, String token) {
            tokenDeliverCount.incrementAndGet();
        }
    }

    private static final class TestClient implements AutoCloseable {
        final Socket socket;
        final BufferedInputStream in;
        final BufferedWriter out;

        TestClient(int port, int timeoutMs) throws IOException {
            socket = new Socket();
            socket.connect(new InetSocketAddress(MouseBridgeDaemon.BIND_HOST, port), 1000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(timeoutMs);
            in = new BufferedInputStream(socket.getInputStream(), 512);
            out = new BufferedWriter(
                    new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        String readLine() throws IOException {
            return BridgeAuthUtil.readBoundedLine(in, BridgeAuthUtil.MAX_PROTOCOL_LINE_BYTES);
        }

        void sendLine(String line) throws IOException {
            out.write(line);
            out.write('\n');
            out.flush();
        }

        String authenticate(String token) throws IOException {
            String chal = readLine();
            assertTrue(chal != null && chal.startsWith(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX),
                    "expected CHAL prefix, got: " + chal);
            String serverNonce = chal.substring(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX.length()).trim();
            assertTrue(BridgeAuthUtil.isValidNonceFormat(serverNonce), "valid 32-hex serverNonce");

            String clientNonce = BridgeAuthUtil.generateNonce();
            String clientProof = BridgeAuthUtil.computeClientProof(token, serverNonce, clientNonce);
            sendLine(MouseBridgeDaemon.AUTH2_CMD_PREFIX + clientNonce + " " + clientProof);

            String resp = readLine();
            assertTrue(resp != null && resp.startsWith(MouseBridgeDaemon.AUTH2_OK_PREFIX),
                    "expected OK AUTH2 prefix, got: " + resp);
            String serverMac = resp.substring(MouseBridgeDaemon.AUTH2_OK_PREFIX.length()).trim();
            assertTrue(BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, serverMac),
                    "client must verify daemon HMAC-SHA256 server proof");
            return resp;
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (Throwable ignored) {
                // Test teardown cleanup.
            }
        }
    }

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testMutualHmacHandshakeHappyPath();
        testWrongHmacRejectedWithErrAuthAndNoStateChange();
        testOversizedLineRejectedWithoutOomAndDaemonSurvives();
        testPendingAuthSlotCapRejectsSeventhAndPreservesActiveSession();
        testUnauthenticatedClientCannotDisplaceActiveClient();
        testCommandsPingUnknownMalformedArgsAndQuit();
        testSecondAuthenticatedClientCleanlyReplacesPrevious();

        System.out.println("ALL " + passed + " DAEMON INTEGRATION TESTS PASSED.");
    }

    private static EvdevTouchTracker.DeviceSpec sampleSpec() {
        return new EvdevTouchTracker.DeviceSpec(
                "/dev/input/event4", "fts_ts", 0, 10800, 0, 24000, true, 3900);
    }

    private static void testMutualHmacHandshakeHappyPath() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        try (TestClient client = new TestClient(port, 1000)) {
            client.authenticate(token);
            client.sendLine("PING");
            String pingResp = client.readLine();
            assertTrue("OK V5 EVDEV /dev/input/event4 10800x24000".equals(pingResp),
                    "PING returns V5 EVDEV spec, got: " + pingResp);

            client.sendLine("C 420.5 880.0");
            client.sendLine("PING");
            assertTrue(client.readLine().startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                    "second PING confirms command queue drained");
            assertEq(1, backend.clickCount.get(), "click command dispatched once");
            assertTrue(Math.abs(backend.lastClickX - 420.5f) < 0.01f
                    && Math.abs(backend.lastClickY - 880.0f) < 0.01f, "click coordinates match");
        } finally {
            daemon.stopServer();
        }
        pass("testMutualHmacHandshakeHappyPath");
    }

    private static void testWrongHmacRejectedWithErrAuthAndNoStateChange() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        String wrongToken = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        try (TestClient rogue = new TestClient(port, 1000)) {
            String chal = rogue.readLine();
            String serverNonce = chal.substring(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX.length()).trim();
            String clientNonce = BridgeAuthUtil.generateNonce();
            String badProof = BridgeAuthUtil.computeClientProof(wrongToken, serverNonce, clientNonce);
            rogue.sendLine(MouseBridgeDaemon.AUTH2_CMD_PREFIX + clientNonce + " " + badProof);

            String resp = rogue.readLine();
            assertTrue(MouseBridgeDaemon.AUTH_ERR_REPLY.equals(resp),
                    "wrong HMAC returns ERR_AUTH, got: " + resp);
            assertTrue(rogue.readLine() == null, "rogue socket closed immediately after ERR_AUTH");
            assertTrue(!daemon.hasActiveClientForTest(), "no active client registered after failed auth");
            assertEq(0, backend.hoverProbeCount.get(), "no probe executed on unauthenticated socket");
            assertEq(0, backend.clickCount.get(), "no click executed on unauthenticated socket");
        } finally {
            daemon.stopServer();
        }
        pass("testWrongHmacRejectedWithErrAuthAndNoStateChange");
    }

    private static void testOversizedLineRejectedWithoutOomAndDaemonSurvives() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        try {
            try (TestClient flooder = new TestClient(port, 1000)) {
                String chal = flooder.readLine();
                assertTrue(chal != null && chal.startsWith(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX),
                        "flooder receives CHAL");
                byte[] garbage = new byte[4096];
                for (int i = 0; i < garbage.length; i++) {
                    garbage[i] = 'X';
                }
                try {
                    flooder.socket.getOutputStream().write(garbage);
                    flooder.socket.getOutputStream().flush();
                } catch (IOException ignored) {
                    // Server may reset connection mid-write once 256-byte cap trips.
                }
                // Next read must return EOF or IOException (server dropped connection)
                boolean closed = false;
                try {
                    String after = flooder.readLine();
                    closed = (after == null);
                } catch (IOException expected) {
                    closed = true;
                }
                assertTrue(closed, "oversized payload without newline causes immediate disconnect");
            }

            // Daemon must still be alive and healthy for a legitimate client
            try (TestClient legit = new TestClient(port, 1000)) {
                legit.authenticate(token);
                legit.sendLine("PING");
                String resp = legit.readLine();
                assertTrue(resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                        "legit client succeeds immediately after OOM flood attempt");
            }
        } finally {
            daemon.stopServer();
        }
        pass("testOversizedLineRejectedWithoutOomAndDaemonSurvives");
    }

    private static void testPendingAuthSlotCapRejectsSeventhAndPreservesActiveSession() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        List<TestClient> stalled = new ArrayList<>();
        try (TestClient active = new TestClient(port, 1500)) {
            // Establish an authenticated session first; it must NOT occupy a pending-auth slot.
            active.authenticate(token);
            assertEq(0, daemon.getPendingAuthCountForTest(), "authenticated client releases pending slot");

            // Fill all MAX_PENDING_AUTH_HANDLERS (6) slots with silent unauthenticated connections
            for (int i = 0; i < MouseBridgeDaemon.MAX_PENDING_AUTH_HANDLERS; i++) {
                TestClient c = new TestClient(port, 1000);
                String chal = c.readLine();
                assertTrue(chal != null && chal.startsWith(MouseBridgeDaemon.AUTH_CHALLENGE_PREFIX),
                        "stalled client #" + i + " received CHAL");
                stalled.add(c);
            }
            assertEq(MouseBridgeDaemon.MAX_PENDING_AUTH_HANDLERS, daemon.getPendingAuthCountForTest(),
                    "all 6 pending-auth slots occupied");

            // 7th unauthenticated connection must be rejected immediately without receiving CHAL
            try (TestClient seventh = new TestClient(port, 1000)) {
                boolean dropped = false;
                try {
                    String line = seventh.readLine();
                    dropped = (line == null);
                } catch (IOException expected) {
                    dropped = true;
                }
                assertTrue(dropped, "7th concurrent unauthenticated connection dropped immediately");
            }

            // Meanwhile, the active authenticated session continues working without interruption
            active.sendLine("PING");
            String resp = active.readLine();
            assertTrue(resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                    "active session unaffected while pending-auth slots are saturated");
        } finally {
            for (int i = 0; i < stalled.size(); i++) {
                stalled.get(i).close();
            }
            daemon.stopServer();
        }
        pass("testPendingAuthSlotCapRejectsSeventhAndPreservesActiveSession");
    }

    private static void testUnauthenticatedClientCannotDisplaceActiveClient() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        try (TestClient legit = new TestClient(port, 1000)) {
            legit.authenticate(token);

            // Rogue sends garbage command instead of AUTH2
            try (TestClient rogue = new TestClient(port, 1000)) {
                rogue.readLine(); // CHAL
                rogue.sendLine("PING");
                assertTrue(MouseBridgeDaemon.AUTH_ERR_REPLY.equals(rogue.readLine()),
                        "rogue PING before auth gets ERR_AUTH");
            }

            // Legit session must remain intact
            legit.sendLine("PING");
            String resp = legit.readLine();
            assertTrue(resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                    "legit client stays active after rogue attempt");
        } finally {
            daemon.stopServer();
        }
        pass("testUnauthenticatedClientCannotDisplaceActiveClient");
    }

    private static void testCommandsPingUnknownMalformedArgsAndQuit() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        // Start without evdev to also verify OK V5 BRIDGE_ONLY
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, false, null);
        int port = daemon.startServerAsync();
        try (TestClient client = new TestClient(port, 1000)) {
            client.authenticate(token);

            // BRIDGE_ONLY PING
            client.sendLine("PING");
            assertTrue(MouseBridgeDaemon.PROTOCOL_V5_BRIDGE_ONLY.equals(client.readLine()),
                    "no-evdev PING replies OK V5 BRIDGE_ONLY");

            // Probe returns false -> ERR_INJECT
            backend.hoverProbeResult.set(false);
            client.sendLine("PING");
            assertTrue("ERR_INJECT".equals(client.readLine()), "failed probe replies ERR_INJECT");
            backend.hoverProbeResult.set(true);

            // Probe throws SecurityException -> ERR_SECURITY
            backend.throwSecurityOnProbe.set(true);
            client.sendLine("PING");
            assertTrue("ERR_SECURITY".equals(client.readLine()), "SecurityException replies ERR_SECURITY");
            backend.throwSecurityOnProbe.set(false);

            // Unknown command & malformed numeric arguments must NOT crash session or invoke backend
            client.sendLine("UNKNOWN_CMD foo bar");
            client.sendLine("C NaN 100");
            client.sendLine("C Infinity 100");
            client.sendLine("C -Infinity 100");
            client.sendLine("C 999999 100");
            client.sendLine("C -99999 100");
            client.sendLine("C notanumber 100");
            client.sendLine("ED 100 100 0 2400 0 1.5");
            client.sendLine("ED 100 100 1080 2400 9 1.5");
            client.sendLine("ES NaN 100 1080 2400 0 1.0 0 0 48 0 0");

            // Confirm daemon processed all above without closing socket or injecting bogus clicks
            client.sendLine("PING");
            assertTrue(MouseBridgeDaemon.PROTOCOL_V5_BRIDGE_ONLY.equals(client.readLine()),
                    "session stays alive after malformed commands");
            assertEq(0, backend.clickCount.get(), "malformed C commands never inject clicks");

            // QUIT stops daemon cleanly
            client.sendLine("QUIT");
            assertTrue("BYE".equals(client.readLine()), "QUIT replies BYE");
            assertTrue(!daemon.isRunningForTest(), "QUIT sets running=false");
        } finally {
            daemon.stopServer();
        }
        pass("testCommandsPingUnknownMalformedArgsAndQuit");
    }

    private static void testSecondAuthenticatedClientCleanlyReplacesPrevious() throws Exception {
        String token = BridgeAuthUtil.generateToken();
        RecordingBackend backend = new RecordingBackend();
        MouseBridgeDaemon daemon = MouseBridgeDaemon.createForTest(0, token, backend, true, sampleSpec());
        int port = daemon.startServerAsync();
        try (TestClient first = new TestClient(port, 1000)) {
            first.authenticate(token);
            first.sendLine("PING");
            assertTrue(first.readLine().startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                    "first client active");

            try (TestClient second = new TestClient(port, 1000)) {
                second.authenticate(token);

                // First client socket must have been closed by daemon on replacement
                boolean firstClosed = false;
                try {
                    String line = first.readLine();
                    firstClosed = (line == null);
                } catch (IOException expected) {
                    firstClosed = true;
                }
                assertTrue(firstClosed, "previous client socket closed when second client authenticates");

                // Second client is now the active owner
                second.sendLine("PING");
                String resp = second.readLine();
                assertTrue(resp != null && resp.startsWith(MouseBridgeDaemon.PROTOCOL_V5_EVDEV_PREFIX),
                        "second client receives PING reply cleanly");
            }
        } finally {
            daemon.stopServer();
        }
        pass("testSecondAuthenticatedClientCleanlyReplacesPrevious");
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
