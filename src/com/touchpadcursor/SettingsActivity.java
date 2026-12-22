package com.touchpadcursor;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Modern Material-3-inspired Settings and status Activity (also linked via android:settingsActivity).
 * Supports automatic Light/Dark DayNight themes, hero touchpad toggle, collapsible engine diagnostics,
 * live preference updates, and zero third-party UI libraries.
 */
public final class SettingsActivity extends Activity
        implements TouchpadAccessibilityService.StatusListener,
        SharedPreferences.OnSharedPreferenceChangeListener {

    private static final int REQ_POST_NOTIFICATIONS = 2001;

    private TouchpadPrefs prefs;
    private boolean bindingUi = false;
    private boolean diagExpanded = false;

    private TextView tvVersionBadge;
    private View cardHeroToggle;
    private TextView tvHeroSubtitle;

    private View cardServiceStatus;
    private ImageView ivServiceStatus;
    private TextView tvServiceStatus;
    private Button btnOpenAccessibility;

    private View cardNotifPermission;
    private Button btnGrantNotif;

    private View cardInjectionMode;
    private ImageView ivInjectionMode;
    private TextView tvInjectionMode;
    private TextView tvEngineBadge;
    private TextView tvInjectionModeNote;
    private TextView tvToggleDiag;
    private TextView tvBridgeDiag;
    private View containerDiagControls;
    private Button btnCopyDiagLog;
    private Switch switchVerboseDiag;
    private View containerBridgeActions;
    private Button btnCopyAdbCmd;
    private Button btnReconnectBridge;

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
        bindViews();
        showVersionBadge();
        wireListeners();
        syncUiFromPrefs();
        refreshServiceAndPermissionCards();
    }

    @SuppressWarnings("deprecation")
    private void showVersionBadge() {
        if (tvVersionBadge == null) {
            return;
        }
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            tvVersionBadge.setText("v" + info.versionName + " • b" + code);
        } catch (Throwable t) {
            Diag.log("Settings", "getPackageInfo failed for version badge", t);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        TouchpadAccessibilityService.setStatusListener(this);
        prefs.raw().registerOnSharedPreferenceChangeListener(this);
        if (TouchpadAccessibilityService.isServiceRunning()
                && TouchpadAccessibilityService.getBridgeStatus() != MouseBridgeClient.Status.CONNECTED) {
            TouchpadAccessibilityService.requestBridgeReconnect();
        }
        syncUiFromPrefs();
        refreshServiceAndPermissionCards();
    }

    @Override
    protected void onPause() {
        TouchpadAccessibilityService.setStatusListener(null);
        prefs.raw().unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    private void bindViews() {
        tvVersionBadge = findViewById(R.id.tv_version_badge);
        cardHeroToggle = findViewById(R.id.card_hero_toggle);
        tvHeroSubtitle = findViewById(R.id.tv_hero_subtitle);

        cardServiceStatus = findViewById(R.id.card_service_status);
        ivServiceStatus = findViewById(R.id.iv_service_status);
        tvServiceStatus = findViewById(R.id.tv_service_status);
        btnOpenAccessibility = findViewById(R.id.btn_open_accessibility);

        cardNotifPermission = findViewById(R.id.card_notif_permission);
        btnGrantNotif = findViewById(R.id.btn_grant_notif);

        cardInjectionMode = findViewById(R.id.card_injection_mode);
        ivInjectionMode = findViewById(R.id.iv_injection_mode);
        tvInjectionMode = findViewById(R.id.tv_injection_mode);
        tvEngineBadge = findViewById(R.id.tv_engine_badge);
        tvInjectionModeNote = findViewById(R.id.tv_injection_mode_note);
        tvToggleDiag = findViewById(R.id.tv_toggle_diag);
        tvBridgeDiag = findViewById(R.id.tv_bridge_diag);
        containerDiagControls = findViewById(R.id.container_diag_controls);
        btnCopyDiagLog = findViewById(R.id.btn_copy_diag_log);
        switchVerboseDiag = findViewById(R.id.switch_verbose_diag);
        containerBridgeActions = findViewById(R.id.container_bridge_actions);
        btnCopyAdbCmd = findViewById(R.id.btn_copy_adb_cmd);
        btnReconnectBridge = findViewById(R.id.btn_reconnect_bridge);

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

    private void wireListeners() {
        cardHeroToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchEnabled.toggle();
            }
        });

        tvToggleDiag.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                diagExpanded = !diagExpanded;
                updateDiagVisibility();
            }
        });

        btnOpenAccessibility.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        btnGrantNotif.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            REQ_POST_NOTIFICATIONS);
                }
            }
        });

        btnCopyAdbCmd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(
                            "ADB Mouse Bridge", MouseBridgeDaemon.getAdbStartCommand()));
                    Toast.makeText(SettingsActivity.this, R.string.toast_adb_cmd_copied, Toast.LENGTH_LONG).show();
                }
            }
        });

        if (btnCopyDiagLog != null) {
            btnCopyDiagLog.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText(
                                "Touchpad Cursor Diagnostics", buildDiagnosticReport()));
                        Toast.makeText(SettingsActivity.this,
                                R.string.toast_diag_log_copied, Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        if (switchVerboseDiag != null) {
            if (prefs != null) {
                boolean verbose = prefs.isVerboseDiag();
                Diag.setVerbose(verbose);
                switchVerboseDiag.setChecked(verbose);
            }
            switchVerboseDiag.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (prefs != null) {
                        prefs.setVerboseDiag(isChecked);
                    }
                    Diag.setVerbose(isChecked);
                    refreshServiceAndPermissionCards();
                }
            });
        }

        btnReconnectBridge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!TouchpadAccessibilityService.isServiceRunning()) {
                    Toast.makeText(SettingsActivity.this, R.string.toast_enable_service_first, Toast.LENGTH_SHORT).show();
                    return;
                }
                TouchpadAccessibilityService.requestBridgeReconnect();
                btnReconnectBridge.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshServiceAndPermissionCards();
                        MouseBridgeClient.Status st = TouchpadAccessibilityService.getBridgeStatus();
                        if (st == MouseBridgeClient.Status.CONNECTED) {
                            Toast.makeText(SettingsActivity.this, R.string.toast_bridge_connected, Toast.LENGTH_SHORT).show();
                        } else if (st == MouseBridgeClient.Status.CONNECTED_NO_EVDEV) {
                            Toast.makeText(SettingsActivity.this, R.string.toast_bridge_no_evdev, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.OUTDATED_DAEMON) {
                            Toast.makeText(SettingsActivity.this, R.string.toast_bridge_outdated, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.AUTH_FAILED) {
                            Toast.makeText(SettingsActivity.this, R.string.toast_bridge_auth_failed, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.DISCONNECTED) {
                            Toast.makeText(SettingsActivity.this, R.string.toast_bridge_not_running, Toast.LENGTH_LONG).show();
                        }
                    }
                }, 450L);
            }
        });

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
                    updateHeroCardStyle(false);
                    return;
                }
                prefs.setEnabled(isChecked);
                updateHeroCardStyle(isChecked);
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
                float value = progressToSensitivity(progress);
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
                float value = progressToScrollSpeed(progress);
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
                int dp = TouchpadPrefs.MIN_MARGIN_DP + progress;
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
                boolean isSingleHold = (checkedId == R.id.rb_drag_single_hold);
                if (isSingleHold) {
                    prefs.setDragMode(TouchpadPrefs.DRAG_MODE_SINGLE_HOLD);
                } else {
                    prefs.setDragMode(TouchpadPrefs.DRAG_MODE_DOUBLE_TAP_HOLD);
                }
                updateDoubleTapDelayVisibility(!isSingleHold);
            }
        });

        seekDoubleTapDelay.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int delayMs = progressToDoubleTapDelayMs(progress);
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
            updateHeroCardStyle(active);

            switchAutoLandscape.setChecked(prefs.isAutoLandscape());
            switchPauseKeyboard.setChecked(prefs.isPauseOnKeyboard());

            float sens = prefs.getSensitivity();
            seekSensitivity.setProgress(sensitivityToProgress(sens));
            tvSensitivityValue.setText(String.format(Locale.US, "%.1fx", sens));

            float scrollSpd = prefs.getScrollSpeed();
            seekScrollSpeed.setProgress(scrollSpeedToProgress(scrollSpd));
            tvScrollSpeedValue.setText(String.format(Locale.US, "%.1fx", scrollSpd));

            int marginDp = prefs.getMarginDp();
            seekMargin.setProgress(marginDp - TouchpadPrefs.MIN_MARGIN_DP);
            tvMarginValue.setText(marginDp + " dp");

            switchInvertScroll.setChecked(prefs.isInvertScroll());

            if (TouchpadPrefs.SCROLL_MODE_LIVE_HYBRID.equals(prefs.getScrollMode())) {
                rbScrollLiveHybrid.setChecked(true);
            } else {
                rbScrollExactGesture.setChecked(true);
            }

            boolean isSingleHold = TouchpadPrefs.DRAG_MODE_SINGLE_HOLD.equals(prefs.getDragMode());
            if (isSingleHold) {
                rbDragSingleHold.setChecked(true);
            } else {
                rbDragDoubleTapHold.setChecked(true);
            }

            int doubleTapDelayMs = prefs.getDoubleTapClickDelayMs();
            seekDoubleTapDelay.setProgress(doubleTapDelayMsToProgress(doubleTapDelayMs));
            updateDoubleTapDelayLabel(doubleTapDelayMs);
            updateDoubleTapDelayVisibility(!isSingleHold);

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

    private void updateHeroCardStyle(boolean active) {
        if (cardHeroToggle != null) {
            cardHeroToggle.setBackgroundResource(
                    active ? R.drawable.bg_card_hero_active : R.drawable.bg_card_hero_inactive);
        }
        if (tvHeroSubtitle != null) {
            tvHeroSubtitle.setText(active ? R.string.hero_subtitle_active : R.string.pref_enabled_summary);
            tvHeroSubtitle.setTextColor(getColor(
                    active ? R.color.accent_on_container : R.color.text_secondary));
        }
    }

    private void updateDiagVisibility() {
        int vis = diagExpanded ? View.VISIBLE : View.GONE;
        if (tvBridgeDiag != null) {
            tvBridgeDiag.setVisibility(vis);
        }
        if (containerDiagControls != null) {
            containerDiagControls.setVisibility(vis);
        }
        if (tvToggleDiag != null) {
            tvToggleDiag.setText(diagExpanded ? R.string.diag_hide : R.string.diag_show);
        }
    }

    private void refreshServiceAndPermissionCards() {
        boolean running = TouchpadAccessibilityService.isServiceRunning();
        if (running) {
            cardServiceStatus.setBackgroundResource(R.drawable.bg_status_ok);
            ivServiceStatus.setImageResource(R.drawable.ic_check_circle);
            tvServiceStatus.setTextColor(getColor(R.color.status_ok_text));
            tvServiceStatus.setText(R.string.status_service_active);
            btnOpenAccessibility.setVisibility(View.GONE);
        } else {
            cardServiceStatus.setBackgroundResource(R.drawable.bg_status_warn);
            ivServiceStatus.setImageResource(R.drawable.ic_warning);
            tvServiceStatus.setTextColor(getColor(R.color.status_warn_text));
            tvServiceStatus.setText(R.string.status_service_inactive);
            btnOpenAccessibility.setVisibility(View.VISIBLE);
        }

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            cardNotifPermission.setVisibility(View.VISIBLE);
        } else {
            cardNotifPermission.setVisibility(View.GONE);
        }

        MouseBridgeClient.Status bridgeStatus = TouchpadAccessibilityService.getBridgeStatus();
        if (tvBridgeDiag != null) {
            String preview = TouchpadAccessibilityService.getDiagnosticSummary()
                    + "\nEvents: " + Diag.size() + "/" + Diag.MAX_EVENTS
                    + (Diag.isVerbose() ? " (verbose)" : "")
                    + "\n" + Diag.dumpTail(5);
            tvBridgeDiag.setText(preview);
        }
        updateDiagVisibility();

        if (!running) {
            applyEngineCardStyle(
                    R.drawable.bg_status_info, R.drawable.ic_bolt, R.color.status_info_text,
                    R.drawable.bg_badge_info, R.string.badge_pending);
            tvInjectionMode.setText(R.string.injection_mode_pending);
            tvInjectionModeNote.setText(R.string.injection_mode_split_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        } else if (bridgeStatus == MouseBridgeClient.Status.CONNECTED) {
            applyEngineCardStyle(
                    R.drawable.bg_status_ok, R.drawable.ic_check_circle, R.color.status_ok_text,
                    R.drawable.bg_badge_ok, R.string.badge_v5);
            tvInjectionMode.setText(R.string.injection_mode_mouse_bridge);
            tvInjectionModeNote.setText(R.string.injection_mode_bridge_note);
            containerBridgeActions.setVisibility(View.GONE);
        } else if (bridgeStatus == MouseBridgeClient.Status.CONNECTED_NO_EVDEV) {
            applyEngineCardStyle(
                    R.drawable.bg_status_warn, R.drawable.ic_warning, R.color.status_warn_text,
                    R.drawable.bg_badge_warn, R.string.badge_partial);
            tvInjectionMode.setText(R.string.injection_mode_bridge_no_evdev);
            tvInjectionModeNote.setText(R.string.injection_mode_no_evdev_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        } else if (bridgeStatus == MouseBridgeClient.Status.OUTDATED_DAEMON) {
            applyEngineCardStyle(
                    R.drawable.bg_status_warn, R.drawable.ic_warning, R.color.status_warn_text,
                    R.drawable.bg_badge_warn, R.string.badge_update);
            tvInjectionMode.setText(R.string.injection_mode_bridge_outdated);
            tvInjectionModeNote.setText(R.string.injection_mode_outdated_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        } else if (bridgeStatus == MouseBridgeClient.Status.AUTH_FAILED) {
            applyEngineCardStyle(
                    R.drawable.bg_status_warn, R.drawable.ic_warning, R.color.status_warn_text,
                    R.drawable.bg_badge_warn, R.string.badge_auth);
            tvInjectionMode.setText(R.string.injection_mode_bridge_auth_failed);
            tvInjectionModeNote.setText(R.string.injection_mode_auth_failed_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        } else if (bridgeStatus == MouseBridgeClient.Status.SECURITY_BLOCKED) {
            applyEngineCardStyle(
                    R.drawable.bg_status_warn, R.drawable.ic_warning, R.color.status_warn_text,
                    R.drawable.bg_badge_warn, R.string.badge_blocked);
            tvInjectionMode.setText(R.string.injection_mode_bridge_security);
            tvInjectionModeNote.setText(R.string.injection_mode_security_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        } else {
            applyEngineCardStyle(
                    R.drawable.bg_status_info, R.drawable.ic_bolt, R.color.status_info_text,
                    R.drawable.bg_badge_info, R.string.badge_fallback);
            tvInjectionMode.setText(R.string.injection_mode_split_hole);
            tvInjectionModeNote.setText(R.string.injection_mode_split_note);
            containerBridgeActions.setVisibility(View.VISIBLE);
        }
    }

    private void applyEngineCardStyle(
            int cardBgRes, int iconRes, int textColorRes, int badgeBgRes, int badgeTextRes) {
        cardInjectionMode.setBackgroundResource(cardBgRes);
        ivInjectionMode.setImageResource(iconRes);
        int textColor = getColor(textColorRes);
        tvInjectionMode.setTextColor(textColor);
        tvEngineBadge.setBackgroundResource(badgeBgRes);
        tvEngineBadge.setTextColor(textColor);
        tvEngineBadge.setText(badgeTextRes);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            refreshServiceAndPermissionCards();
        }
    }

    @Override
    public void onServiceStateChanged() {
        syncUiFromPrefs();
        refreshServiceAndPermissionCards();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (TouchpadPrefs.KEY_ENABLED.equals(key)
                || TouchpadPrefs.KEY_INJECTION_MODE_CACHE.equals(key)) {
            syncUiFromPrefs();
            refreshServiceAndPermissionCards();
        }
    }

    private static float progressToSensitivity(int progress) {
        float raw = TouchpadPrefs.MIN_SENSITIVITY + (progress * 0.1f);
        return Math.round(raw * 10f) / 10f;
    }

    private static int sensitivityToProgress(float sensitivity) {
        int p = Math.round((sensitivity - TouchpadPrefs.MIN_SENSITIVITY) * 10f);
        return Math.max(0, Math.min(47, p));
    }

    private static float progressToScrollSpeed(int progress) {
        float raw = TouchpadPrefs.MIN_SCROLL_SPEED + (progress * 0.1f);
        return Math.round(raw * 10f) / 10f;
    }

    private static int scrollSpeedToProgress(float scrollSpeed) {
        int p = Math.round((scrollSpeed - TouchpadPrefs.MIN_SCROLL_SPEED) * 10f);
        return Math.max(0, Math.min(28, p));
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

    private static int progressToDoubleTapDelayMs(int progress) {
        int ms = TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS
                + (progress * TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS);
        return Math.max(TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS,
                Math.min(TouchpadPrefs.MAX_DOUBLE_TAP_CLICK_DELAY_MS, ms));
    }

    private static int doubleTapDelayMsToProgress(int delayMs) {
        int maxProgress = (TouchpadPrefs.MAX_DOUBLE_TAP_CLICK_DELAY_MS
                - TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS)
                / TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS;
        int p = Math.round((float) (delayMs - TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS)
                / (float) TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS);
        return Math.max(0, Math.min(maxProgress, p));
    }

    @SuppressWarnings("deprecation")
    private String buildDiagnosticReport() {
        String appVer = "unknown";
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            appVer = "v" + info.versionName + " (b" + code + ")";
        } catch (Throwable t) {
            Diag.log("Settings", "getPackageInfo failed", t);
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("Touchpad Cursor Diagnostic Log\n");
        sb.append("App: ").append(appVer).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Summary: ").append(TouchpadAccessibilityService.getDiagnosticSummary()).append('\n');
        sb.append("Verbose: ").append(prefs.isVerboseDiag()).append('\n');
        sb.append("Events: ").append(Diag.size()).append('/').append(Diag.MAX_EVENTS);
        if (Diag.getDroppedCount() > 0) {
            sb.append(" (dropped ").append(Diag.getDroppedCount()).append(')');
        }
        sb.append('\n');
        sb.append("Daemon note: MouseBridgeDaemon runs in a separate process; daemon logs are at /data/local/tmp/touchpad-bridge.log\n");
        sb.append("---\n");
        sb.append(Diag.dump());
        return sb.toString();
    }
}
