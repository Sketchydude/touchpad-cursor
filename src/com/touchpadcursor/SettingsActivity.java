package com.touchpadcursor;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Modern Material-3-inspired Settings and status Activity (also linked via android:settingsActivity).
 * Supports automatic Light/Dark DayNight themes, hero touchpad toggle, collapsible engine diagnostics
 * (delegated to {@link SettingsCardBinder} and {@link SettingsUiModel}), live preference updates,
 * and zero third-party UI libraries.
 */
public final class SettingsActivity extends Activity
        implements TouchpadAccessibilityService.StatusListener,
        SharedPreferences.OnSharedPreferenceChangeListener {

    private static final int REQ_POST_NOTIFICATIONS = 2001;

    private TouchpadPrefs prefs;
    private SettingsCardBinder cardBinder;
    private boolean bindingUi = false;

    private Switch switchEnabled;
    private Switch switchAutoLandscape;
    private Switch switchPauseKeyboard;
    private SeekBar seekSensitivity;
    private TextView tvSensitivityValue;
    private SeekBar seekScrollSpeed;
    private TextView tvScrollSpeedValue;
    private SeekBar seekMargin;
    private TextView tvMarginValue;
    private Switch switchInvertScroll;
    private RadioGroup radioScrollMode;
    private RadioButton rbScrollLiveHybrid;
    private RadioButton rbScrollExactGesture;
    private RadioGroup radioDragMode;
    private RadioButton rbDragDoubleTapHold;
    private RadioButton rbDragSingleHold;
    private View containerDoubleTapDelay;
    private SeekBar seekDoubleTapDelay;
    private TextView tvDoubleTapDelayValue;
    private RadioGroup radioRightClick;
    private RadioButton rbTwoFingers;
    private RadioButton rbLongPress;
    private Switch switchShowBorder;
    private Switch switchShowClickRing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        prefs = new TouchpadPrefs(this);
        cardBinder = new SettingsCardBinder(this, REQ_POST_NOTIFICATIONS);
        cardBinder.bindViews();
        bindPreferenceViews();
        cardBinder.showVersionBadge();
        cardBinder.wireListeners(switchEnabled);
        wirePreferenceListeners();
        syncUiFromPrefs();
        cardBinder.refreshCards();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TouchpadAccessibilityService.setStatusListener(this);
        prefs.raw().registerOnSharedPreferenceChangeListener(this);
        if (SettingsUiModel.shouldAutoReconnectOnResume(
                TouchpadAccessibilityService.isServiceRunning(),
                TouchpadAccessibilityService.getBridgeStatus())) {
            TouchpadAccessibilityService.requestBridgeReconnect();
        }
        syncUiFromPrefs();
        cardBinder.refreshCards();
    }

    @Override
    protected void onPause() {
        TouchpadAccessibilityService.setStatusListener(null);
        prefs.raw().unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    private void bindPreferenceViews() {
        switchEnabled = findViewById(R.id.switch_enabled);
        switchAutoLandscape = findViewById(R.id.switch_auto_landscape);
        switchPauseKeyboard = findViewById(R.id.switch_pause_keyboard);

        seekSensitivity = findViewById(R.id.seek_sensitivity);
        tvSensitivityValue = findViewById(R.id.tv_sensitivity_value);

        seekScrollSpeed = findViewById(R.id.seek_scroll_speed);
        tvScrollSpeedValue = findViewById(R.id.tv_scroll_speed_value);

        seekMargin = findViewById(R.id.seek_margin);
        tvMarginValue = findViewById(R.id.tv_margin_value);

        switchInvertScroll = findViewById(R.id.switch_invert_scroll);
        radioScrollMode = findViewById(R.id.radio_scroll_mode);
        rbScrollLiveHybrid = findViewById(R.id.rb_scroll_live_hybrid);
        rbScrollExactGesture = findViewById(R.id.rb_scroll_exact_gesture);

        radioDragMode = findViewById(R.id.radio_drag_mode);
        rbDragDoubleTapHold = findViewById(R.id.rb_drag_double_tap_hold);
        rbDragSingleHold = findViewById(R.id.rb_drag_single_hold);
        containerDoubleTapDelay = findViewById(R.id.container_double_tap_delay);
        seekDoubleTapDelay = findViewById(R.id.seek_double_tap_delay);
        tvDoubleTapDelayValue = findViewById(R.id.tv_double_tap_delay_value);

        radioRightClick = findViewById(R.id.radio_right_click);
        rbTwoFingers = findViewById(R.id.rb_right_click_two_fingers);
        rbLongPress = findViewById(R.id.rb_right_click_long_press);

        switchShowBorder = findViewById(R.id.switch_show_border);
        switchShowClickRing = findViewById(R.id.switch_show_click_ring);
    }

    private void wirePreferenceListeners() {
        switchEnabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (bindingUi) {
                    return;
                }
                if (isChecked && !TouchpadAccessibilityService.isServiceRunning()) {
                    Toast.makeText(
                            SettingsActivity.this,
                            R.string.toast_enable_service_first,
                            Toast.LENGTH_LONG).show();
                    bindingUi = true;
                    switchEnabled.setChecked(false);
                    bindingUi = false;
                    cardBinder.updateHeroCardStyle(false);
                    return;
                }
                prefs.setEnabled(isChecked);
                cardBinder.updateHeroCardStyle(isChecked);
            }
        });

        switchAutoLandscape.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (!bindingUi) {
                    prefs.setAutoLandscape(isChecked);
                }
            }
        });

        switchPauseKeyboard.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (!bindingUi) {
                    prefs.setPauseOnKeyboard(isChecked);
                }
            }
        });

        seekSensitivity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float value = SettingsUiModel.progressToSensitivity(progress);
                tvSensitivityValue.setText(String.format(Locale.US, "%.1fx", value));
                if (fromUser && !bindingUi) {
                    prefs.setSensitivity(value);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        seekScrollSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float value = SettingsUiModel.progressToScrollSpeed(progress);
                tvScrollSpeedValue.setText(String.format(Locale.US, "%.1fx", value));
                if (fromUser && !bindingUi) {
                    prefs.setScrollSpeed(value);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        seekMargin.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int dp = SettingsUiModel.progressToMarginDp(progress);
                tvMarginValue.setText(dp + " dp");
                if (fromUser && !bindingUi) {
                    prefs.setMarginDp(dp);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        switchInvertScroll.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (!bindingUi) {
                    prefs.setInvertScroll(isChecked);
                }
            }
        });

        radioScrollMode.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (bindingUi) {
                    return;
                }
                if (checkedId == R.id.rb_scroll_live_hybrid) {
                    prefs.setScrollMode(TouchpadPrefs.SCROLL_MODE_LIVE_HYBRID);
                } else {
                    prefs.setScrollMode(TouchpadPrefs.SCROLL_MODE_EXACT_GESTURE);
                }
            }
        });

        radioDragMode.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (bindingUi) {
                    return;
                }
                String dragMode = (checkedId == R.id.rb_drag_single_hold)
                        ? TouchpadPrefs.DRAG_MODE_SINGLE_HOLD
                        : TouchpadPrefs.DRAG_MODE_DOUBLE_TAP_HOLD;
                prefs.setDragMode(dragMode);
                updateDoubleTapDelayVisibility(SettingsUiModel.isDoubleTapDelayVisible(dragMode));
            }
        });

        seekDoubleTapDelay.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int delayMs = SettingsUiModel.progressToDoubleTapDelayMs(progress);
                updateDoubleTapDelayLabel(delayMs);
                if (fromUser && !bindingUi) {
                    prefs.setDoubleTapClickDelayMs(delayMs);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        radioRightClick.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (bindingUi) {
                    return;
                }
                if (checkedId == R.id.rb_right_click_long_press) {
                    prefs.setRightClickMode(TouchpadPrefs.RIGHT_CLICK_LONG_PRESS);
                } else {
                    prefs.setRightClickMode(TouchpadPrefs.RIGHT_CLICK_TWO_FINGERS);
                }
            }
        });

        switchShowBorder.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (!bindingUi) {
                    prefs.setShowBorder(isChecked);
                }
            }
        });

        switchShowClickRing.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (!bindingUi) {
                    prefs.setShowClickRing(isChecked);
                }
            }
        });
    }

    private void syncUiFromPrefs() {
        bindingUi = true;
        try {
            boolean active = prefs.isEnabled() && TouchpadAccessibilityService.isServiceRunning();
            switchEnabled.setChecked(active);
            cardBinder.updateHeroCardStyle(active);

            switchAutoLandscape.setChecked(prefs.isAutoLandscape());
            switchPauseKeyboard.setChecked(prefs.isPauseOnKeyboard());

            float sens = prefs.getSensitivity();
            seekSensitivity.setProgress(SettingsUiModel.sensitivityToProgress(sens));
            tvSensitivityValue.setText(String.format(Locale.US, "%.1fx", sens));

            float scrollSpd = prefs.getScrollSpeed();
            seekScrollSpeed.setProgress(SettingsUiModel.scrollSpeedToProgress(scrollSpd));
            tvScrollSpeedValue.setText(String.format(Locale.US, "%.1fx", scrollSpd));

            int marginDp = prefs.getMarginDp();
            seekMargin.setProgress(SettingsUiModel.marginDpToProgress(marginDp));
            tvMarginValue.setText(marginDp + " dp");

            switchInvertScroll.setChecked(prefs.isInvertScroll());

            if (TouchpadPrefs.SCROLL_MODE_LIVE_HYBRID.equals(prefs.getScrollMode())) {
                rbScrollLiveHybrid.setChecked(true);
            } else {
                rbScrollExactGesture.setChecked(true);
            }

            String dragMode = prefs.getDragMode();
            boolean showDoubleTapDelay = SettingsUiModel.isDoubleTapDelayVisible(dragMode);
            if (!showDoubleTapDelay) {
                rbDragSingleHold.setChecked(true);
            } else {
                rbDragDoubleTapHold.setChecked(true);
            }

            int doubleTapDelayMs = prefs.getDoubleTapClickDelayMs();
            seekDoubleTapDelay.setProgress(SettingsUiModel.doubleTapDelayMsToProgress(doubleTapDelayMs));
            updateDoubleTapDelayLabel(doubleTapDelayMs);
            updateDoubleTapDelayVisibility(showDoubleTapDelay);

            if (TouchpadPrefs.RIGHT_CLICK_LONG_PRESS.equals(prefs.getRightClickMode())) {
                rbLongPress.setChecked(true);
            } else {
                rbTwoFingers.setChecked(true);
            }

            switchShowBorder.setChecked(prefs.isShowBorder());
            switchShowClickRing.setChecked(prefs.isShowClickRing());
        } finally {
            bindingUi = false;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            cardBinder.refreshCards();
        }
    }

    @Override
    public void onServiceStateChanged() {
        syncUiFromPrefs();
        cardBinder.refreshCards();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (TouchpadPrefs.KEY_ENABLED.equals(key)
                || TouchpadPrefs.KEY_INJECTION_MODE_CACHE.equals(key)) {
            syncUiFromPrefs();
            cardBinder.refreshCards();
        }
    }

    private void updateDoubleTapDelayVisibility(boolean visible) {
        if (containerDoubleTapDelay != null) {
            containerDoubleTapDelay.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private void updateDoubleTapDelayLabel(int delayMs) {
        if (tvDoubleTapDelayValue == null) {
            return;
        }
        if (delayMs <= 0) {
            tvDoubleTapDelayValue.setText(R.string.double_tap_delay_zero);
        } else {
            tvDoubleTapDelayValue.setText(delayMs + " ms");
        }
    }
}
