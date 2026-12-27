package io.github.etherlucid.keymaplite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Creates or edits one key map. The key map is edited in Key Mapper's format, so fields this
 * screen does not show are kept as they are.
 */
public final class EditActivity extends Activity {
    static final String EXTRA_UID = "uid";
    private static final long RECORD_TIMEOUT_MS = 10_000;

    private KeyMaps all;
    private JSONObject draft;
    private boolean isNew;
    private LinearLayout content;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Remote of the last recorded (or loaded) button, to switch between "this remote" and "any". */
    private String deviceName;
    private int vendor;
    private int product;

    private static final String[][] COMMON_KEYS = {
            {"Enter", "ENTER"}, {"Tab", "TAB"}, {"Menu", "MENU"}, {"Space", "SPACE"}, {"Escape", "ESCAPE"},
            {"Back key", "BACK"}, {"Home key", "HOME"}, {"Notification key (quick panel)", "NOTIFICATION"},
            {"D-pad up", "DPAD_UP"}, {"D-pad down", "DPAD_DOWN"}, {"D-pad left", "DPAD_LEFT"},
            {"D-pad right", "DPAD_RIGHT"}, {"D-pad center (OK)", "DPAD_CENTER"},
            {"Play/Pause", "MEDIA_PLAY_PAUSE"}, {"Next track", "MEDIA_NEXT"}, {"Previous track", "MEDIA_PREVIOUS"},
            {"Fast forward", "MEDIA_FAST_FORWARD"}, {"Rewind", "MEDIA_REWIND"},
            {"Mute", "VOLUME_MUTE"}, {"Volume up", "VOLUME_UP"}, {"Volume down", "VOLUME_DOWN"},
            {"Page up", "PAGE_UP"}, {"Page down", "PAGE_DOWN"}, {"Search", "SEARCH"}, {"Settings", "SETTINGS"},
            {"Captions", "CAPTIONS"}, {"Guide", "GUIDE"}, {"Gamepad Select", "BUTTON_SELECT"},
            {"Gamepad A", "BUTTON_A"}, {"Gamepad B", "BUTTON_B"},
    };

    private static final String[][] SYSTEM_ACTIONS = {
            {"Back", "go_back"}, {"Home", "go_home"}, {"Recent apps", "open_recents"},
            {"Notifications", "toggle_notification_drawer"}, {"Quick settings", "expand_quick_settings"},
            {"Power menu", "show_power_menu"},
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(0x1b, 0x22, 0x26));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(32), dp(24), dp(32), dp(24));
        scroll.addView(content);
        setContentView(scroll);

        all = Storage.load(this);
        String uid = getIntent().getStringExtra(EXTRA_UID);
        try {
            KeyMaps.KeyMap existing = uid == null ? null : all.find(uid);
            if (existing != null) {
                draft = new JSONObject(existing.raw.toString());
                JSONObject key = key();
                if (key != null && key.has("deviceProduct")) {
                    deviceName = key.optString("deviceName", null);
                    vendor = key.optInt("deviceVendor");
                    product = key.optInt("deviceProduct");
                }
            } else {
                isNew = true;
                draft = newDraft();
            }
        } catch (JSONException e) {
            Toast.makeText(this, "Cannot open this key map: " + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        render();
    }

    @Override
    protected void onDestroy() {
        RemapService service = RemapService.get();
        if (service != null) service.stopRecording();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private JSONObject newDraft() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", all.nextId());
        o.put("uid", UUID.randomUUID().toString());
        o.put("name", "");
        o.put("isEnabled", true);
        o.put("flags", 0);
        JSONObject trigger = new JSONObject();
        trigger.put("extras", new JSONArray());
        trigger.put("flags", 0);
        trigger.put("mode", KeyMaps.TRIGGER_MODE_UNDEFINED);
        trigger.put("keys", new JSONArray());
        o.put("trigger", trigger);
        o.put("actionList", new JSONArray());
        o.put("constraintList", new JSONArray());
        o.put("constraintGroups", new JSONArray());
        o.put("constraintMode", KeyMaps.CONSTRAINT_MODE_AND);
        return o;
    }

    private void render() {
        // Rebuilding the screen drops focus, so note which row had it and give it back.
        View focused = content.findFocus();
        Object focusTag = focused == null ? null : focused.getTag();
        content.removeAllViews();
        KeyMaps.KeyMap m;
        try {
            m = KeyMaps.parseKeyMap(draft);
        } catch (JSONException e) {
            Toast.makeText(this, "Broken key map: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        heading(isNew ? "New mapping" : "Edit mapping");

        Button first = row("Label", m.name == null || m.name.isEmpty() ? "(none)" : m.name, v -> editLabel(m));
        row("Group", all.groupPath(m.groupUid), v -> chooseGroup());
        row("Button", m.key == null ? "Not set: select to record" : buttonName(m.key), v -> record());
        if (m.key != null) {
            row("Remote", m.key.evdev || (m.key.deviceId != null && !KeyMaps.ANY_DEVICE.equals(m.key.deviceId))
                    ? m.key.describeDevice() + " only" : "Any remote", v -> toggleRemote(m));
            row("Press", m.key.clickType == KeyMaps.LONG_PRESS ? "Long press"
                    : m.key.clickType == KeyMaps.DOUBLE_PRESS ? "Double press" : "Short press", v -> choosePress());
        }

        StringBuilder actions = new StringBuilder();
        for (KeyMaps.Action a : m.actions) actions.append(actions.length() > 0 ? ", " : "").append(a.describe());
        KeyMaps.Action keyAction = m.actions.size() == 1 && "KEY_EVENT".equals(m.actions.get(0).type) ? m.actions.get(0) : null;
        if (keyAction != null) {
            // The key alone; its modifiers and hold behaviour have their own rows below.
            actions.setLength(0);
            actions.append("Key ").append(KeyEvent.keyCodeToString(Integer.parseInt(keyAction.data)).replace("KEYCODE_", ""));
        }
        row("Action", actions.length() == 0 ? "Not set" : actions.toString(), v -> chooseAction());
        if (keyAction != null) {
            row("Modifiers", modifiers(keyAction.metaState), v -> chooseModifiers(keyAction.metaState));
            row("While held", keyAction.holdDown() ? "Hold the key down" : keyAction.repeat() ? "Repeat" : "Press once",
                    v -> chooseHold());
        }

        StringBuilder conditions = new StringBuilder();
        for (KeyMaps.Constraint c : m.constraints) conditions.append(conditions.length() > 0 ? ", " : "").append(c.describe());
        row("Condition", conditions.length() == 0 ? "Always" : conditions.toString(), v -> chooseCondition());
        row("Enabled", m.enabled ? "Yes" : "No", v -> {
            put(draft, "isEnabled", !m.enabled);
            render();
        });

        if (m.unsupported != null && m.key != null && !m.actions.isEmpty()) {
            text("Not usable here: " + m.unsupported, Color.rgb(0xff, 0xb7, 0x4d));
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(0, dp(16), 0, 0);
        content.addView(buttons);
        button(buttons, "Save", v -> save());
        if (!isNew) button(buttons, "Delete", v -> confirmDelete(m));
        button(buttons, "Cancel", v -> finish());
        View previous = focusTag == null ? null : content.findViewWithTag(focusTag);
        (previous == null ? first : previous).requestFocus();
    }

    private String buttonName(KeyMaps.TriggerKey key) {
        String name = key.keyCode == KeyEvent.KEYCODE_UNKNOWN ? "scan code " + key.scanCode
                : KeyEvent.keyCodeToString(key.keyCode).replace("KEYCODE_", "");
        return name;
    }

    // ---- Label and group ----

    private void editLabel(KeyMaps.KeyMap m) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setText(m.name == null ? "" : m.name);
        new AlertDialog.Builder(this).setTitle("Label").setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    put(draft, "name", input.getText().toString().trim());
                    render();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseGroup() {
        List<String[]> groups = all.groupTitles();
        String[] labels = new String[groups.size() + 2];
        for (int i = 0; i < groups.size(); i++) labels[i] = groups.get(i)[1];
        labels[groups.size()] = "No group";
        labels[groups.size() + 1] = "New group…";
        new AlertDialog.Builder(this).setTitle("Group").setItems(labels, (d, which) -> {
            if (which < groups.size()) {
                put(draft, "group_uid", groups.get(which)[0]);
                render();
            } else if (which == groups.size()) {
                draft.remove("group_uid");
                render();
            } else {
                EditText input = new EditText(this);
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
                new AlertDialog.Builder(this).setTitle("New group").setView(input)
                        .setPositiveButton("OK", (d2, w) -> {
                            String name = input.getText().toString().trim();
                            if (name.isEmpty()) return;
                            try {
                                put(draft, "group_uid", all.addGroup(name));
                            } catch (JSONException e) {
                                toast(e.getMessage());
                            }
                            render();
                        })
                        .setNegativeButton("Cancel", null).show();
            }
        }).show();
    }

    // ---- Trigger ----

    private JSONObject key() {
        JSONObject trigger = draft.optJSONObject("trigger");
        JSONArray keys = trigger == null ? null : trigger.optJSONArray("keys");
        return keys == null || keys.length() == 0 ? null : keys.optJSONObject(0);
    }

    private void record() {
        RemapService service = RemapService.get();
        if (service == null) {
            toast("Turn on the remapping service first (Accessibility settings).");
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Record a button")
                .setMessage("Press the button on your remote now.").setCancelable(false).create();
        Runnable timeout = () -> {
            service.stopRecording();
            if (dialog.isShowing()) dialog.dismiss();
            toast("No button pressed.");
        };
        service.startRecording(key -> {
            handler.removeCallbacks(timeout);
            if (dialog.isShowing()) dialog.dismiss();
            setRecordedKey(key);
        });
        dialog.show();
        handler.postDelayed(timeout, RECORD_TIMEOUT_MS);
    }

    private void setRecordedKey(RemapService.Recorded recorded) {
        try {
            JSONObject old = key();
            int clickType = old == null ? KeyMaps.SHORT_PRESS : old.optInt("clickType", KeyMaps.SHORT_PRESS);
            boolean anyDevice = old != null && KeyMaps.ANY_DEVICE.equals(old.optString("deviceId"));
            deviceName = recorded.deviceName;
            vendor = recorded.vendor;
            product = recorded.product;
            setKey(recorded.keyCode, recorded.scanCode, clickType, anyDevice || deviceName == null);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
        render();
    }

    private void setKey(int keyCode, int scanCode, int clickType, boolean anyDevice) throws JSONException {
        JSONObject key = new JSONObject();
        boolean useScanCode = keyCode == KeyEvent.KEYCODE_UNKNOWN;
        key.put("clickType", clickType);
        key.put("keyCode", keyCode);
        key.put("scanCode", scanCode);
        key.put("uid", UUID.randomUUID().toString());
        if (anyDevice) {
            key.put("deviceId", KeyMaps.ANY_DEVICE);
            key.put("flags", useScanCode ? KeyMaps.KEYEVENT_FLAG_DETECT_WITH_SCAN_CODE : 0);
        } else {
            key.put("deviceName", deviceName);
            key.put("deviceBus", 5);
            key.put("deviceVendor", vendor);
            key.put("deviceProduct", product);
            key.put("flags", useScanCode ? KeyMaps.EVDEV_FLAG_DETECT_WITH_SCAN_CODE : 0);
        }
        JSONObject trigger = draft.getJSONObject("trigger");
        trigger.put("mode", KeyMaps.TRIGGER_MODE_UNDEFINED);
        trigger.put("keys", new JSONArray().put(key));
    }

    private void toggleRemote(KeyMaps.KeyMap m) {
        boolean specific = m.key.evdev || (m.key.deviceId != null && !KeyMaps.ANY_DEVICE.equals(m.key.deviceId));
        if (!specific && deviceName == null) {
            toast("Record the button again to tie it to a remote.");
            return;
        }
        try {
            setKey(m.key.keyCode, m.key.scanCode, m.key.clickType, specific);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
        render();
    }

    private void choosePress() {
        String[] labels = {"Short press", "Long press", "Double press"};
        new AlertDialog.Builder(this).setTitle("Press").setItems(labels, (d, which) -> {
            JSONObject key = key();
            if (key != null) put(key, "clickType", which);
            render();
        }).show();
    }

    // ---- Action ----

    private void chooseAction() {
        List<String> labels = new ArrayList<>();
        for (String[] a : SYSTEM_ACTIONS) labels.add(a[0]);
        labels.add("Send a key…");
        labels.add("Open an app…");
        new AlertDialog.Builder(this).setTitle("Action").setItems(labels.toArray(new String[0]), (d, which) -> {
            if (which < SYSTEM_ACTIONS.length) {
                setAction("SYSTEM_ACTION", SYSTEM_ACTIONS[which][1], 0, null);
            } else if (which == SYSTEM_ACTIONS.length) {
                chooseKey();
            } else {
                chooseApp("Open an app", (pkg, name) -> setAction("APP", pkg, 0, name));
            }
        }).show();
    }

    private void chooseKey() {
        String[] labels = new String[COMMON_KEYS.length + 2];
        labels[0] = "Record a key from a remote";
        for (int i = 0; i < COMMON_KEYS.length; i++) labels[i + 1] = COMMON_KEYS[i][0];
        labels[labels.length - 1] = "Other key (by name or number)…";
        new AlertDialog.Builder(this).setTitle("Send a key").setItems(labels, (d, which) -> {
            if (which == 0) {
                recordKeyToSend();
            } else if (which == labels.length - 1) {
                EditText input = new EditText(this);
                input.setHint("e.g. ENTER, MEDIA_PLAY or 66");
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
                new AlertDialog.Builder(this).setTitle("Key").setView(input)
                        .setPositiveButton("OK", (d2, w) -> {
                            int code = parseKeyCode(input.getText().toString());
                            if (code <= 0) toast("Unknown key.");
                            else setAction("KEY_EVENT", String.valueOf(code), 0, null);
                        })
                        .setNegativeButton("Cancel", null).show();
            } else {
                setAction("KEY_EVENT", String.valueOf(KeyEvent.keyCodeFromString("KEYCODE_" + COMMON_KEYS[which - 1][1])), 0, null);
            }
        }).show();
    }

    private void recordKeyToSend() {
        RemapService service = RemapService.get();
        if (service == null) {
            toast("Turn on the remapping service first (Accessibility settings).");
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Key to send")
                .setMessage("Press the key that should be sent.").setCancelable(false).create();
        Runnable timeout = () -> {
            service.stopRecording();
            if (dialog.isShowing()) dialog.dismiss();
        };
        service.startRecording(key -> {
            handler.removeCallbacks(timeout);
            if (dialog.isShowing()) dialog.dismiss();
            if (key.keyCode == KeyEvent.KEYCODE_UNKNOWN) toast("That button has no key code to send.");
            else setAction("KEY_EVENT", String.valueOf(key.keyCode), 0, null);
        });
        dialog.show();
        handler.postDelayed(timeout, RECORD_TIMEOUT_MS);
    }

    private static int parseKeyCode(String text) {
        String t = text.trim().toUpperCase().replace(' ', '_');
        if (t.isEmpty()) return 0;
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
        }
        if (!t.startsWith("KEYCODE_")) t = "KEYCODE_" + t;
        return KeyEvent.keyCodeFromString(t);
    }

    private void setAction(String type, String data, int metaState, String appName) {
        try {
            JSONObject action = new JSONObject();
            action.put("type", type);
            action.put("data", data);
            action.put("flags", 0);
            action.put("uid", UUID.randomUUID().toString());
            JSONArray extras = new JSONArray();
            if (metaState != 0) extras.put(extra("extra_meta_state", String.valueOf(metaState)));
            if (appName != null) extras.put(extra("extra_app_name", appName));
            action.put("extras", extras);
            draft.put("actionList", new JSONArray().put(action));
        } catch (JSONException e) {
            toast(e.getMessage());
        }
        render();
    }

    private JSONObject action() {
        JSONArray list = draft.optJSONArray("actionList");
        return list == null || list.length() == 0 ? null : list.optJSONObject(0);
    }

    private static String modifiers(int meta) {
        String mods = KeyMaps.describeModifiers(meta);
        return mods == null ? "None" : mods;
    }

    private void chooseModifiers(int meta) {
        String[] labels = KeyMaps.MODIFIER_LABELS;
        int[] flags = KeyMaps.MODIFIER_FLAGS;
        boolean[] checked = new boolean[flags.length];
        for (int i = 0; i < flags.length; i++) checked[i] = (meta & flags[i]) != 0;
        new AlertDialog.Builder(this).setTitle("Modifiers")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("OK", (d, w) -> {
                    // Keep any meta bits this list does not show; set exactly the ones ticked.
                    int value = meta;
                    for (int i = 0; i < flags.length; i++) value = checked[i] ? value | flags[i] : value & ~flags[i];
                    JSONObject action = action();
                    if (action == null) return;
                    try {
                        JSONArray extras = action.optJSONArray("extras");
                        JSONArray kept = new JSONArray();
                        if (extras != null) {
                            for (int i = 0; i < extras.length(); i++) {
                                JSONObject e = extras.getJSONObject(i);
                                if (!"extra_meta_state".equals(e.optString("id"))) kept.put(e);
                            }
                        }
                        if (value != 0) kept.put(extra("extra_meta_state", String.valueOf(value)));
                        action.put("extras", kept);
                    } catch (JSONException e) {
                        toast(e.getMessage());
                    }
                    render();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseHold() {
        String[] labels = {"Press once", "Repeat while held", "Hold the key down while held"};
        new AlertDialog.Builder(this).setTitle("While the button is held").setItems(labels, (d, which) -> {
            JSONObject action = action();
            if (action == null) return;
            int flags = action.optInt("flags") & ~(KeyMaps.ACTION_FLAG_REPEAT | KeyMaps.ACTION_FLAG_HOLD_DOWN);
            if (which == 1) flags |= KeyMaps.ACTION_FLAG_REPEAT;
            if (which == 2) flags |= KeyMaps.ACTION_FLAG_HOLD_DOWN;
            put(action, "flags", flags);
            render();
        }).show();
    }

    // ---- Condition ----

    private void chooseCondition() {
        String[] labels = {"Always", "Only when an app is open…", "Except when an app is open…"};
        new AlertDialog.Builder(this).setTitle("Condition").setItems(labels, (d, which) -> {
            if (which == 0) {
                setCondition(null, null, null);
            } else {
                String type = which == 1 ? "constraint_app_foreground" : "constraint_app_not_foreground";
                chooseApp(labels[which].replace("…", ""), (pkg, name) -> setCondition(type, pkg, name));
            }
        }).show();
    }

    private void setCondition(String type, String pkg, String name) {
        try {
            JSONArray list = new JSONArray();
            if (type != null) {
                JSONObject c = new JSONObject();
                c.put("type", type);
                c.put("uid", UUID.randomUUID().toString());
                c.put("extras", new JSONArray().put(extra("extra_package_name", pkg)).put(extra("extra_app_name", name)));
                list.put(c);
            }
            draft.put("constraintList", list);
            draft.put("constraintGroups", new JSONArray());
            draft.put("constraintMode", KeyMaps.CONSTRAINT_MODE_AND);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
        render();
    }

    // ---- Apps ----

    private interface AppChoice {
        void chosen(String packageName, String label);
    }

    private void chooseApp(String title, AppChoice choice) {
        PackageManager pm = getPackageManager();
        List<String[]> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo info : pm.queryIntentActivities(intent, 0)) {
                String pkg = info.activityInfo.packageName;
                if (seen.add(pkg)) apps.add(new String[]{pkg, String.valueOf(info.loadLabel(pm))});
            }
        }
        Collections.sort(apps, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        String[] labels = new String[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i)[1];
        new AlertDialog.Builder(this).setTitle(title).setItems(labels,
                (d, which) -> choice.chosen(apps.get(which)[0], apps.get(which)[1])).show();
    }

    // ---- Save / delete ----

    private void save() {
        try {
            KeyMaps.KeyMap m = KeyMaps.parseKeyMap(draft);
            if (m.key == null) {
                toast("Record a button first.");
                return;
            }
            if (m.actions.isEmpty()) {
                toast("Choose an action first.");
                return;
            }
            all.put(draft);
            Storage.save(this, all);
        } catch (Exception e) {
            toast("Could not save: " + e.getMessage());
            return;
        }
        reloadService();
        finish();
    }

    private void confirmDelete(KeyMaps.KeyMap m) {
        new AlertDialog.Builder(this).setTitle("Delete \"" + m.label() + "\"?")
                .setPositiveButton("Delete", (d, w) -> {
                    try {
                        all.remove(m.uid);
                        Storage.save(this, all);
                    } catch (Exception e) {
                        toast("Could not delete: " + e.getMessage());
                        return;
                    }
                    reloadService();
                    finish();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private static void reloadService() {
        RemapService service = RemapService.get();
        if (service != null) service.reload();
    }

    // ---- Small helpers ----

    private static JSONObject extra(String id, String data) throws JSONException {
        return new JSONObject().put("id", id).put("data", data);
    }

    private void put(JSONObject o, String name, Object value) {
        try {
            o.put(name, value);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
    }

    private void heading(String text) {
        TextView view = text(text, Color.WHITE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, 0, 0, dp(12));
    }

    private TextView text(String text, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setTextColor(color);
        view.setPadding(0, dp(8), 0, dp(4));
        content.addView(view);
        return view;
    }

    private Button row(String label, String value, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label + ":  " + value);
        button.setTag(label);
        button.setAllCaps(false);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setOnClickListener(listener);
        content.addView(button, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return button;
    }

    private void button(LinearLayout parent, String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMarginEnd(dp(12));
        parent.addView(button, params);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
