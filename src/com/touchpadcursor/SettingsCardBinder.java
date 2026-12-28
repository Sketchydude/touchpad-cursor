package com.touchpadcursor;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * View binder managing the header, hero toggle styling, service/permission status cards,
 * engine mode card (backed by {@link SettingsUiModel}), and collapsible diagnostics panel
 * for {@link SettingsActivity}.
 */
final class SettingsCardBinder {

    private final Activity activity;
    private final int reqPostNotifications;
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
    private View containerDiagDetails;
    private TextView tvBridgeDiag;
    private Button btnCopyDiagLog;
    private View containerBridgeActions;
    private Button btnCopyAdbCmd;
    private Button btnReconnectBridge;

    SettingsCardBinder(Activity activity, int reqPostNotifications) {
        this.activity = activity;
        this.reqPostNotifications = reqPostNotifications;
    }

    void bindViews() {
        tvVersionBadge = activity.findViewById(R.id.tv_version_badge);
        cardHeroToggle = activity.findViewById(R.id.card_hero_toggle);
        tvHeroSubtitle = activity.findViewById(R.id.tv_hero_subtitle);

        cardServiceStatus = activity.findViewById(R.id.card_service_status);
        ivServiceStatus = activity.findViewById(R.id.iv_service_status);
        tvServiceStatus = activity.findViewById(R.id.tv_service_status);
        btnOpenAccessibility = activity.findViewById(R.id.btn_open_accessibility);

        cardNotifPermission = activity.findViewById(R.id.card_notif_permission);
        btnGrantNotif = activity.findViewById(R.id.btn_grant_notif);

        cardInjectionMode = activity.findViewById(R.id.card_injection_mode);
        ivInjectionMode = activity.findViewById(R.id.iv_injection_mode);
        tvInjectionMode = activity.findViewById(R.id.tv_injection_mode);
        tvEngineBadge = activity.findViewById(R.id.tv_engine_badge);
        tvInjectionModeNote = activity.findViewById(R.id.tv_injection_mode_note);
        tvToggleDiag = activity.findViewById(R.id.tv_toggle_diag);
        containerDiagDetails = activity.findViewById(R.id.container_diag_details);
        tvBridgeDiag = activity.findViewById(R.id.tv_bridge_diag);
        btnCopyDiagLog = activity.findViewById(R.id.btn_copy_diag_log);
        containerBridgeActions = activity.findViewById(R.id.container_bridge_actions);
        btnCopyAdbCmd = activity.findViewById(R.id.btn_copy_adb_cmd);
        btnReconnectBridge = activity.findViewById(R.id.btn_reconnect_bridge);
    }

    @SuppressWarnings("deprecation")
    void showVersionBadge() {
        if (tvVersionBadge == null) {
            return;
        }
        try {
            PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            tvVersionBadge.setText("v" + info.versionName + " • b" + code);
        } catch (Throwable t) {
            Diag.error("Settings", "getPackageInfo failed", t);
        }
    }

    void wireListeners(final Switch switchEnabled) {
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

        btnCopyDiagLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager)
                        activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(
                            "Touchpad Cursor Diagnostics",
                            TouchpadAccessibilityService.getFullDiagnosticReport()));
                    Toast.makeText(activity, R.string.toast_diag_log_copied, Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnOpenAccessibility.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        btnGrantNotif.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33) {
                    activity.requestPermissions(
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            reqPostNotifications);
                }
            }
        });

        btnCopyAdbCmd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager)
                        activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(
                            "ADB Mouse Bridge", MouseBridgeDaemon.getAdbStartCommand()));
                    Toast.makeText(activity, R.string.toast_adb_cmd_copied, Toast.LENGTH_LONG).show();
                }
            }
        });

        btnReconnectBridge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!TouchpadAccessibilityService.isServiceRunning()) {
                    Toast.makeText(activity, R.string.toast_enable_service_first, Toast.LENGTH_SHORT).show();
                    return;
                }
                TouchpadAccessibilityService.requestBridgeReconnect();
                btnReconnectBridge.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshCards();
                        MouseBridgeClient.Status st = TouchpadAccessibilityService.getBridgeStatus();
                        if (st == MouseBridgeClient.Status.CONNECTED) {
                            Toast.makeText(activity, R.string.toast_bridge_connected, Toast.LENGTH_SHORT).show();
                        } else if (st == MouseBridgeClient.Status.CONNECTED_NO_EVDEV) {
                            Toast.makeText(activity, R.string.toast_bridge_no_evdev, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.OUTDATED_DAEMON) {
                            Toast.makeText(activity, R.string.toast_bridge_outdated, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.AUTH_FAILED) {
                            Toast.makeText(activity, R.string.toast_bridge_auth_failed, Toast.LENGTH_LONG).show();
                        } else if (st == MouseBridgeClient.Status.DISCONNECTED) {
                            Toast.makeText(activity, R.string.toast_bridge_not_running, Toast.LENGTH_LONG).show();
                        }
                    }
                }, 450L);
            }
        });
    }

    void updateHeroCardStyle(boolean active) {
        if (cardHeroToggle != null) {
            cardHeroToggle.setBackgroundResource(
                    active ? R.drawable.bg_card_hero_active : R.drawable.bg_card_hero_inactive);
        }
        if (tvHeroSubtitle != null) {
            tvHeroSubtitle.setText(active ? R.string.hero_subtitle_active : R.string.pref_enabled_summary);
            tvHeroSubtitle.setTextColor(activity.getColor(
                    active ? R.color.accent_on_container : R.color.text_secondary));
        }
    }

    void refreshCards() {
        boolean running = TouchpadAccessibilityService.isServiceRunning();
        if (running) {
            cardServiceStatus.setBackgroundResource(R.drawable.bg_status_ok);
            ivServiceStatus.setImageResource(R.drawable.ic_check_circle);
            tvServiceStatus.setTextColor(activity.getColor(R.color.status_ok_text));
            tvServiceStatus.setText(R.string.status_service_active);
            btnOpenAccessibility.setVisibility(View.GONE);
        } else {
            cardServiceStatus.setBackgroundResource(R.drawable.bg_status_warn);
            ivServiceStatus.setImageResource(R.drawable.ic_warning);
            tvServiceStatus.setTextColor(activity.getColor(R.color.status_warn_text));
            tvServiceStatus.setText(R.string.status_service_inactive);
            btnOpenAccessibility.setVisibility(View.VISIBLE);
        }

        if (Build.VERSION.SDK_INT >= 33
                && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            cardNotifPermission.setVisibility(View.VISIBLE);
        } else {
            cardNotifPermission.setVisibility(View.GONE);
        }

        MouseBridgeClient.Status bridgeStatus = TouchpadAccessibilityService.getBridgeStatus();
        if (tvBridgeDiag != null) {
            String summary = TouchpadAccessibilityService.getDiagnosticSummary();
            String tail = Diag.dumpTail(10);
            tvBridgeDiag.setText(tail.isEmpty() ? summary : (summary + "\n\n" + tail));
        }
        updateDiagVisibility();

        SettingsUiModel.EngineCardState card = SettingsUiModel.resolveEngineCard(running, bridgeStatus);
        applyEngineCardState(card);
    }

    private void updateDiagVisibility() {
        if (containerDiagDetails != null) {
            containerDiagDetails.setVisibility(diagExpanded ? View.VISIBLE : View.GONE);
        }
        if (tvToggleDiag != null) {
            tvToggleDiag.setText(diagExpanded ? R.string.diag_hide : R.string.diag_show);
        }
    }

    private void applyEngineCardState(SettingsUiModel.EngineCardState card) {
        int cardBgRes;
        int iconRes;
        int textColorRes;
        int badgeBgRes;
        if (card.tone == SettingsUiModel.CardTone.OK) {
            cardBgRes = R.drawable.bg_status_ok;
            iconRes = R.drawable.ic_check_circle;
            textColorRes = R.color.status_ok_text;
            badgeBgRes = R.drawable.bg_badge_ok;
        } else if (card.tone == SettingsUiModel.CardTone.WARN) {
            cardBgRes = R.drawable.bg_status_warn;
            iconRes = R.drawable.ic_warning;
            textColorRes = R.color.status_warn_text;
            badgeBgRes = R.drawable.bg_badge_warn;
        } else {
            cardBgRes = R.drawable.bg_status_info;
            iconRes = R.drawable.ic_bolt;
            textColorRes = R.color.status_info_text;
            badgeBgRes = R.drawable.bg_badge_info;
        }

        int badgeTextRes;
        int titleRes;
        int noteRes;
        switch (card.kind) {
            case SERVICE_PENDING:
                badgeTextRes = R.string.badge_pending;
                titleRes = R.string.injection_mode_pending;
                noteRes = R.string.injection_mode_split_note;
                break;
            case BRIDGE_V5_EVDEV:
                badgeTextRes = R.string.badge_v5;
                titleRes = R.string.injection_mode_mouse_bridge;
                noteRes = R.string.injection_mode_bridge_note;
                break;
            case BRIDGE_NO_EVDEV:
                badgeTextRes = R.string.badge_partial;
                titleRes = R.string.injection_mode_bridge_no_evdev;
                noteRes = R.string.injection_mode_no_evdev_note;
                break;
            case BRIDGE_OUTDATED:
                badgeTextRes = R.string.badge_update;
                titleRes = R.string.injection_mode_bridge_outdated;
                noteRes = R.string.injection_mode_outdated_note;
                break;
            case BRIDGE_AUTH_FAILED:
                badgeTextRes = R.string.badge_auth;
                titleRes = R.string.injection_mode_bridge_auth_failed;
                noteRes = R.string.injection_mode_auth_failed_note;
                break;
            case BRIDGE_SECURITY_BLOCKED:
                badgeTextRes = R.string.badge_blocked;
                titleRes = R.string.injection_mode_bridge_security;
                noteRes = R.string.injection_mode_security_note;
                break;
            case FALLBACK_SPLIT_HOLE:
            default:
                badgeTextRes = R.string.badge_fallback;
                titleRes = R.string.injection_mode_split_hole;
                noteRes = R.string.injection_mode_split_note;
                break;
        }

        cardInjectionMode.setBackgroundResource(cardBgRes);
        ivInjectionMode.setImageResource(iconRes);
        int textColor = activity.getColor(textColorRes);
        tvInjectionMode.setTextColor(textColor);
        tvEngineBadge.setBackgroundResource(badgeBgRes);
        tvEngineBadge.setTextColor(textColor);
        tvEngineBadge.setText(badgeTextRes);
        tvInjectionMode.setText(titleRes);
        tvInjectionModeNote.setText(noteRes);
        containerBridgeActions.setVisibility(card.showBridgeActions ? View.VISIBLE : View.GONE);
    }
}
