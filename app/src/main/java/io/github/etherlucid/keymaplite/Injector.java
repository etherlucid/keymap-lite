package io.github.etherlucid.keymaplite;

import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Method;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

/**
 * Sends key presses through Shizuku: the input manager is called with the shell's permission to
 * inject events, which a normal app does not have. No separate process is started.
 */
final class Injector {
    static final String TAG = "KeyMapLite";
    private static final int INJECT_ASYNC = 0;

    private static Object inputManager;
    private static Method injectMethod;

    private Injector() {
    }

    static boolean shizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean shizukuGranted() {
        try {
            return shizukuRunning() && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static synchronized boolean prepare() {
        if (injectMethod != null) return true;
        if (!shizukuGranted()) return false;
        try {
            if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("");
            IBinder binder = new ShizukuBinderWrapper(SystemServiceHelper.getSystemService("input"));
            Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
            inputManager = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            injectMethod = inputManager.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "cannot reach the input manager through Shizuku", t);
            inputManager = null;
            injectMethod = null;
            return false;
        }
    }

    /** Forgets the connection, e.g. after Shizuku restarted. */
    static synchronized void reset() {
        inputManager = null;
        injectMethod = null;
    }

    static KeyEvent keyEvent(long downTime, int action, int keyCode, int repeat, int metaState) {
        return new KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, repeat, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
    }

    static boolean inject(KeyEvent event) {
        if (!prepare()) return false;
        try {
            Object ok = injectMethod.invoke(inputManager, event, INJECT_ASYNC);
            return !(ok instanceof Boolean) || (Boolean) ok;
        } catch (Throwable t) {
            Log.w(TAG, "key injection failed", t);
            reset();
            return false;
        }
    }
}
