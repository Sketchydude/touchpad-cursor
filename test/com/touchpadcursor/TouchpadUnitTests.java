package com.touchpadcursor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java unit test suite covering Touchpad Cursor Protocol V5:
 * - ZERO click latency (0 ms): single tap & fast double-click fire immediately on lift
 * - Default double-tap-and-hold drag (160 ms on 2nd tap -> kernel evdev live drag)
 * - Optional single-hold drag (300 ms -> kernel evdev live drag)
 * - Android 14 ACTION_CANCEL immunity during active evdev drag & evdev 2-finger scroll
 * - Safety-net recovery if a new ACTION_DOWN arrives during a stale remote session
 * - EvdevTouchTracker: getevent -p parsing (Xiaomi/HyperOS multi-device), 64-bit/32-bit binary
 *   struct input_event decoding, MT Protocol B slot lifecycle, BTN_TOUCH release, and all 4
 *   Surface.ROTATION_* delta transforms
 * - Zero cursor jump on touch, 4-panel split-hole geometry, scroll speed regulator,
 *   2-finger right-click, 3-finger deactivate, self-injection loop guard,
 *   LandscapeAutoController, BridgeAuthUtil (mutual HMAC-SHA256 + bounded framing),
 *   Diag in-memory ring buffer, and TouchpadSessionState transitions
 */
public final class TouchpadUnitTests {

    private static final class FakeScheduler implements GestureEngine.TimerScheduler {
        private static final class Task {
            final Runnable runnable;
            final long runAtMs;

            Task(Runnable runnable, long runAtMs) {
                this.runnable = runnable;
                this.runAtMs = runAtMs;
            }
        }

        long nowMs = 0L;
        final List<Task> tasks = new ArrayList<>();

        @Override
        public void schedule(Runnable runnable, long delayMs) {
            cancel(runnable);
            tasks.add(new Task(runnable, nowMs + delayMs));
        }

        @Override
        public void cancel(Runnable runnable) {
            for (int i = tasks.size() - 1; i >= 0; i--) {
                if (tasks.get(i).runnable == runnable) {
                    tasks.remove(i);
                }
            }
        }

        void advanceTo(long targetMs) {
            nowMs = targetMs;
            boolean ran;
            do {
                ran = false;
                for (int i = 0; i < tasks.size(); i++) {
                    if (tasks.get(i).runAtMs <= nowMs) {
                        Task t = tasks.remove(i);
                        t.runnable.run();
                        ran = true;
                        break;
                    }
                }
            } while (ran);
        }
    }

    private static final class RecordingListener implements GestureEngine.Listener {
        int moveCount = 0;
        int cursorFinishedCount = 0;

        int leftClicks = 0;
        int doubleClickSecondTaps = 0;
        final List<float[]> clickCoords = new ArrayList<>();
        int rightClicks = 0;

        boolean dragging = false;
        int evdevDragStarts = 0;
        float lastEvdevDragX, lastEvdevDragY, lastEvdevDragSens;
        int dragRequiresBridgeCount = 0;

        int evdevScrollStarts = 0;
        boolean lastEvdevScrollHoriz = false;
        boolean lastEvdevScrollInvert = false;
        float lastEvdevScrollSpeed = 0f;
        float lastEvdevScrollInitDx = 0f;
        float lastEvdevScrollInitDy = 0f;

        int evdevCancels = 0;

        boolean allowA11yLiveScroll = true;
        int a11yLiveScrollSteps = 0;

        int gestureScrollCount = 0;
        float lastScrollStartY, lastScrollEndY;

        int threeFingerDeactivates = 0;
        int syntheticIntercepts = 0;
        int suppressedSyntheticEnded = 0;

        @Override
        public void onCursorMoved(float screenX, float screenY) {
            moveCount++;
        }

        @Override
        public void onCursorGestureFinished(float screenX, float screenY) {
            cursorFinishedCount++;
        }

        @Override
        public void onLeftClick(float screenX, float screenY, boolean isDoubleClickSecondTap) {
            leftClicks++;
            if (isDoubleClickSecondTap) {
                doubleClickSecondTaps++;
            }
            clickCoords.add(new float[]{screenX, screenY});
        }

        @Override
        public void onRightClick(float screenX, float screenY) {
            rightClicks++;
        }

        @Override
        public void onDragStateChanged(boolean dragging) {
            this.dragging = dragging;
        }

        @Override
        public void onDragRequiresBridge() {
            dragRequiresBridgeCount++;
        }

        @Override
        public void onEvdevDragStart(float screenX, float screenY, float sensitivity) {
            evdevDragStarts++;
            lastEvdevDragX = screenX;
            lastEvdevDragY = screenY;
            lastEvdevDragSens = sensitivity;
        }

        @Override
        public void onEvdevScrollStart(
                float cursorX,
                float cursorY,
                float scrollSpeed,
                boolean invert,
                boolean horizontal,
                float initDx,
                float initDy) {
            evdevScrollStarts++;
            lastEvdevScrollSpeed = scrollSpeed;
            lastEvdevScrollInvert = invert;
            lastEvdevScrollHoriz = horizontal;
            lastEvdevScrollInitDx = initDx;
            lastEvdevScrollInitDy = initDy;
        }

        @Override
        public void onEvdevCancel() {
            evdevCancels++;
        }

        @Override
        public boolean onA11yLiveScrollStep(float cursorX, float cursorY, float deltaX, float deltaY) {
            if (!allowA11yLiveScroll) {
                return false;
            }
            a11yLiveScrollSteps++;
            return true;
        }

        @Override
        public void onScrollVisualIndicator(boolean active, float cursorX, float cursorY,
                                            float accumDx, float accumDy) {
        }

        @Override
        public void onGestureScroll(float startX, float startY, float endX, float endY, long durationMs) {
            gestureScrollCount++;
            lastScrollStartY = startY;
            lastScrollEndY = endY;
        }

        @Override
        public void onThreeFingerDeactivate() {
            threeFingerDeactivates++;
        }

        @Override
        public void onSyntheticTouchIntercepted() {
            syntheticIntercepts++;
        }

        @Override
        public void onSuppressedSyntheticEnded() {
            suppressedSyntheticEnded++;
        }
    }

    private static int passed = 0;

    public static void main(String[] args) {
        testSplitHoleLayoutCenterEdgesAndMargins();
        testZeroCursorJumpOnTouchSlopAndSpikeRejection();
        testSingleHoldHasZeroClickDelayRegardlessOfSlider();
        testDoubleTapHoldConfigurableClickDelaySingleAndDoubleClick();
        testDoubleTapHoldZeroMsDelaySettingFiresImmediately();
        testEvdevDoubleTapHoldDragFiresZeroPreClicksAndSurvivesCancel();
        testEvdevDragSafetyNetRecoveryOnUnexpectedDown();
        testDoubleTapHoldTapThenImmediatelyMoveCursorFlushesClickOnLift();
        testRestingSingleFingerDoesNotDragInDefaultMode();
        testSingleHoldOptionalEvdevDragMode();
        testDragWithoutBridgeNotifiesUser();
        testHoldCancelledWhenMovedBeyond12dpInSingleHoldMode();
        testEvdevLiveVerticalScrollSurvivesActionCancel();
        testEvdevLiveHorizontalInvertedScroll();
        testFallbackA11yScrollSpeedRegulator();
        testFallbackExactGestureScrollWithSpeedRegulator();
        testTwoFingerStationaryRightClick();
        testLongPressRightClickInDoubleTapHoldMode();
        testThreeFingerDeactivate();
        testSyntheticTouchSelfLoopGuard();
        testEvdevParseGeteventPXiaomiMultiDevice();
        testEvdevBinary64And32BitProtocolBTracking();
        testEvdevRotationDeltaTransformsAllFourOrientations();
        testLandscapeAutoKeepsManuallyEnabledPortraitActive();
        testLandscapeAutoEnablesAndDisablesWhenPortraitWasOff();
        testLandscapeAutoManualToggleAndPrefDisableBehavior();
        testBridgeAuthUtilTokenGenerationAndValidation();
        testBridgeAuthMutualHmacChallengeResponse();
        testBridgeAuthBoundedLineReaderPreventsOomDos();
        testDiagRingBufferCapAndVerboseGating();
        testTouchpadSessionStateLifecycleKeyboardNotificationAndTile();
        testSettingsUiModelConversionsAndEngineCardStates();
        testBridgeProtocolParsingAndValidation();
        testEvdevSessionControllerDragAndScrollReanchor();
        testBridgeAuthReceiverTokenDecisionLogic();

        System.out.println("ALL " + passed + " TESTS PASSED.");
    }

    private static GeometryState createDefaultGeometry() {
        GeometryState g = new GeometryState();
        g.updateMetrics(1080, 2400, 3.0f, 24);
        return g;
    }

    private static void testSplitHoleLayoutCenterEdgesAndMargins() {
        GeometryState g = createDefaultGeometry();
        GeometryState.SplitLayout center = g.computeSplitLayout(540f, 1200f);
        assertTrue(center.isClearForInjection(540f, 1200f, 3), "center clear");
        long panelArea = area(center.top) + area(center.bottom) + area(center.left) + area(center.right);
        long holeArea = (long) (center.holeRight - center.holeLeft) * (center.holeBottom - center.holeTop);
        assertEq((long) g.getPadWidth() * g.getPadHeight(), panelArea + holeArea, "exact tiling");
        assertTrue(center.bottom.contains(400f, 1800f), "bottom panel captures finger");
        pass("testSplitHoleLayoutCenterEdgesAndMargins");
    }

    private static long area(GeometryState.PanelRect r) {
        return (long) r.width * r.height;
    }

    private static void testZeroCursorJumpOnTouchSlopAndSpikeRejection() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(500f, 1000f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setSensitivity(1.6f);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1500f}, 1);
        s.nowMs = 116;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 116, new int[]{0}, new float[]{300f}, new float[]{1511f}, 1);
        assertNear(500f, g.getCursorScreenX(), 0.01f, "zero X jump");
        assertNear(1000f, g.getCursorScreenY(), 0.01f, "zero Y jump");
        assertEq(0, l.moveCount, "no jump event on anchor");

        s.nowMs = 132;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 132, new int[]{0}, new float[]{310f}, new float[]{1511f}, 1);
        assertNear(516f, g.getCursorScreenX(), 0.01f, "smooth +16px move");

        s.nowMs = 140;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 140, new int[]{0}, new float[]{310f}, new float[]{2111f}, 1);
        assertNear(1000f, g.getCursorScreenY(), 0.01f, "spurious spike rejected");
        pass("testZeroCursorJumpOnTouchSlopAndSpikeRejection");
    }

    private static void testSingleHoldHasZeroClickDelayRegardlessOfSlider() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setDoubleTapHoldDrag(false);
        e.setDoubleTapClickDelayMs(250); // slider value must NOT affect single-hold mode!

        s.nowMs = 1000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1000, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        s.nowMs = 1050;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1050, new int[]{0}, new float[]{401f}, new float[]{1800f}, 1);
        assertEq(1, l.leftClicks, "single_hold fires IMMEDIATELY (0 ms delay) even with 250 ms slider");

        s.nowMs = 1120;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1120, new int[]{0}, new float[]{402f}, new float[]{1802f}, 1);
        s.nowMs = 1170;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1170, new int[]{0}, new float[]{402f}, new float[]{1802f}, 1);
        assertEq(2, l.leftClicks, "2nd tap fires IMMEDIATELY in single_hold mode");
        assertEq(1, l.doubleClickSecondTaps, "flagged as double click 2nd tap");
        assertNear(540f, l.clickCoords.get(1)[0], 0.01f, "double-click locked X");
        assertNear(1200f, l.clickCoords.get(1)[1], 0.01f, "double-click locked Y");
        pass("testSingleHoldHasZeroClickDelayRegardlessOfSlider");
    }

    private static void testDoubleTapHoldConfigurableClickDelaySingleAndDoubleClick() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        assertTrue(e.isDoubleTapHoldDrag(), "double_tap_hold is default");
        assertEq(180, e.getDoubleTapClickDelayMs(), "default delay is 180 ms");
        e.setDoubleTapClickDelayMs(200);

        // 1) Single tap waits 200 ms before firing
        s.nowMs = 1000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1000, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        s.nowMs = 1050;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1050, new int[]{0}, new float[]{401f}, new float[]{1800f}, 1);
        assertEq(0, l.leftClicks, "buffered during 200 ms delay");
        s.advanceTo(1249);
        assertEq(0, l.leftClicks, "still buffered at 199 ms");
        s.advanceTo(1250);
        assertEq(1, l.leftClicks, "single click fires at exactly 200 ms");

        // 2) Fast double-click within 200 ms replays click 1 immediately + click 2 after 65 ms
        s.nowMs = 2000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 2000, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        s.nowMs = 2040;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 2040, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        assertEq(1, l.leftClicks, "tap 1 buffered");

        s.nowMs = 2110;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 2110, new int[]{0}, new float[]{402f}, new float[]{1801f}, 1);
        s.nowMs = 2160;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 2160, new int[]{0}, new float[]{402f}, new float[]{1801f}, 1);
        assertEq(2, l.leftClicks, "click 1 replayed immediately on 2nd tap lift");
        s.advanceTo(2224);
        assertEq(2, l.leftClicks, "click 2 waits 65 ms gap (> 40 ms Android min double-tap)");
        s.advanceTo(2225);
        assertEq(3, l.leftClicks, "click 2 replayed at +65 ms");
        assertEq(1, l.doubleClickSecondTaps, "flagged as double click 2nd tap");
        assertNear(540f, l.clickCoords.get(2)[0], 0.01f, "double-click locked X");
        assertNear(1200f, l.clickCoords.get(2)[1], 0.01f, "double-click locked Y");
        pass("testDoubleTapHoldConfigurableClickDelaySingleAndDoubleClick");
    }

    private static void testDoubleTapHoldZeroMsDelaySettingFiresImmediately() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setDoubleTapClickDelayMs(0);

        s.nowMs = 1000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1000, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        s.nowMs = 1040;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1040, new int[]{0}, new float[]{400f}, new float[]{1800f}, 1);
        assertEq(1, l.leftClicks, "0 ms slider setting fires immediately on lift");
        pass("testDoubleTapHoldZeroMsDelaySettingFiresImmediately");
    }

    private static void testEvdevDoubleTapHoldDragFiresZeroPreClicksAndSurvivesCancel() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(400f, 700f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        assertTrue(e.isDoubleTapHoldDrag(), "double-tap-and-hold is default");
        e.setEvdevBridgeAvailable(true);
        e.setSensitivity(1.5f);

        // Tap 1 (buffered for 180 ms default delay!)
        s.nowMs = 1000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1000, new int[]{0}, new float[]{500f}, new float[]{1500f}, 1);
        s.nowMs = 1050;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1050, new int[]{0}, new float[]{501f}, new float[]{1501f}, 1);
        assertEq(0, l.leftClicks, "tap 1 MUST NOT fire click immediately");

        // Tap 2 within 180 ms and HOLDS 160 ms -> activates Evdev live drag with ZERO pre-clicks!
        s.nowMs = 1140;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1140, new int[]{0}, new float[]{502f}, new float[]{1502f}, 1);
        s.advanceTo(1299);
        assertTrue(!l.dragging, "not dragging at 159ms on 2nd tap");
        assertEq(0, l.leftClicks, "still ZERO pre-clicks while holding tap 2");
        s.advanceTo(1300); // 1140 + 160 ms
        assertTrue(l.dragging, "drag 4-way cross active at 160ms");
        assertEq(0, l.leftClicks, "ZERO accidental click fired before starting drag!");
        assertEq(1, l.evdevDragStarts, "ED sent to daemon");
        assertNear(400f, l.lastEvdevDragX, 0.01f, "ED start X");
        assertNear(700f, l.lastEvdevDragY, 0.01f, "ED start Y");
        assertNear(1.5f, l.lastEvdevDragSens, 0.01f, "ED sensitivity passed");

        // 5 ms later, Android 14 InputDispatcher sends ACTION_CANCEL to TouchpadOverlayView!
        s.nowMs = 1305;
        e.onTouchEvent(GestureEngine.ACTION_CANCEL, 0, 1305, new int[0], new float[0], new float[0], 0);
        assertTrue(l.dragging, "MUST stay in 4-way cross drag mode after ACTION_CANCEL!");
        assertTrue(e.isRemoteSessionActive(), "remote session still active");
        assertEq(0, l.evdevCancels, "must NOT cancel daemon on expected ACTION_CANCEL");

        // Daemon streams live cursor coordinates from /dev/input/eventX
        e.onRemoteCursorMoved(490f, 760f);
        assertNear(490f, g.getCursorScreenX(), 0.01f, "cursor tracks remote X");
        assertNear(760f, g.getCursorScreenY(), 0.01f, "cursor tracks remote Y");

        // User lifts finger -> daemon injects ACTION_UP and sends E 520 800
        e.onRemoteDragEnded(520f, 800f);
        assertTrue(!l.dragging, "4-way cross restored to arrow on remote lift");
        assertTrue(!e.isRemoteSessionActive(), "remote session ended");
        assertEq(0, l.leftClicks, "still ZERO stray clicks after drag ends");
        assertNear(520f, g.getCursorScreenX(), 0.01f, "final cursor X");
        assertNear(800f, g.getCursorScreenY(), 0.01f, "final cursor Y");
        assertTrue(l.cursorFinishedCount >= 1, "hole repositioned after drag");
        pass("testEvdevDoubleTapHoldDragFiresZeroPreClicksAndSurvivesCancel");
    }

    private static void testEvdevDragSafetyNetRecoveryOnUnexpectedDown() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(400f, 700f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);
        e.setDoubleTapHoldDrag(false);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{500f}, new float[]{1500f}, 1);
        s.advanceTo(400);
        assertTrue(l.dragging, "drag active");

        // Suppose daemon missed a lift and a brand-new ACTION_DOWN arrives on overlay:
        s.nowMs = 900;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 900, new int[]{0}, new float[]{300f}, new float[]{1200f}, 1);
        assertEq(1, l.evdevCancels, "safety net cancels stale remote session");
        assertTrue(!l.dragging, "safety net restores arrow cursor");
        s.nowMs = 940;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 940, new int[]{0}, new float[]{300f}, new float[]{1200f}, 1);
        assertEq(1, l.leftClicks, "fresh tap works cleanly after recovery");
        pass("testEvdevDragSafetyNetRecoveryOnUnexpectedDown");
    }

    private static void testDoubleTapHoldTapThenImmediatelyMoveCursorFlushesClickOnLift() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(500f, 1000f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);
        e.setSensitivity(1.0f);

        // Tap 1 at (500, 1000), buffered for 180 ms
        s.nowMs = 1000;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1000, new int[]{0}, new float[]{400f}, new float[]{1500f}, 1);
        s.nowMs = 1040;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1040, new int[]{0}, new float[]{400f}, new float[]{1500f}, 1);
        assertEq(0, l.leftClicks, "Tap 1 buffered");

        // Immediately swipe cursor away within 80 ms
        s.nowMs = 1120;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1120, new int[]{0}, new float[]{400f}, new float[]{1500f}, 1);
        s.nowMs = 1160;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 1160, new int[]{0}, new float[]{460f}, new float[]{1500f}, 1);
        assertTrue(!l.dragging, "must NOT trigger drag when swiping away");
        assertEq(0, l.leftClicks, "must NOT inject click mid-swipe (would cancel finger on Android 14)");
        s.nowMs = 1200;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 1200, new int[]{0}, new float[]{510f}, new float[]{1500f}, 1);
        assertNear(550f, g.getCursorScreenX(), 0.01f, "cursor moves normally");

        // Lift finger -> deferred Tap 1 flushes at original (500, 1000) without moving cursor back!
        s.nowMs = 1240;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1240, new int[]{0}, new float[]{510f}, new float[]{1500f}, 1);
        assertEq(1, l.leftClicks, "buffered Tap 1 flushed cleanly on lift");
        assertNear(500f, l.clickCoords.get(0)[0], 0.01f, "flushed at original Tap 1 X");
        assertNear(1000f, l.clickCoords.get(0)[1], 0.01f, "flushed at original Tap 1 Y");
        assertNear(550f, g.getCursorScreenX(), 0.01f, "cursor remains at new position");
        pass("testDoubleTapHoldTapThenImmediatelyMoveCursorFlushesClickOnLift");
    }

    private static void testRestingSingleFingerDoesNotDragInDefaultMode() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1500f}, 1);
        s.advanceTo(1000);
        assertTrue(!l.dragging, "resting 1 finger does not drag in default mode");
        pass("testRestingSingleFingerDoesNotDragInDefaultMode");
    }

    private static void testSingleHoldOptionalEvdevDragMode() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(400f, 700f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setDoubleTapHoldDrag(false);
        e.setEvdevBridgeAvailable(true);
        e.setSensitivity(1.0f);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{500f}, new float[]{1500f}, 1);
        s.advanceTo(400);
        assertTrue(l.dragging, "single-hold activates drag at 300ms");
        assertEq(1, l.evdevDragStarts, "ED sent");
        e.onRemoteDragEnded(450f, 750f);
        assertTrue(!l.dragging, "drag ended cleanly");
        pass("testSingleHoldOptionalEvdevDragMode");
    }

    private static void testDragWithoutBridgeNotifiesUser() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(false);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1500f}, 1);
        s.nowMs = 140;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 140, new int[]{0}, new float[]{300f}, new float[]{1500f}, 1);
        s.nowMs = 200;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 200, new int[]{0}, new float[]{300f}, new float[]{1500f}, 1);
        s.advanceTo(360);
        assertTrue(l.dragging, "drag cross visual shown");
        assertEq(1, l.dragRequiresBridgeCount, "informs user live drag needs V5 bridge");
        pass("testDragWithoutBridgeNotifiesUser");
    }

    private static void testHoldCancelledWhenMovedBeyond12dpInSingleHoldMode() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setDoubleTapHoldDrag(false);
        e.setEvdevBridgeAvailable(true);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{300f}, 1);
        s.nowMs = 200;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 200, new int[]{0}, new float[]{340f}, new float[]{300f}, 1);
        s.advanceTo(500);
        assertTrue(!l.dragging, "single-hold cancelled when moved > 12dp");
        pass("testHoldCancelledWhenMovedBeyond12dpInSingleHoldMode");
    }

    private static void testEvdevLiveVerticalScrollSurvivesActionCancel() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);
        e.setScrollSpeed(1.5f);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1200f}, 1);
        s.nowMs = 108;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 108,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{1200f, 1200f}, 2);
        // Move 30 px (> 8 dp = 24 px) -> triggers ES immediately!
        s.nowMs = 124;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 124,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{1170f, 1170f}, 2);

        assertEq(1, l.evdevScrollStarts, "ES sent to daemon on axis lock");
        assertTrue(!l.lastEvdevScrollHoriz, "vertical scroll");
        assertNear(1.5f, l.lastEvdevScrollSpeed, 0.01f, "speed forwarded");
        assertNear(-45f, l.lastEvdevScrollInitDy, 0.01f, "initial -30 * 1.5x delta forwarded");

        // Android 14 InputDispatcher cancels TouchpadOverlayView when daemon injects ACTION_DOWN!
        s.nowMs = 130;
        e.onTouchEvent(GestureEngine.ACTION_CANCEL, 0, 130, new int[0], new float[0], new float[0], 0);
        assertTrue(e.isRemoteSessionActive(), "scroll stays active across ACTION_CANCEL");
        assertEq(0, l.evdevCancels, "must NOT cancel daemon scroll on ACTION_CANCEL");

        // Daemon notifies SE when a finger lifts
        e.onRemoteScrollEnded();
        assertTrue(!e.isRemoteSessionActive(), "returned to IDLE after SE");
        assertEq(0, l.rightClicks, "no accidental right-click");
        assertEq(0, l.gestureScrollCount, "no duplicate fallback scroll");
        pass("testEvdevLiveVerticalScrollSurvivesActionCancel");
    }

    private static void testEvdevLiveHorizontalInvertedScroll() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);
        e.setScrollSpeed(1.0f);
        e.setInvertScroll(true);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1200f}, 1);
        s.nowMs = 110;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 110,
                new int[]{0, 1}, new float[]{300f, 300f}, new float[]{1200f, 1350f}, 2);
        s.nowMs = 130;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 130,
                new int[]{0, 1}, new float[]{400f, 400f}, new float[]{1200f, 1350f}, 2);

        assertEq(1, l.evdevScrollStarts, "horizontal ES started");
        assertTrue(l.lastEvdevScrollHoriz, "horizontal axis locked");
        assertTrue(l.lastEvdevScrollInvert, "invert flag passed");
        assertNear(-100f, l.lastEvdevScrollInitDx, 0.01f, "inverted initDx");
        assertNear(0f, l.lastEvdevScrollInitDy, 0.01f, "initDy zeroed");
        e.onRemoteScrollEnded();
        assertTrue(!e.isRemoteSessionActive(), "scroll ended");
        pass("testEvdevLiveHorizontalInvertedScroll");
    }

    private static void testFallbackA11yScrollSpeedRegulator() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(false);
        e.setA11yLiveHybridScroll(true);
        e.setScrollSpeed(1.0f);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1200f}, 1);
        s.nowMs = 110;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 110,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{1200f, 1200f}, 2);
        s.nowMs = 150;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 150,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{1000f, 1000f}, 2);
        assertEq(0, l.a11yLiveScrollSteps, "calm 130dp threshold");
        s.nowMs = 190;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 190,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{800f, 800f}, 2);
        assertEq(1, l.a11yLiveScrollSteps, "1 step at 130dp");
        pass("testFallbackA11yScrollSpeedRegulator");
    }

    private static void testFallbackExactGestureScrollWithSpeedRegulator() {
        GeometryState g = createDefaultGeometry();
        g.setCursorScreen(540f, 1200f);
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(false);
        e.setA11yLiveHybridScroll(false);
        e.setScrollSpeed(0.5f);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{1000f}, 1);
        s.nowMs = 110;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 110,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{1000f, 1000f}, 2);
        s.nowMs = 180;
        e.onTouchEvent(GestureEngine.ACTION_MOVE, 0, 180,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{700f, 700f}, 2);
        s.nowMs = 210;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_UP, 1, 210,
                new int[]{0, 1}, new float[]{300f, 450f}, new float[]{700f, 700f}, 2);
        s.nowMs = 230;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 230, new int[]{0}, new float[]{300f}, new float[]{700f}, 1);

        assertEq(1, l.gestureScrollCount, "fallback scroll emitted");
        assertNear(-150f, l.lastScrollEndY - l.lastScrollStartY, 0.01f, "scaled by 0.5x");
        pass("testFallbackExactGestureScrollWithSpeedRegulator");
    }

    private static void testTwoFingerStationaryRightClick() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{600f}, 1);
        s.nowMs = 115;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 115,
                new int[]{0, 1}, new float[]{300f, 420f}, new float[]{600f, 600f}, 2);
        s.nowMs = 220;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_UP, 1, 220,
                new int[]{0, 1}, new float[]{302f, 420f}, new float[]{601f, 600f}, 2);
        s.nowMs = 240;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 240, new int[]{0}, new float[]{302f}, new float[]{601f}, 1);

        assertEq(1, l.rightClicks, "two fingers stationary emits right click");
        pass("testTwoFingerStationaryRightClick");
    }

    private static void testLongPressRightClickInDoubleTapHoldMode() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);
        e.setEvdevBridgeAvailable(true);
        e.setRightClickLongPress(true);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{300f}, new float[]{300f}, 1);
        s.advanceTo(700);
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 700, new int[]{0}, new float[]{301f}, new float[]{301f}, 1);

        assertEq(1, l.rightClicks, "1-finger long-press right click works cleanly");
        assertEq(0, l.evdevDragStarts, "no drag conflict");
        pass("testLongPressRightClickInDoubleTapHoldMode");
    }

    private static void testThreeFingerDeactivate() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);

        s.nowMs = 100;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 100, new int[]{0}, new float[]{200f}, new float[]{500f}, 1);
        s.nowMs = 120;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 1, 120,
                new int[]{0, 1}, new float[]{200f, 350f}, new float[]{500f, 500f}, 2);
        s.nowMs = 140;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_DOWN, 2, 140,
                new int[]{0, 1, 2}, new float[]{200f, 350f, 500f}, new float[]{500f, 500f, 500f}, 3);
        s.nowMs = 260;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_UP, 2, 260,
                new int[]{0, 1, 2}, new float[]{205f, 354f, 503f}, new float[]{502f, 501f, 500f}, 3);
        s.nowMs = 280;
        e.onTouchEvent(GestureEngine.ACTION_POINTER_UP, 1, 280,
                new int[]{0, 1}, new float[]{205f, 354f}, new float[]{502f, 501f}, 2);
        s.nowMs = 300;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 300,
                new int[]{0}, new float[]{205f}, new float[]{502f}, 1);

        assertEq(1, l.threeFingerDeactivates, "3-finger tap deactivates touchpad");
        pass("testThreeFingerDeactivate");
    }

    private static void testSyntheticTouchSelfLoopGuard() {
        GeometryState g = createDefaultGeometry();
        FakeScheduler s = new FakeScheduler();
        RecordingListener l = new RecordingListener();
        GestureEngine e = new GestureEngine(g, s, l);

        e.armSyntheticGuard(500f, 900f, 1000L);
        s.nowMs = 1020;
        e.onTouchEvent(GestureEngine.ACTION_DOWN, 0, 1020, new int[]{0}, new float[]{500f}, new float[]{900f}, 1);
        s.nowMs = 1045;
        e.onTouchEvent(GestureEngine.ACTION_UP, 0, 1045, new int[]{0}, new float[]{500f}, new float[]{900f}, 1);

        assertEq(0, l.leftClicks, "zero self-click loop");
        assertEq(1, l.syntheticIntercepts, "interception caught");
        assertEq(1, l.suppressedSyntheticEnded, "replay triggered");
        pass("testSyntheticTouchSelfLoopGuard");
    }

    // ---- EvdevTouchTracker unit tests ----

    private static void testEvdevParseGeteventPXiaomiMultiDevice() {
        String sample = ""
                + "add device 1: /dev/input/event0\n"
                + "  name:     \"qpnp_pon\"\n"
                + "  events:\n"
                + "    KEY (0001): 0074\n"
                + "add device 2: /dev/input/event3\n"
                + "  name:     \"goodix_fp\"\n"
                + "  events:\n"
                + "    ABS (0003): 0035  : value 0, min 0, max 500, fuzz 0, flat 0, resolution 0\n"
                + "                0036  : value 0, min 0, max 500, fuzz 0, flat 0, resolution 0\n"
                + "add device 3: /dev/input/event4\n"
                + "  name:     \"fts_ts\"\n"
                + "  events:\n"
                + "    KEY (0001): 014a\n"
                + "    ABS (0003): 002f  : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0\n"
                + "                0035  : value 0, min 0, max 10799, fuzz 0, flat 0, resolution 0\n"
                + "                0036  : value 0, min 0, max 23999, fuzz 0, flat 0, resolution 0\n"
                + "                0039  : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0\n"
                + "  input props:\n"
                + "    INPUT_PROP_DIRECT\n";

        EvdevTouchTracker.DeviceSpec spec = EvdevTouchTracker.parseGeteventP(sample);
        assertTrue(spec != null, "found touchscreen");
        assertTrue("/dev/input/event4".equals(spec.path), "selected fts_ts over goodix_fp");
        assertTrue("fts_ts".equals(spec.name), "parsed name");
        assertEq(0, spec.minX, "minX");
        assertEq(10799, spec.maxX, "maxX");
        assertEq(0, spec.minY, "minY");
        assertEq(23999, spec.maxY, "maxY");
        assertTrue(spec.hasDirectProp, "detected INPUT_PROP_DIRECT");
        pass("testEvdevParseGeteventPXiaomiMultiDevice");
    }

    private static void testEvdevBinary64And32BitProtocolBTracking() {
        EvdevTouchTracker.DeviceSpec spec = new EvdevTouchTracker.DeviceSpec(
                "/dev/input/event4", "fts_ts", 0, 1080, 0, 2400, true, 3500);
        EvdevTouchTracker tracker = new EvdevTouchTracker(spec);

        // Finger 0 touches down on slot 0 (64-bit 24-byte records)
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 0), "slot 0");
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, 42), "id 42");
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 500), "x=500");
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 1000), "y=1000");
        assertTrue(feedRaw(tracker, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0), "syn report");
        assertEq(1, tracker.getActiveCount(), "1 finger down");
        assertEq(0, tracker.findFirstActiveSlot(), "slot 0 active");
        assertEq(500, tracker.getSlotX(0), "slot 0 X");
        assertEq(1000, tracker.getSlotY(0), "slot 0 Y");

        // Finger 1 touches down on slot 1 (test 32-bit 16-byte record path too!)
        assertTrue(!feedRaw(tracker, 16, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 1), "slot 1");
        assertTrue(!feedRaw(tracker, 16, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, 43), "id 43");
        assertTrue(!feedRaw(tracker, 16, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 700), "x=700");
        assertTrue(!feedRaw(tracker, 16, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 1200), "y=1200");
        assertTrue(feedRaw(tracker, 16, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0), "syn report 2");
        assertEq(2, tracker.getActiveCount(), "2 fingers down");

        int[] slots = new int[4];
        assertEq(2, tracker.findActiveSlots(slots, 2), "found 2 active slots");
        assertEq(0, slots[0], "first slot 0");
        assertEq(1, slots[1], "second slot 1");

        // Finger 1 lifts (TRACKING_ID = -1)
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 1), "slot 1 lift");
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, -1), "id -1");
        assertTrue(feedRaw(tracker, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0), "syn report lift");
        assertEq(1, tracker.getActiveCount(), "1 finger remaining");
        assertTrue(!tracker.isSlotActive(1), "slot 1 lifted");
        assertTrue(tracker.isSlotActive(0), "slot 0 still down");

        // BTN_TOUCH = 0 clears all slots cleanly
        assertTrue(!feedRaw(tracker, 24, EvdevTouchTracker.EV_KEY, EvdevTouchTracker.BTN_TOUCH, 0), "btn_touch 0");
        assertTrue(feedRaw(tracker, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0), "syn report all up");
        assertEq(0, tracker.getActiveCount(), "0 fingers after BTN_TOUCH=0");
        pass("testEvdevBinary64And32BitProtocolBTracking");
    }

    private static void testEvdevRotationDeltaTransformsAllFourOrientations() {
        // High-res 10x Xiaomi digitizer: 0..10800 x 0..24000 on 1080x2400 screen
        EvdevTouchTracker.DeviceSpec spec = new EvdevTouchTracker.DeviceSpec(
                "/dev/input/event4", "fts_ts", 0, 10800, 0, 24000, true, 3500);
        EvdevTouchTracker tracker = new EvdevTouchTracker(spec);
        float[] out = new float[2];

        // ROTATION_0 (portrait 1080x2400): +1000 rawX -> +100 px X, +2000 rawY -> +200 px Y
        tracker.rawDeltaToScreenDelta(1000f, 2000f, 1080, 2400, 0, out);
        assertNear(100f, out[0], 0.1f, "ROT_0 dx");
        assertNear(200f, out[1], 0.1f, "ROT_0 dy");

        // ROTATION_90 (landscape 2400x1080, top on left): +natY -> +screenX, +natX -> -screenY
        tracker.rawDeltaToScreenDelta(1000f, 2000f, 2400, 1080, 1, out);
        assertNear(200f, out[0], 0.1f, "ROT_90 dx");
        assertNear(-100f, out[1], 0.1f, "ROT_90 dy");

        // ROTATION_180 (portrait 1080x2400 upside down): inverted X and Y
        tracker.rawDeltaToScreenDelta(1000f, 2000f, 1080, 2400, 2, out);
        assertNear(-100f, out[0], 0.1f, "ROT_180 dx");
        assertNear(-200f, out[1], 0.1f, "ROT_180 dy");

        // ROTATION_270 (landscape 2400x1080, top on right): +natY -> -screenX, +natX -> +screenY
        tracker.rawDeltaToScreenDelta(1000f, 2000f, 2400, 1080, 3, out);
        assertNear(-200f, out[0], 0.1f, "ROT_270 dx");
        assertNear(100f, out[1], 0.1f, "ROT_270 dy");
        pass("testEvdevRotationDeltaTransformsAllFourOrientations");
    }

    // ---- LandscapeAutoController & BridgeAuthUtil v3.6.0 tests ----

    private static void testLandscapeAutoKeepsManuallyEnabledPortraitActive() {
        LandscapeAutoController c = new LandscapeAutoController();
        c.initialize(LandscapeAutoController.ORIENTATION_PORTRAIT);

        // User manually turned touchpad ON in portrait while auto-landscape is also ON
        c.onManualToggle(true);
        boolean enabled = true;

        // Rotate to landscape (90° or 270°) -> already enabled, so NO_CHANGE and NOT auto-owned
        LandscapeAutoController.Decision d1 = c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_LANDSCAPE, true, enabled);
        assertTrue(d1 == LandscapeAutoController.Decision.NO_CHANGE, "stays enabled entering landscape");
        assertTrue(!c.isEnabledByAutoLandscape(), "must NOT mark as auto-enabled when already ON");

        // Rotate back to portrait -> MUST keep portrait touchpad ON!
        LandscapeAutoController.Decision d2 = c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_PORTRAIT, true, enabled);
        assertTrue(d2 == LandscapeAutoController.Decision.NO_CHANGE, "keeps manually enabled portrait ON");
        pass("testLandscapeAutoKeepsManuallyEnabledPortraitActive");
    }

    private static void testLandscapeAutoEnablesAndDisablesWhenPortraitWasOff() {
        LandscapeAutoController c = new LandscapeAutoController();
        c.initialize(LandscapeAutoController.ORIENTATION_PORTRAIT);

        // Touchpad is OFF in portrait, auto-landscape is ON
        boolean enabled = false;

        // Rotate to landscape -> auto ENABLE
        LandscapeAutoController.Decision d1 = c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_LANDSCAPE, true, enabled);
        assertTrue(d1 == LandscapeAutoController.Decision.ENABLE, "auto-enables in landscape");
        assertTrue(c.isEnabledByAutoLandscape(), "recorded as auto-enabled");
        enabled = true;

        // Repeated landscape re-eval (e.g. 90° -> 270° flip) -> stays auto-enabled
        LandscapeAutoController.Decision dFlip = c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_LANDSCAPE, true, enabled);
        assertTrue(dFlip == LandscapeAutoController.Decision.NO_CHANGE, "90->270 flip is NO_CHANGE");
        assertTrue(c.isEnabledByAutoLandscape(), "auto-enabled flag preserved across 90->270 flip");

        // Rotate back to portrait -> auto DISABLE
        LandscapeAutoController.Decision d2 = c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_PORTRAIT, true, enabled);
        assertTrue(d2 == LandscapeAutoController.Decision.DISABLE, "auto-disables returning to portrait");
        assertTrue(!c.isEnabledByAutoLandscape(), "auto-enabled flag cleared");
        pass("testLandscapeAutoEnablesAndDisablesWhenPortraitWasOff");
    }

    private static void testLandscapeAutoManualToggleAndPrefDisableBehavior() {
        LandscapeAutoController c = new LandscapeAutoController();
        c.initialize(LandscapeAutoController.ORIENTATION_PORTRAIT);

        // Enter landscape -> auto ENABLE
        assertTrue(c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_LANDSCAPE, true, false)
                == LandscapeAutoController.Decision.ENABLE, "auto-enables first time");

        // User manually turns touchpad OFF while in landscape (e.g. 3-finger deactivate)
        c.onManualToggle(false);
        assertTrue(!c.isEnabledByAutoLandscape(), "manual off clears auto flag");

        // Return to portrait -> NO_CHANGE (already off)
        assertTrue(c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_PORTRAIT, true, false)
                == LandscapeAutoController.Decision.NO_CHANGE, "portrait remains off");

        // Enter landscape again -> auto ENABLE resumes
        assertTrue(c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_LANDSCAPE, true, false)
                == LandscapeAutoController.Decision.ENABLE, "auto-enables again on next landscape");

        // User turns auto-landscape setting OFF while still in landscape -> returning to portrait keeps ON
        c.onAutoLandscapePrefChanged(false);
        assertTrue(!c.isEnabledByAutoLandscape(), "disabling pref clears auto flag");
        assertTrue(c.onOrientationEvaluated(
                LandscapeAutoController.ORIENTATION_PORTRAIT, false, true)
                == LandscapeAutoController.Decision.NO_CHANGE, "does not disable when auto-landscape pref is OFF");
        pass("testLandscapeAutoManualToggleAndPrefDisableBehavior");
    }

    private static void testBridgeAuthUtilTokenGenerationAndValidation() {
        String t1 = BridgeAuthUtil.generateToken();
        String t2 = BridgeAuthUtil.generateToken();
        assertEq(BridgeAuthUtil.TOKEN_HEX_LENGTH, t1.length(), "token is 64 hex chars (256-bit)");
        assertTrue(BridgeAuthUtil.isValidTokenFormat(t1), "t1 valid hex format");
        assertTrue(BridgeAuthUtil.isValidTokenFormat(t2), "t2 valid hex format");
        assertTrue(!t1.equals(t2), "consecutive tokens must be distinct");

        assertTrue(BridgeAuthUtil.constantTimeEquals(t1, new String(t1.toCharArray())), "identical token matches");
        assertTrue(!BridgeAuthUtil.constantTimeEquals(t1, t2), "different token rejected");

        // Single-char tamper rejected
        char flipped = (t1.charAt(63) == '0') ? '1' : '0';
        String tampered = t1.substring(0, 63) + flipped;
        assertTrue(!BridgeAuthUtil.constantTimeEquals(t1, tampered), "single-char tampered token rejected");

        // Malformed inputs rejected
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(null), "null rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(""), "empty rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat("-"), "placeholder rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(t1.toUpperCase()), "uppercase hex rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(t1.substring(0, 63)), "short token rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(t1 + "0"), "long token rejected");
        assertTrue(!BridgeAuthUtil.isValidTokenFormat(t1.substring(0, 63) + "g"), "non-hex rejected");
        assertTrue(!BridgeAuthUtil.constantTimeEquals(t1, null), "null candidate rejected");
        assertTrue(!BridgeAuthUtil.constantTimeEquals(t1, "-"), "placeholder candidate rejected");
        pass("testBridgeAuthUtilTokenGenerationAndValidation");
    }

    private static void testBridgeAuthMutualHmacChallengeResponse() {
        String token = BridgeAuthUtil.generateToken();
        String otherToken = BridgeAuthUtil.generateToken();
        String serverNonce = BridgeAuthUtil.generateNonce();
        String clientNonce = BridgeAuthUtil.generateNonce();

        assertEq(BridgeAuthUtil.NONCE_HEX_LENGTH, serverNonce.length(), "nonce is 32 hex chars (128-bit)");
        assertTrue(BridgeAuthUtil.isValidNonceFormat(serverNonce), "server nonce valid");
        assertTrue(BridgeAuthUtil.isValidNonceFormat(clientNonce), "client nonce valid");
        assertTrue(!serverNonce.equals(clientNonce), "consecutive nonces distinct");

        String clientProof = BridgeAuthUtil.computeClientProof(token, serverNonce, clientNonce);
        String serverProof = BridgeAuthUtil.computeServerProof(token, serverNonce, clientNonce);
        assertTrue(BridgeAuthUtil.isValidMacFormat(clientProof), "client proof is 64-hex HMAC-SHA256");
        assertTrue(BridgeAuthUtil.isValidMacFormat(serverProof), "server proof is 64-hex HMAC-SHA256");
        assertTrue(!clientProof.equals(serverProof), "domain separation: client proof != server proof");

        // Valid mutual verification
        assertTrue(BridgeAuthUtil.verifyClientProof(token, serverNonce, clientNonce, clientProof),
                "valid client proof accepted");
        assertTrue(BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, serverProof),
                "valid server proof accepted");

        // Anti-reflection: client proof cannot spoof server proof and vice versa
        assertTrue(!BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, clientProof),
                "client proof rejected as server proof");
        assertTrue(!BridgeAuthUtil.verifyClientProof(token, serverNonce, clientNonce, serverProof),
                "server proof rejected as client proof");

        // Wrong token (rogue client / rogue server)
        assertTrue(!BridgeAuthUtil.verifyClientProof(otherToken, serverNonce, clientNonce, clientProof),
                "wrong token rejected on server");
        assertTrue(!BridgeAuthUtil.verifyServerProof(otherToken, serverNonce, clientNonce, serverProof),
                "rogue server rejected on client");

        // Replay / swapped nonces / tampered MAC rejected
        assertTrue(!BridgeAuthUtil.verifyClientProof(token, clientNonce, serverNonce, clientProof),
                "swapped nonces rejected");
        char flipped = (serverProof.charAt(0) == 'a') ? 'b' : 'a';
        String tamperedServerProof = flipped + serverProof.substring(1);
        assertTrue(!BridgeAuthUtil.verifyServerProof(token, serverNonce, clientNonce, tamperedServerProof),
                "tampered server proof rejected");
        assertTrue(BridgeAuthUtil.computeClientProof("-", serverNonce, clientNonce) == null,
                "invalid token produces null proof");
        assertTrue(BridgeAuthUtil.computeClientProof(token, "bad", clientNonce) == null,
                "invalid nonce produces null proof");
        pass("testBridgeAuthMutualHmacChallengeResponse");
    }

    private static void testBridgeAuthBoundedLineReaderPreventsOomDos() {
        try {
            // Sequential lines with \n and \r\n + clean EOF
            byte[] data = "CHAL 0123456789abcdef0123456789abcdef\r\nPING\n".getBytes(StandardCharsets.UTF_8);
            ByteArrayInputStream in = new ByteArrayInputStream(data);
            String l1 = BridgeAuthUtil.readBoundedLine(in, 64);
            String l2 = BridgeAuthUtil.readBoundedLine(in, 64);
            String l3 = BridgeAuthUtil.readBoundedLine(in, 64);
            assertTrue("CHAL 0123456789abcdef0123456789abcdef".equals(l1), "CRLF stripped properly");
            assertTrue("PING".equals(l2), "second line read properly");
            assertTrue(l3 == null, "EOF returns null");

            // Exact boundary accepted
            byte[] exact = "12345678\n".getBytes(StandardCharsets.UTF_8);
            String exactLine = BridgeAuthUtil.readBoundedLine(new ByteArrayInputStream(exact), 8);
            assertTrue("12345678".equals(exactLine), "exact maxBytes line accepted");

            // Oversized payload without newline throws LineTooLongException immediately
            byte[] flood = new byte[512];
            for (int i = 0; i < flood.length; i++) {
                flood[i] = 'A';
            }
            boolean threw = false;
            try {
                BridgeAuthUtil.readBoundedLine(new ByteArrayInputStream(flood), 256);
            } catch (BridgeAuthUtil.LineTooLongException expected) {
                threw = true;
            }
            assertTrue(threw, "oversized line without newline rejected with LineTooLongException");
        } catch (IOException e) {
            throw new AssertionError("Unexpected IOException: " + e);
        }
        pass("testBridgeAuthBoundedLineReaderPreventsOomDos");
    }

    private static void testDiagRingBufferCapAndVerboseGating() {
        Diag.clear();
        Diag.setVerbose(false);
        assertEq(0, Diag.size(), "starts empty");

        // Verbose events ignored when verbose is off
        Diag.verbose("Test", "should-not-appear");
        assertEq(0, Diag.size(), "verbose skipped by default");

        // Errors & normal logs always recorded
        Diag.log("Service", "connected");
        Diag.error("Overlay", "addView failed", new IllegalStateException("window token invalid"));
        assertEq(2, Diag.size(), "log + error recorded");
        String dump = Diag.dump();
        assertTrue(dump.contains("I/Service: connected"), "info entry present");
        assertTrue(dump.contains("E/Overlay: addView failed [IllegalStateException: window token invalid]"),
                "error entry includes exception class & message");

        // Verbose opt-in works
        Diag.setVerbose(true);
        Diag.verbose("BridgeClient", "malformed event");
        assertEq(3, Diag.size(), "verbose recorded when enabled");
        assertTrue(Diag.dump().contains("V/BridgeClient: malformed event"), "verbose entry present");
        Diag.setVerbose(false);

        // Control chars & newlines are sanitized so every event stays single-line
        Diag.clear();
        Diag.error("Bad\nTag\r\t", "line1\nline2\u0007\t" + "x".repeat(220),
                new IllegalArgumentException("err\nline2"));
        String sanitized = Diag.dump();
        assertEq(1, sanitized.split("\n").length, "sanitized event remains single-line");
        assertTrue(sanitized.contains("E/Bad Tag: line1 line2"), "tag and message newlines flattened");
        assertTrue(sanitized.contains("..."), "long message truncated");
        assertTrue(sanitized.contains("[IllegalArgumentException: err line2]"),
                "exception message newlines flattened");

        // Ring buffer caps strictly at Diag.MAX_ENTRIES (200) keeping newest entries & tracking evictions
        Diag.clear();
        assertEq(0, Diag.getDroppedCount(), "dropped count resets on clear");
        for (int i = 0; i < Diag.MAX_ENTRIES + 35; i++) {
            Diag.log("Ring", "entry-" + i);
        }
        assertEq(Diag.MAX_ENTRIES, Diag.size(), "ring buffer capped at 200");
        assertEq(35, Diag.getDroppedCount(), "evicted event count tracked accurately");
        String full = Diag.dump();
        assertTrue(full.startsWith("... (35 older event(s) evicted)\n"),
                "full dump includes eviction header");
        assertTrue(!full.contains("entry-0\n"), "oldest entries evicted");
        assertTrue(full.contains("entry-35"), "first retained entry present");
        assertTrue(full.contains("entry-" + (Diag.MAX_ENTRIES + 34)), "newest entry present");
        String tail = Diag.dumpTail(3);
        assertEq(3, tail.split("\n").length, "dumpTail returns exact requested line count");
        Diag.clear();
        pass("testDiagRingBufferCapAndVerboseGating");
    }

    private static void testTouchpadSessionStateLifecycleKeyboardNotificationAndTile() {
        TouchpadSessionState st = new TouchpadSessionState();

        // Before service connects
        assertTrue(!st.isServiceConnected(), "initially disconnected");
        assertTrue(st.isOverlayHidden(), "overlay hidden before connect");
        assertTrue(st.getNotificationState() == TouchpadSessionState.NotificationState.HIDDEN,
                "notification hidden before connect");
        assertTrue(st.getTileState() == TouchpadSessionState.TileState.SETUP,
                "tile shows SETUP before connect");

        // Connect with touchpad disabled
        st.onServiceConnected(false, true);
        assertTrue(st.isServiceConnected(), "service connected");
        assertTrue(st.isOverlayHidden(), "overlay hidden while disabled");
        assertTrue(st.getTileState() == TouchpadSessionState.TileState.INACTIVE,
                "tile INACTIVE while disabled");
        assertTrue(st.computeNextStateForQuickSettingsToggle(), "QS tap enables when disabled");

        // Enable touchpad
        st.setTouchpadActive(true);
        assertTrue(!st.isOverlayHidden(), "overlay visible when enabled");
        assertTrue(st.isPadReady(true), "pad ready when attached & active");
        assertTrue(!st.isPadReady(false), "pad not ready when detached");
        assertTrue(st.getNotificationState() == TouchpadSessionState.NotificationState.ACTIVE,
                "notification ACTIVE");
        assertTrue(st.getTileState() == TouchpadSessionState.TileState.ACTIVE,
                "tile ACTIVE");
        assertTrue(!st.computeNextStateForQuickSettingsToggle(), "QS tap disables when active");

        // Keyboard opens -> pauses overlay & notification
        assertTrue(st.onKeyboardVisibilityObserved(true), "IME open transitions state");
        assertTrue(!st.onKeyboardVisibilityObserved(true), "duplicate IME open is no-op");
        assertTrue(st.isOverlayHidden(), "overlay hidden during keyboard pause");
        assertTrue(st.getNotificationState() == TouchpadSessionState.NotificationState.PAUSED_KEYBOARD,
                "notification PAUSED_KEYBOARD");

        // Disabling "pause with keyboard" pref while IME is open clears pause immediately
        assertTrue(st.onPauseOnKeyboardPrefChanged(false), "disabling pref clears keyboard pause");
        assertTrue(!st.isOverlayHidden(), "overlay restored after disabling keyboard pause pref");
        assertTrue(!st.onKeyboardVisibilityObserved(true), "IME open ignored when pref is OFF");
        st.onPauseOnKeyboardPrefChanged(true);

        // User pauses from notification -> PAUSED_USER, tile becomes INACTIVE, QS tap re-enables
        assertTrue(!st.togglePauseFromNotification(), "pausing active touchpad does not flip pref");
        assertTrue(st.isPausedByUser(), "pausedByUser set");
        assertTrue(st.isOverlayHidden(), "overlay hidden while paused by user");
        assertTrue(st.getNotificationState() == TouchpadSessionState.NotificationState.PAUSED_USER,
                "notification PAUSED_USER");
        assertTrue(st.getTileState() == TouchpadSessionState.TileState.INACTIVE,
                "tile INACTIVE while paused by user");
        assertTrue(st.computeNextStateForQuickSettingsToggle(),
                "QS tap resumes/re-enables when paused by user");

        // Resume from notification
        assertTrue(!st.togglePauseFromNotification(), "resuming from user pause");
        assertTrue(!st.isPausedByUser() && !st.isOverlayHidden(), "active again after resume");

        // Bridge mode transition
        assertTrue(st.onEvdevConnectedChanged(true), "bridge switches to MOUSE_BRIDGE");
        assertTrue(st.getInjectionMode() == InjectionMode.MOUSE_BRIDGE, "mode is MOUSE_BRIDGE");
        assertTrue(st.onEvdevConnectedChanged(false), "bridge falls back to SPLIT_HOLE");
        assertTrue(st.getInjectionMode() == InjectionMode.SPLIT_HOLE, "mode is SPLIT_HOLE");

        // Disconnect resets cleanly
        st.onServiceDisconnected();
        assertTrue(st.isOverlayHidden(), "hidden on disconnect");
        assertTrue(st.getTileState() == TouchpadSessionState.TileState.SETUP,
                "tile returns to SETUP on disconnect");
        pass("testTouchpadSessionStateLifecycleKeyboardNotificationAndTile");
    }

    private static void testSettingsUiModelConversionsAndEngineCardStates() {
        // Sensitivity round-trip and clamping (0.3x .. 5.0x)
        assertNear(0.3f, SettingsUiModel.progressToSensitivity(-10), 0.001f, "sensitivity lower clamp");
        assertNear(0.3f, SettingsUiModel.progressToSensitivity(0), 0.001f, "sensitivity min");
        assertNear(1.6f, SettingsUiModel.progressToSensitivity(13), 0.001f, "sensitivity default");
        assertNear(5.0f, SettingsUiModel.progressToSensitivity(47), 0.001f, "sensitivity max");
        assertNear(5.0f, SettingsUiModel.progressToSensitivity(999), 0.001f, "sensitivity upper clamp");
        assertEq(0, SettingsUiModel.sensitivityToProgress(0.0f), "sensitivity progress lower clamp");
        assertEq(13, SettingsUiModel.sensitivityToProgress(1.6f), "sensitivity progress default");
        assertEq(47, SettingsUiModel.sensitivityToProgress(9.9f), "sensitivity progress upper clamp");
        assertEq(13, SettingsUiModel.sensitivityToProgress(Float.NaN), "sensitivity NaN falls back to default");

        // Scroll speed round-trip and clamping (0.2x .. 3.0x)
        assertNear(0.2f, SettingsUiModel.progressToScrollSpeed(-5), 0.001f, "scroll lower clamp");
        assertNear(1.0f, SettingsUiModel.progressToScrollSpeed(8), 0.001f, "scroll default");
        assertNear(3.0f, SettingsUiModel.progressToScrollSpeed(28), 0.001f, "scroll max");
        assertNear(3.0f, SettingsUiModel.progressToScrollSpeed(100), 0.001f, "scroll upper clamp");
        assertEq(8, SettingsUiModel.scrollSpeedToProgress(1.0f), "scroll progress default");
        assertEq(8, SettingsUiModel.scrollSpeedToProgress(Float.POSITIVE_INFINITY), "scroll Infinity default");

        // Margin dp round-trip and clamping (4 .. 80 dp)
        assertEq(4, SettingsUiModel.progressToMarginDp(-2), "margin lower clamp");
        assertEq(24, SettingsUiModel.progressToMarginDp(20), "margin default");
        assertEq(80, SettingsUiModel.progressToMarginDp(999), "margin upper clamp");
        assertEq(0, SettingsUiModel.marginDpToProgress(0), "margin progress lower clamp");
        assertEq(20, SettingsUiModel.marginDpToProgress(24), "margin progress default");
        assertEq(76, SettingsUiModel.marginDpToProgress(200), "margin progress upper clamp");

        // Double-tap click delay round-trip and clamping (0 .. 350 ms, step 10)
        assertEq(0, SettingsUiModel.progressToDoubleTapDelayMs(-1), "delay lower clamp");
        assertEq(180, SettingsUiModel.progressToDoubleTapDelayMs(18), "delay default");
        assertEq(350, SettingsUiModel.progressToDoubleTapDelayMs(35), "delay max");
        assertEq(350, SettingsUiModel.progressToDoubleTapDelayMs(99), "delay upper clamp");
        assertEq(18, SettingsUiModel.doubleTapDelayMsToProgress(180), "delay progress default");
        assertEq(0, SettingsUiModel.doubleTapDelayMsToProgress(-50), "delay progress lower clamp");
        assertEq(35, SettingsUiModel.doubleTapDelayMsToProgress(999), "delay progress upper clamp");

        // Drag mode visibility for double-tap delay slider
        assertTrue(SettingsUiModel.isDoubleTapDelayVisible(TouchpadPrefs.DRAG_MODE_DOUBLE_TAP_HOLD),
                "delay visible for double_tap_hold");
        assertTrue(!SettingsUiModel.isDoubleTapDelayVisible(TouchpadPrefs.DRAG_MODE_SINGLE_HOLD),
                "delay hidden for single_hold");

        // Auto-reconnect on resume logic
        assertTrue(!SettingsUiModel.shouldAutoReconnectOnResume(false, MouseBridgeClient.Status.DISCONNECTED),
                "no auto-reconnect when service stopped");
        assertTrue(!SettingsUiModel.shouldAutoReconnectOnResume(true, MouseBridgeClient.Status.CONNECTED),
                "no auto-reconnect when already CONNECTED");
        assertTrue(SettingsUiModel.shouldAutoReconnectOnResume(true, MouseBridgeClient.Status.DISCONNECTED),
                "auto-reconnect when running and DISCONNECTED");
        assertTrue(SettingsUiModel.shouldAutoReconnectOnResume(true, MouseBridgeClient.Status.AUTH_FAILED),
                "auto-reconnect when running and AUTH_FAILED");

        // Engine card state mapping for every (serviceRunning, bridgeStatus) combination
        SettingsUiModel.EngineCardState cPending =
                SettingsUiModel.resolveEngineCard(false, MouseBridgeClient.Status.CONNECTED);
        assertTrue(cPending.kind == SettingsUiModel.EngineCardKind.SERVICE_PENDING
                && cPending.tone == SettingsUiModel.CardTone.INFO
                && cPending.showBridgeActions, "service stopped -> SERVICE_PENDING");

        SettingsUiModel.EngineCardState cOk =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.CONNECTED);
        assertTrue(cOk.kind == SettingsUiModel.EngineCardKind.BRIDGE_V5_EVDEV
                && cOk.tone == SettingsUiModel.CardTone.OK
                && !cOk.showBridgeActions, "CONNECTED -> BRIDGE_V5_EVDEV hides actions");

        SettingsUiModel.EngineCardState cNoEvdev =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.CONNECTED_NO_EVDEV);
        assertTrue(cNoEvdev.kind == SettingsUiModel.EngineCardKind.BRIDGE_NO_EVDEV
                && cNoEvdev.tone == SettingsUiModel.CardTone.WARN
                && cNoEvdev.showBridgeActions, "CONNECTED_NO_EVDEV -> WARN");

        SettingsUiModel.EngineCardState cOutdated =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.OUTDATED_DAEMON);
        assertTrue(cOutdated.kind == SettingsUiModel.EngineCardKind.BRIDGE_OUTDATED
                && cOutdated.tone == SettingsUiModel.CardTone.WARN
                && cOutdated.showBridgeActions, "OUTDATED_DAEMON -> WARN");

        SettingsUiModel.EngineCardState cAuth =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.AUTH_FAILED);
        assertTrue(cAuth.kind == SettingsUiModel.EngineCardKind.BRIDGE_AUTH_FAILED
                && cAuth.tone == SettingsUiModel.CardTone.WARN
                && cAuth.showBridgeActions, "AUTH_FAILED -> WARN");

        SettingsUiModel.EngineCardState cSec =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.SECURITY_BLOCKED);
        assertTrue(cSec.kind == SettingsUiModel.EngineCardKind.BRIDGE_SECURITY_BLOCKED
                && cSec.tone == SettingsUiModel.CardTone.WARN
                && cSec.showBridgeActions, "SECURITY_BLOCKED -> WARN");

        SettingsUiModel.EngineCardState cFallback =
                SettingsUiModel.resolveEngineCard(true, MouseBridgeClient.Status.DISCONNECTED);
        assertTrue(cFallback.kind == SettingsUiModel.EngineCardKind.FALLBACK_SPLIT_HOLE
                && cFallback.tone == SettingsUiModel.CardTone.INFO
                && cFallback.showBridgeActions, "DISCONNECTED -> FALLBACK_SPLIT_HOLE");

        pass("testSettingsUiModelConversionsAndEngineCardStates");
    }

    private static void testBridgeProtocolParsingAndValidation() {
        assertNear(420.5f, BridgeProtocol.parseCoord("420.5"), 0.001f, "valid coord");
        assertEq(1080, BridgeProtocol.parseDisplayDim("1080"), "valid display dim");
        assertEq(2, BridgeProtocol.parseRotation("2"), "valid rotation");
        assertEq(120L, BridgeProtocol.parseSwipeDurationMs("10"), "swipe duration clamped low");
        assertEq(800L, BridgeProtocol.parseSwipeDurationMs("5000"), "swipe duration clamped high");

        BridgeProtocol.DragStartArgs drag = BridgeProtocol.parseDragStartArgs(
                new String[]{"ED", "500.0", "900.0", "1080", "2400", "1", "20.0"});
        assertNear(10.0f, drag.sensitivity, 0.001f, "drag sensitivity clamped to max 10.0");
        assertEq(1, drag.rotation, "drag rotation parsed");

        BridgeProtocol.ScrollStartArgs scroll = BridgeProtocol.parseScrollStartArgs(
                new String[]{"ES", "500", "1000", "1080", "2400", "0", "1.5", "1", "1", "48", "-20", "0"});
        assertTrue(scroll.invert && scroll.horizontal, "scroll flags parsed");
        assertNear(-20f, scroll.initDx, 0.001f, "scroll initDx parsed");

        String[][] badInputs = new String[][]{
                {"coord", "NaN"},
                {"coord", "Infinity"},
                {"coord", "99999"},
                {"dim", "0"},
                {"dim", "20000"},
                {"rot", "-1"},
                {"rot", "4"}
        };
        for (int i = 0; i < badInputs.length; i++) {
            boolean threw = false;
            try {
                if ("coord".equals(badInputs[i][0])) {
                    BridgeProtocol.parseCoord(badInputs[i][1]);
                } else if ("dim".equals(badInputs[i][0])) {
                    BridgeProtocol.parseDisplayDim(badInputs[i][1]);
                } else {
                    BridgeProtocol.parseRotation(badInputs[i][1]);
                }
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            assertTrue(threw, "rejected invalid " + badInputs[i][0] + "=" + badInputs[i][1]);
        }
        pass("testBridgeProtocolParsingAndValidation");
    }

    private static void testEvdevSessionControllerDragAndScrollReanchor() {
        final List<Integer> actions = new ArrayList<>();
        final List<float[]> points = new ArrayList<>();
        final List<String> sentLines = new ArrayList<>();
        final long[] clock = new long[]{1000L};

        MouseBridgeDaemon.DaemonBackend backend = new MouseBridgeDaemon.DaemonBackend() {
            @Override
            public long uptimeMillis() {
                clock[0] += 10L;
                return clock[0];
            }

            @Override
            public boolean injectHoverProbe() {
                return true;
            }

            @Override
            public void injectTouchClick(float x, float y, long holdMs) {
            }

            @Override
            public void injectSmoothSwipe(float sx, float sy, float ex, float ey, long durationMs) {
            }

            @Override
            public boolean injectTouchEvent(
                    long downTime, long eventTime, int action, float x, float y, float pressure) {
                actions.add(action);
                points.add(new float[]{x, y});
                return true;
            }

            @Override
            public void deliverAuthToken(String reason, String token) {
            }
        };

        EvdevTouchTracker.DeviceSpec spec = new EvdevTouchTracker.DeviceSpec(
                "/dev/input/event4", "fts_ts", 0, 10800, 0, 24000, true, 3900);
        EvdevTouchTracker tracker = new EvdevTouchTracker(spec);
        EvdevSessionController ctrl = new EvdevSessionController(
                backend,
                new EvdevSessionController.LineSender() {
                    @Override
                    public void sendLine(String line) {
                        sentLines.add(line);
                    }
                },
                false);
        ctrl.attachEvdevDevice(spec, tracker);

        // 1. Live drag: finger down on slot 0, startDrag, move finger, lift finger
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 0);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, 42);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 5000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 10000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0);

        ctrl.startDrag(new BridgeProtocol.DragStartArgs(400f, 800f, 1080, 2400, 0, 1.0f));
        assertTrue(ctrl.isSessionActiveForTest(), "drag session active");
        assertEq(android.view.MotionEvent.ACTION_DOWN, actions.get(0), "drag injects ACTION_DOWN");

        // Move slot 0 by +500 raw X (+50 px) and +1000 raw Y (+100 px) via processRawRecord
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 5500);
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 11000);
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0);
        assertTrue(!sentLines.isEmpty() && sentLines.get(0).startsWith("P "), "drag emits P update");

        // Lift finger -> ACTION_UP + E x y
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, -1);
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0);
        assertTrue(!ctrl.isSessionActiveForTest(), "drag ended cleanly");
        assertTrue(sentLines.get(sentLines.size() - 1).startsWith("E "), "drag emits E on lift");
        assertEq(android.view.MotionEvent.ACTION_UP, actions.get(actions.size() - 1), "drag ends with ACTION_UP");

        // 2. Live 2-finger scroll with edge re-anchoring
        actions.clear();
        sentLines.clear();
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 0);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, 100);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 4000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 12000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 1);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, 101);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_X, 6000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_POSITION_Y, 12000);
        feedRaw(tracker, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0);

        // Anchor near top safe edge (y=120, safeTop=48) and push up by -120px to force re-anchor!
        ctrl.startScroll(new BridgeProtocol.ScrollStartArgs(
                540f, 120f, 1080, 2400, 0, 1.0f, false, false, 48f, 0f, -120f));
        assertTrue(ctrl.isSessionActiveForTest(), "scroll session active");
        assertEq(1, ctrl.getReanchorCountForTest(), "crossing safeTop triggers seamless edge re-anchor");

        // Release slot 1 -> emits SE
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_SLOT, 1);
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_ABS, EvdevTouchTracker.ABS_MT_TRACKING_ID, -1);
        feedControllerRaw(ctrl, 24, EvdevTouchTracker.EV_SYN, EvdevTouchTracker.SYN_REPORT, 0);
        assertTrue(!ctrl.isSessionActiveForTest(), "scroll ended cleanly");
        assertTrue("SE".equals(sentLines.get(sentLines.size() - 1)), "scroll emits SE on lift");
        pass("testEvdevSessionControllerDragAndScrollReanchor");
    }

    private static void testBridgeAuthReceiverTokenDecisionLogic() {
        String tokA = BridgeAuthUtil.generateToken();
        String tokB = BridgeAuthUtil.generateToken();

        // Invalid token rejected
        BridgeAuthUtil.TokenActionDecision invalid = BridgeAuthUtil.decideTokenAction(
                "short", tokA, MouseBridgeClient.Status.DISCONNECTED, 1000L, 0L);
        assertTrue(!invalid.acceptToken && !invalid.saveToPrefs && !invalid.requestReconnect,
                "invalid token rejected");

        // Unchanged token while CONNECTED -> accepted, no prefs write, no reconnect churn
        BridgeAuthUtil.TokenActionDecision alreadyConn = BridgeAuthUtil.decideTokenAction(
                tokA, tokA, MouseBridgeClient.Status.CONNECTED, 2000L, 0L);
        assertTrue(alreadyConn.acceptToken && !alreadyConn.saveToPrefs && !alreadyConn.requestReconnect,
                "unchanged token while CONNECTED skips save and reconnect");

        // Unchanged token while CONNECTED_NO_EVDEV -> also skips churn
        BridgeAuthUtil.TokenActionDecision connNoEvdev = BridgeAuthUtil.decideTokenAction(
                tokA, tokA, MouseBridgeClient.Status.CONNECTED_NO_EVDEV, 2000L, 0L);
        assertTrue(connNoEvdev.acceptToken && !connNoEvdev.saveToPrefs && !connNoEvdev.requestReconnect,
                "unchanged token while CONNECTED_NO_EVDEV skips save and reconnect");

        // Rotated token while CONNECTED -> ALWAYS saves and reconnects immediately
        BridgeAuthUtil.TokenActionDecision rotated = BridgeAuthUtil.decideTokenAction(
                tokB, tokA, MouseBridgeClient.Status.CONNECTED, 2100L, 2000L);
        assertTrue(rotated.acceptToken && rotated.saveToPrefs && rotated.requestReconnect,
                "rotated token always saves and reconnects even within debounce window");

        // Unchanged token while DISCONNECTED within 500 ms -> debounced
        BridgeAuthUtil.TokenActionDecision debounced = BridgeAuthUtil.decideTokenAction(
                tokA, tokA, MouseBridgeClient.Status.DISCONNECTED, 2300L, 2000L);
        assertTrue(debounced.acceptToken && !debounced.saveToPrefs && !debounced.requestReconnect,
                "unchanged token within 500 ms debounce skipped");

        // Unchanged token while DISCONNECTED after 500 ms -> reconnects without redundant save
        BridgeAuthUtil.TokenActionDecision afterDebounce = BridgeAuthUtil.decideTokenAction(
                tokA, tokA, MouseBridgeClient.Status.AUTH_FAILED, 2600L, 2000L);
        assertTrue(afterDebounce.acceptToken && !afterDebounce.saveToPrefs && afterDebounce.requestReconnect,
                "unchanged token after debounce triggers reconnect without redundant commit");

        pass("testBridgeAuthReceiverTokenDecisionLogic");
    }

    private static void feedControllerRaw(
            EvdevSessionController ctrl, int recSize, int type, int code, int value) {
        byte[] buf = new byte[recSize];
        int typeOff = (recSize == 24) ? 16 : 8;
        buf[typeOff] = (byte) (type & 0xFF);
        buf[typeOff + 1] = (byte) ((type >>> 8) & 0xFF);
        buf[typeOff + 2] = (byte) (code & 0xFF);
        buf[typeOff + 3] = (byte) ((code >>> 8) & 0xFF);
        buf[typeOff + 4] = (byte) (value & 0xFF);
        buf[typeOff + 5] = (byte) ((value >>> 8) & 0xFF);
        buf[typeOff + 6] = (byte) ((value >>> 16) & 0xFF);
        buf[typeOff + 7] = (byte) ((value >>> 24) & 0xFF);
        ctrl.processRawRecord(buf, 0, recSize);
    }

    private static boolean feedRaw(EvdevTouchTracker tracker, int recSize, int type, int code, int value) {
        byte[] buf = new byte[recSize];
        int typeOff = (recSize == 24) ? 16 : 8;
        buf[typeOff] = (byte) (type & 0xFF);
        buf[typeOff + 1] = (byte) ((type >>> 8) & 0xFF);
        buf[typeOff + 2] = (byte) (code & 0xFF);
        buf[typeOff + 3] = (byte) ((code >>> 8) & 0xFF);
        buf[typeOff + 4] = (byte) (value & 0xFF);
        buf[typeOff + 5] = (byte) ((value >>> 8) & 0xFF);
        buf[typeOff + 6] = (byte) ((value >>> 16) & 0xFF);
        buf[typeOff + 7] = (byte) ((value >>> 24) & 0xFF);
        return tracker.processRawRecord(buf, 0, recSize);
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

    private static void assertNear(float expected, float actual, float eps, String msg) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError(msg + " — expected: " + expected + ", actual: " + actual);
        }
    }
}
