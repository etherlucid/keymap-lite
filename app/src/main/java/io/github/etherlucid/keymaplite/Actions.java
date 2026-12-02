package io.github.etherlucid.keymaplite;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

/** Performs the actions of a key map. */
final class Actions {
    private Actions() {
    }

    static boolean isSupportedSystemAction(String id) {
        return globalAction(id) != 0 || "open_menu".equals(id);
    }

    private static int globalAction(String id) {
        switch (id) {
            case "go_back":
                return AccessibilityService.GLOBAL_ACTION_BACK;
            case "go_home":
                return AccessibilityService.GLOBAL_ACTION_HOME;
            case "open_recents":
                return AccessibilityService.GLOBAL_ACTION_RECENTS;
            case "toggle_notification_drawer":
            case "expand_notification_drawer":
                return AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
            case "expand_quick_settings":
                return AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS;
            case "show_power_menu":
                return AccessibilityService.GLOBAL_ACTION_POWER_DIALOG;
            case "lock_device":
                return Build.VERSION.SDK_INT >= 28 ? AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN : 0;
            case "screenshot":
                return Build.VERSION.SDK_INT >= 28 ? AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT : 0;
            case "collapse_status_bar":
                return Build.VERSION.SDK_INT >= 31 ? AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE : 0;
            default:
                return 0;
        }
    }

    /** Performs a one-off action (a short tap for key actions). */
    static void perform(RemapService service, KeyMaps.Action action) {
        switch (action.type) {
            case "SYSTEM_ACTION": {
                if ("open_menu".equals(action.data)) {
                    tapKey(service, KeyEvent.KEYCODE_MENU, 0);
                    return;
                }
                int global = globalAction(action.data);
                if (global != 0 && !service.performGlobalAction(global)) {
                    Log.w(Injector.TAG, "global action failed: " + action.data);
                }
                return;
            }
            case "KEY_EVENT":
                tapKey(service, Integer.parseInt(action.data), action.metaState);
                return;
            case "APP":
                openApp(service, action.data);
                return;
            default:
                Log.w(Injector.TAG, "unsupported action " + action.type);
        }
    }

    static void tapKey(RemapService service, int keyCode, int metaState) {
        long now = SystemClock.uptimeMillis();
        sendKey(service, Injector.keyEvent(now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState));
        sendKey(service, Injector.keyEvent(now, KeyEvent.ACTION_UP, keyCode, 0, metaState));
    }

    static void sendKey(RemapService service, KeyEvent event) {
        // Keys sent by software skip accessibility services on this system, so other key maps
        // (like "Home opens my launcher") get to see the key here before it is sent.
        if (service.dispatchVirtual(event)) return;
        service.noteInjected(event);
        if (!Injector.inject(event)) {
            service.forgetInjected(event);
            service.reportInjectionFailure();
        }
    }

    private static void openApp(RemapService service, String packageName) {
        PackageManager pm = service.getPackageManager();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(packageName);
        if (intent == null) intent = pm.getLaunchIntentForPackage(packageName);
        if (intent == null) {
            Log.w(Injector.TAG, "no launcher activity for " + packageName);
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            service.startActivity(intent);
        } catch (Throwable t) {
            Log.w(Injector.TAG, "cannot open " + packageName, t);
        }
    }
}
