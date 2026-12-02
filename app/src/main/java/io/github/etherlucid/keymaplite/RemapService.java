package io.github.etherlucid.keymaplite;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import rikka.shizuku.Shizuku;

/**
 * Catches remote buttons and performs the imported key maps.
 *
 * Matching follows Key Mapper: a key map for a specific remote takes priority over one for "any
 * device" on the same button (in Key Mapper the specific remote's button never reaches the other
 * key maps). Keys this app sends itself are checked again, so one key map can feed another (the
 * Back button sending Home, which the "open my launcher" key map then catches), but never the
 * key map that sent them.
 */
public final class RemapService extends AccessibilityService {
    private static final long INJECTED_TTL_MS = 3_000;
    /** Holding the physical Home button this long pauses or resumes all remapping. */
    static final long PAUSE_HOLD_MS = 10_000;

    private static volatile RemapService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private KeyMaps keyMaps = KeyMaps.empty();
    private String foregroundPackage = "";
    private long lastFailureToast = 0;
    private boolean paused;
    private Runnable pauseHoldTimer;

    /** Physical presses being handled, by device id and key code. */
    private final Map<Long, Press> presses = new HashMap<>();
    /** A finished first press waiting to see whether a second one makes it a double press. */
    private Press pendingDouble;
    /** Key events this app injected, with the key map that sent them. */
    private final List<Injected> injected = new ArrayList<>();
    /** Key map whose actions are being performed right now (for injected events). */
    private String performingUid;

    private static final class Injected {
        int keyCode;
        int action;
        long downTime;
        String sourceUid;
        long at;
    }

    private final class Press {
        long id;
        int keyCode;
        boolean consume;
        List<KeyMaps.KeyMap> shortMaps = new ArrayList<>();
        List<KeyMaps.KeyMap> longMaps = new ArrayList<>();
        List<KeyMaps.KeyMap> doubleMaps = new ArrayList<>();
        boolean shortStarted;
        boolean longStarted;
        boolean secondOfDouble;
        Runnable longTimer;
        Runnable doubleTimer;
        final List<Runnable> releases = new ArrayList<>();
        final List<Runnable> repeats = new ArrayList<>();
    }

    static RemapService get() {
        return instance;
    }

    /** A button press captured for the editor. */
    static final class Recorded {
        int keyCode;
        int scanCode;
        String deviceName;
        int vendor;
        int product;
    }

    interface Recorder {
        void onRecorded(Recorded key);
    }

    private Recorder recorder;
    private long recordedId = Long.MIN_VALUE;

    /** The next button pressed (on any remote) goes to the editor instead of being remapped. */
    void startRecording(Recorder callback) {
        recorder = callback;
    }

    void stopRecording() {
        recorder = null;
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        reload();
        Shizuku.addBinderReceivedListenerSticky(Injector::reset);
        Shizuku.addBinderDeadListener(Injector::reset);
        Log.i(Injector.TAG, "service connected, " + keyMaps.maps.size() + " key maps");
    }

    @Override
    public void onDestroy() {
        instance = null;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    void reload() {
        keyMaps = Storage.load(this);
        paused = Storage.paused(this);
        cancelPresses();
        int usable = 0;
        for (KeyMaps.KeyMap m : keyMaps.maps) if (m.usable()) usable++;
        Log.i(Injector.TAG, "loaded " + keyMaps.maps.size() + " key maps (" + usable + " active), shizuku="
                + (Injector.shizukuGranted() ? "allowed" : Injector.shizukuRunning() ? "not allowed" : "not running"));
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String name = pkg.toString();
        // This app's own screens count as the app in front (ignoring them left the previous app
        // "in front", so conditions on it were wrong). The keyboard pops over apps, so it does not.
        if (isInputMethod(name)) return;
        CharSequence cls = event.getClassName();
        if (cls != null && cls.toString().startsWith("android.widget.Toast")) return;
        foregroundPackage = name;
    }

    private boolean isInputMethod(String pkg) {
        String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return ime != null && ime.startsWith(pkg + "/");
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        String sourceUid = takeInjected(event);
        boolean ours = sourceUid != null;
        if (!ours) trackPauseHold(event);
        if (Storage.logKeys(this)) {
            InputDevice d = event.getDevice();
            Log.i(Injector.TAG, "key " + KeyEvent.keyCodeToString(event.getKeyCode()) + " scan=" + event.getScanCode()
                    + " action=" + event.getAction() + " repeat=" + event.getRepeatCount()
                    + " device=" + (d == null ? "?" : d.getName()) + (ours ? " (sent by this app)" : "")
                    + " app=" + foregroundPackage);
        }
        long id = ((long) event.getDeviceId() << 32) | (event.getKeyCode() & 0xffffffffL);
        if (id == recordedId) {
            if (event.getAction() == KeyEvent.ACTION_UP) recordedId = Long.MIN_VALUE;
            return true;
        }
        if (recorder != null && !ours && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            Recorder callback = recorder;
            recorder = null;
            recordedId = id;
            Recorded key = new Recorded();
            key.keyCode = event.getKeyCode();
            key.scanCode = event.getScanCode();
            InputDevice device = event.getDevice();
            key.deviceName = device == null ? null : device.getName();
            key.vendor = device == null ? 0 : device.getVendorId();
            key.product = device == null ? 0 : device.getProductId();
            handler.post(() -> callback.onRecorded(key));
            return true;
        }
        if (paused || keyMaps.maps.isEmpty()) return false;

        switch (event.getAction()) {
            case KeyEvent.ACTION_DOWN:
                if (event.getRepeatCount() > 0) {
                    Press press = presses.get(id);
                    return press != null && press.consume;
                }
                return onDown(event, id, sourceUid);
            case KeyEvent.ACTION_UP:
                return onUp(id);
            default:
                Press press = presses.get(id);
                return press != null && press.consume;
        }
    }

    private boolean onDown(KeyEvent event, long id, String excludeUid) {
        // Second press of a double press?
        if (pendingDouble != null && pendingDouble.id == id) {
            Press first = pendingDouble;
            pendingDouble = null;
            handler.removeCallbacks(first.doubleTimer);
            Press press = newPress(id, event.getKeyCode(), first.consume);
            press.secondOfDouble = true;
            presses.put(id, press);
            for (KeyMaps.KeyMap map : first.doubleMaps) start(press, map);
            return press.consume;
        }
        flushPendingDouble();

        Press press = match(event, id, excludeUid);
        if (press == null) return false;
        presses.put(id, press);

        if (press.longMaps.isEmpty() && press.doubleMaps.isEmpty()) {
            press.shortStarted = true;
            for (KeyMaps.KeyMap map : press.shortMaps) start(press, map);
        } else if (!press.longMaps.isEmpty()) {
            int delay = press.longMaps.get(0).longPressDelay;
            press.longTimer = () -> {
                if (presses.get(press.id) != press) return;
                press.longStarted = true;
                for (KeyMaps.KeyMap map : press.longMaps) start(press, map);
            };
            handler.postDelayed(press.longTimer, delay);
        }
        return press.consume;
    }

    private boolean onUp(long id) {
        Press press = presses.remove(id);
        if (press == null) return false;
        if (press.longTimer != null) handler.removeCallbacks(press.longTimer);
        release(press);
        if (press.longStarted || press.shortStarted || press.secondOfDouble) return press.consume;

        if (!press.doubleMaps.isEmpty()) {
            pendingDouble = press;
            press.doubleTimer = () -> {
                if (pendingDouble != press) return;
                pendingDouble = null;
                tapAll(press.shortMaps);
            };
            handler.postDelayed(press.doubleTimer, press.doubleMaps.get(0).doublePressDelay);
        } else {
            tapAll(press.shortMaps);
        }
        return press.consume;
    }

    private void flushPendingDouble() {
        if (pendingDouble == null) return;
        Press press = pendingDouble;
        pendingDouble = null;
        handler.removeCallbacks(press.doubleTimer);
        tapAll(press.shortMaps);
    }

    private Press newPress(long id, int keyCode, boolean consume) {
        Press press = new Press();
        press.id = id;
        press.keyCode = keyCode;
        press.consume = consume;
        return press;
    }

    /** Key maps for this button, the specific-device ones first; null if none applies. */
    private Press match(KeyEvent event, long id, String excludeUid) {
        InputDevice device = event.getDevice();
        List<KeyMaps.KeyMap> specific = new ArrayList<>();
        List<KeyMaps.KeyMap> general = new ArrayList<>();
        for (KeyMaps.KeyMap map : keyMaps.maps) {
            if (!map.usable() || map.uid.equals(excludeUid)) continue;
            if (!map.key.matchesKey(event) || !map.key.matchesDevice(device)) continue;
            if (!map.constraintsHold(foregroundPackage)) continue;
            boolean isSpecific = map.key.evdev
                    || (map.key.deviceId != null && !KeyMaps.ANY_DEVICE.equals(map.key.deviceId));
            (isSpecific ? specific : general).add(map);
        }
        List<KeyMaps.KeyMap> chosen = specific.isEmpty() ? general : specific;
        if (chosen.isEmpty()) return null;
        boolean consume = false;
        Press press = newPress(id, event.getKeyCode(), false);
        for (KeyMaps.KeyMap map : chosen) {
            consume |= map.key.consume;
            switch (map.key.clickType) {
                case KeyMaps.LONG_PRESS:
                    press.longMaps.add(map);
                    break;
                case KeyMaps.DOUBLE_PRESS:
                    press.doubleMaps.add(map);
                    break;
                default:
                    press.shortMaps.add(map);
            }
        }
        press.consume = consume;
        return press;
    }

    /** Starts a key map's actions while its button is held: hold-down keys stay down, repeats repeat. */
    private void start(Press press, KeyMaps.KeyMap map) {
        performingUid = map.uid;
        try {
            for (KeyMaps.Action action : map.actions) {
                if ("KEY_EVENT".equals(action.type) && action.holdDown()) {
                    int code = Integer.parseInt(action.data);
                    long downTime = SystemClock.uptimeMillis();
                    Actions.sendKey(this, Injector.keyEvent(downTime, KeyEvent.ACTION_DOWN, code, 0, action.metaState));
                    press.releases.add(() -> {
                        performingUid = map.uid;
                        Actions.sendKey(this, Injector.keyEvent(downTime, KeyEvent.ACTION_UP, code, 0, action.metaState));
                        performingUid = null;
                    });
                    continue;
                }
                Actions.perform(this, action);
                if (action.repeat()) {
                    Runnable repeat = new Runnable() {
                        @Override
                        public void run() {
                            if (!press.repeats.contains(this)) return;
                            performingUid = map.uid;
                            Actions.perform(RemapService.this, action);
                            performingUid = null;
                            handler.postDelayed(this, KeyMaps.DEFAULT_REPEAT_RATE);
                        }
                    };
                    press.repeats.add(repeat);
                    handler.postDelayed(repeat, KeyMaps.DEFAULT_REPEAT_DELAY);
                }
            }
        } finally {
            performingUid = null;
        }
    }

    private void release(Press press) {
        for (Runnable repeat : press.repeats) handler.removeCallbacks(repeat);
        press.repeats.clear();
        for (Runnable release : press.releases) release.run();
        press.releases.clear();
    }

    private void tapAll(List<KeyMaps.KeyMap> maps) {
        for (KeyMaps.KeyMap map : maps) {
            performingUid = map.uid;
            try {
                for (KeyMaps.Action action : map.actions) Actions.perform(this, action);
            } finally {
                performingUid = null;
            }
        }
    }

    /**
     * Safety switch that works whatever the key maps do: it watches the physical Home button
     * before any key map, so holding it for 10 seconds always pauses (or resumes) remapping.
     */
    private void trackPauseHold(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_HOME) return;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (pauseHoldTimer != null) handler.removeCallbacks(pauseHoldTimer);
            pauseHoldTimer = () -> {
                pauseHoldTimer = null;
                setPaused(!paused);
            };
            handler.postDelayed(pauseHoldTimer, PAUSE_HOLD_MS);
        } else if (event.getAction() == KeyEvent.ACTION_UP && pauseHoldTimer != null) {
            handler.removeCallbacks(pauseHoldTimer);
            pauseHoldTimer = null;
        }
    }

    boolean isPaused() {
        return paused;
    }

    void setPaused(boolean value) {
        paused = value;
        Storage.setPaused(this, value);
        cancelPresses();
        Log.i(Injector.TAG, value ? "remapping paused" : "remapping resumed");
        Toast.makeText(this, value
                ? "KeyMap Lite paused: buttons work normally. Hold Home 10 seconds to resume."
                : "KeyMap Lite resumed", Toast.LENGTH_LONG).show();
    }

    /** Stops repeats, lets go of held keys and forgets presses in progress. */
    private void cancelPresses() {
        for (Press press : new ArrayList<>(presses.values())) {
            if (press.longTimer != null) handler.removeCallbacks(press.longTimer);
            release(press);
        }
        presses.clear();
        if (pendingDouble != null && pendingDouble.doubleTimer != null) handler.removeCallbacks(pendingDouble.doubleTimer);
        pendingDouble = null;
    }

    private int virtualDepth;

    /**
     * Runs a key this app is about to send through the key maps, as if it came from a remote
     * (Key Mapper sends keys through a virtual device that its own key maps see). The key map
     * sending it is left out, and chains are limited so two key maps cannot loop forever.
     *
     * @return true if a key map took the key, so it should not be sent
     */
    boolean dispatchVirtual(KeyEvent event) {
        if (paused || keyMaps.maps.isEmpty() || virtualDepth >= 4) return false;
        String source = performingUid == null ? "" : performingUid;
        long id = ((long) event.getDeviceId() << 32) | (event.getKeyCode() & 0xffffffffL);
        if (Storage.logKeys(this)) {
            Log.i(Injector.TAG, "sent key " + KeyEvent.keyCodeToString(event.getKeyCode()) + " action="
                    + event.getAction() + " checked against key maps, app=" + foregroundPackage);
        }
        virtualDepth++;
        try {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() > 0) {
                    Press press = presses.get(id);
                    return press != null && press.consume;
                }
                Press press = match(event, id, source);
                if (press == null) return false;
                presses.put(id, press);
                if (press.longMaps.isEmpty() && press.doubleMaps.isEmpty()) {
                    press.shortStarted = true;
                    for (KeyMaps.KeyMap map : press.shortMaps) start(press, map);
                } else if (!press.longMaps.isEmpty()) {
                    press.longTimer = () -> {
                        if (presses.get(press.id) != press) return;
                        press.longStarted = true;
                        for (KeyMaps.KeyMap map : press.longMaps) start(press, map);
                    };
                    handler.postDelayed(press.longTimer, press.longMaps.get(0).longPressDelay);
                }
                return press.consume;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) return onUp(id);
            return false;
        } finally {
            virtualDepth--;
            performingUid = source.isEmpty() ? null : source;
        }
    }

    void noteInjected(KeyEvent event) {
        Injected entry = new Injected();
        entry.keyCode = event.getKeyCode();
        entry.action = event.getAction();
        entry.downTime = event.getDownTime();
        entry.sourceUid = performingUid == null ? "" : performingUid;
        entry.at = SystemClock.uptimeMillis();
        synchronized (injected) {
            injected.add(entry);
        }
    }

    void forgetInjected(KeyEvent event) {
        synchronized (injected) {
            for (Iterator<Injected> it = injected.iterator(); it.hasNext(); ) {
                Injected e = it.next();
                if (e.keyCode == event.getKeyCode() && e.action == event.getAction() && e.downTime == event.getDownTime()) {
                    it.remove();
                    return;
                }
            }
        }
    }

    /** The key map that sent this event, "" if this app sent it outside a key map, null if not ours. */
    private String takeInjected(KeyEvent event) {
        long now = SystemClock.uptimeMillis();
        synchronized (injected) {
            for (Iterator<Injected> it = injected.iterator(); it.hasNext(); ) {
                Injected e = it.next();
                if (now - e.at > INJECTED_TTL_MS) {
                    it.remove();
                } else if (e.keyCode == event.getKeyCode() && e.action == event.getAction()
                        && e.downTime == event.getDownTime()) {
                    it.remove();
                    return e.sourceUid;
                }
            }
        }
        return null;
    }

    void reportInjectionFailure() {
        long now = SystemClock.uptimeMillis();
        if (now - lastFailureToast < 60_000) return;
        lastFailureToast = now;
        handler.post(() -> Toast.makeText(this,
                "KeyMap Lite: cannot send keys. Check that Shizuku is running and allowed.",
                Toast.LENGTH_LONG).show());
    }
}
