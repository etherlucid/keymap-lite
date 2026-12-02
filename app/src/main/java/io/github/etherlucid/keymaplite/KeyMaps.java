package io.github.etherlucid.keymaplite;

import android.view.InputDevice;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Key maps read from a Key Mapper backup (data.json). Only what this app can perform is used;
 * everything else is kept as an "unsupported" entry with the reason, so nothing is dropped
 * silently. Labels and groups are kept as they are in Key Mapper.
 */
final class KeyMaps {
    // Key Mapper constants (data/entities/*.kt). Do not change: they are part of its backup format.
    static final int SHORT_PRESS = 0;
    static final int LONG_PRESS = 1;
    static final int DOUBLE_PRESS = 2;
    static final int TRIGGER_MODE_UNDEFINED = 2;
    static final String ANY_DEVICE = "io.github.sds100.keymapper.ANY_DEVICE";
    static final String THIS_DEVICE = "io.github.sds100.keymapper.THIS_DEVICE";
    static final int KEY_FLAG_DO_NOT_CONSUME = 1;
    static final int KEYEVENT_FLAG_DETECT_WITH_SCAN_CODE = 4;
    static final int EVDEV_FLAG_DETECT_WITH_SCAN_CODE = 2;
    static final int ACTION_FLAG_REPEAT = 4;
    static final int ACTION_FLAG_HOLD_DOWN = 8;
    static final int ACTION_FLAG_DISABLED = 64;
    static final int CONSTRAINT_MODE_OR = 0;
    static final int CONSTRAINT_MODE_AND = 1;
    static final int DEFAULT_LONG_PRESS_DELAY = 500;
    static final int DEFAULT_DOUBLE_PRESS_DELAY = 300;
    static final int DEFAULT_REPEAT_DELAY = 400;
    static final int DEFAULT_REPEAT_RATE = 50;

    static final class Group {
        String uid;
        String name;
        String parentUid;
    }

    static final class TriggerKey {
        boolean evdev;
        int keyCode;
        int scanCode = -1;
        boolean useScanCode;
        boolean consume = true;
        String deviceId;      // key event triggers: ANY_DEVICE, THIS_DEVICE or an input device descriptor
        String deviceName;
        int vendor = -1;
        int product = -1;
        int clickType;

        boolean matchesKey(KeyEvent event) {
            return useScanCode && scanCode >= 0 ? event.getScanCode() == scanCode : event.getKeyCode() == keyCode;
        }

        boolean matchesDevice(InputDevice device) {
            if (evdev) {
                // Key Mapper names the raw input node ("Xiaomi RC Consumer Control"), but Android can
                // deliver the same remote's buttons from a sibling node ("Xiaomi RC Keyboard"), so
                // the physical remote is matched by its vendor and product ids.
                if (device == null) return false;
                if (vendor > 0 || product > 0) {
                    return device.getVendorId() == vendor && device.getProductId() == product;
                }
                return deviceName != null && deviceName.equals(device.getName());
            }
            if (deviceId == null || ANY_DEVICE.equals(deviceId)) return true;
            if (THIS_DEVICE.equals(deviceId)) return device == null || !device.isExternal();
            return device != null && deviceId.equals(device.getDescriptor());
        }

        String describeDevice() {
            if (evdev) return deviceName;
            if (deviceId == null || ANY_DEVICE.equals(deviceId)) return "Any device";
            if (THIS_DEVICE.equals(deviceId)) return "This device";
            return deviceName != null ? deviceName : "Device " + deviceId.substring(0, Math.min(6, deviceId.length()));
        }
    }

    static final class Action {
        String type;   // SYSTEM_ACTION, KEY_EVENT or APP
        String data;   // system action id, key code, or package name
        int metaState;
        int flags;
        String label;  // app name, when known

        boolean repeat() {
            return (flags & ACTION_FLAG_REPEAT) != 0;
        }

        boolean holdDown() {
            return (flags & ACTION_FLAG_HOLD_DOWN) != 0;
        }

        String describe() {
            switch (type) {
                case "KEY_EVENT": {
                    String name = KeyEvent.keyCodeToString(Integer.parseInt(data)).replace("KEYCODE_", "");
                    String mods = describeModifiers(metaState);
                    return "Key " + name + (mods == null ? "" : " with " + mods)
                            + (holdDown() ? " (hold)" : repeat() ? " (repeat)" : "");
                }
                case "APP":
                    return "Open " + (label != null ? label : data);
                default:
                    return data.replace('_', ' ');
            }
        }
    }

    /** The modifiers Key Mapper offers for a key action, in its order. */
    static final int[] MODIFIER_FLAGS = {
            KeyEvent.META_FUNCTION_ON,
            KeyEvent.META_CTRL_ON, KeyEvent.META_CTRL_LEFT_ON, KeyEvent.META_CTRL_RIGHT_ON,
            KeyEvent.META_ALT_ON, KeyEvent.META_ALT_LEFT_ON, KeyEvent.META_ALT_RIGHT_ON,
            KeyEvent.META_SHIFT_ON, KeyEvent.META_SHIFT_LEFT_ON, KeyEvent.META_SHIFT_RIGHT_ON,
            KeyEvent.META_META_ON, KeyEvent.META_META_LEFT_ON, KeyEvent.META_META_RIGHT_ON,
            KeyEvent.META_SYM_ON, KeyEvent.META_CAPS_LOCK_ON, KeyEvent.META_NUM_LOCK_ON,
            KeyEvent.META_SCROLL_LOCK_ON,
    };
    static final String[] MODIFIER_LABELS = {
            "Function",
            "Ctrl", "Ctrl (left)", "Ctrl (right)",
            "Alt", "Alt (left)", "Alt (right)",
            "Shift", "Shift (left)", "Shift (right)",
            "Meta", "Meta (left)", "Meta (right)",
            "Sym", "Caps Lock", "Num Lock",
            "Scroll Lock",
    };

    /** "Shift + Ctrl (left)" style list of the modifiers set in a meta state, or null for none. */
    static String describeModifiers(int metaState) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < MODIFIER_FLAGS.length; i++) {
            if ((metaState & MODIFIER_FLAGS[i]) == 0) continue;
            if (out.length() > 0) out.append(" + ");
            out.append(MODIFIER_LABELS[i]);
        }
        return out.length() == 0 ? null : out.toString();
    }

    static final class Constraint {
        String type;
        String packageName;
        String appName;
        boolean not;
        String groupUid;

        boolean holds(String foregroundPackage) {
            boolean foreground = packageName != null && packageName.equals(foregroundPackage);
            boolean result = "constraint_app_not_foreground".equals(type) ? !foreground : foreground;
            return not != result;
        }

        String describe() {
            boolean foreground = "constraint_app_foreground".equals(type) != not;
            return (foreground ? "only in " : "not in ") + (appName != null ? appName : packageName);
        }
    }

    static final class KeyMap {
        int id;
        String uid;
        String name;
        String groupUid;
        boolean enabled = true;
        TriggerKey key;
        final List<Action> actions = new ArrayList<>();
        final List<Constraint> constraints = new ArrayList<>();
        final Map<String, Integer> constraintGroupModes = new HashMap<>();
        int constraintMode = CONSTRAINT_MODE_AND;
        int longPressDelay = DEFAULT_LONG_PRESS_DELAY;
        int doublePressDelay = DEFAULT_DOUBLE_PRESS_DELAY;
        /** Why this key map cannot be performed here, or null. */
        String unsupported;
        /** The key map as stored (Key Mapper format); edits change this and keep unknown fields. */
        JSONObject raw;

        boolean usable() {
            return enabled && unsupported == null && key != null;
        }

        boolean constraintsHold(String foregroundPackage) {
            if (constraints.isEmpty()) return true;
            if (constraintGroupModes.isEmpty()) {
                return combine(constraints, constraintMode, foregroundPackage);
            }
            Map<String, List<Constraint>> byGroup = new HashMap<>();
            for (Constraint c : constraints) {
                String group = c.groupUid == null ? "" : c.groupUid;
                List<Constraint> list = byGroup.get(group);
                if (list == null) byGroup.put(group, list = new ArrayList<>());
                list.add(c);
            }
            boolean any = false;
            boolean all = true;
            for (Map.Entry<String, List<Constraint>> entry : byGroup.entrySet()) {
                Integer mode = constraintGroupModes.get(entry.getKey());
                boolean held = combine(entry.getValue(), mode == null ? constraintMode : mode, foregroundPackage);
                any |= held;
                all &= held;
            }
            return constraintMode == CONSTRAINT_MODE_OR ? any : all;
        }

        private static boolean combine(List<Constraint> list, int mode, String foregroundPackage) {
            boolean any = false;
            boolean all = true;
            for (Constraint c : list) {
                boolean held = c.holds(foregroundPackage);
                any |= held;
                all &= held;
            }
            return mode == CONSTRAINT_MODE_OR ? any : all;
        }

        String label() {
            if (name != null && !name.isEmpty()) return name;
            return actions.isEmpty() ? "Key map " + id : actions.get(0).describe();
        }

        String describeTrigger() {
            if (key == null) return "(no trigger)";
            String button = KeyEvent.keyCodeToString(key.keyCode).replace("KEYCODE_", "");
            String press = key.clickType == LONG_PRESS ? "long press " : key.clickType == DOUBLE_PRESS ? "double press " : "";
            return press + button + " on " + key.describeDevice();
        }
    }

    final List<KeyMap> maps = new ArrayList<>();
    final Map<String, Group> groups = new HashMap<>();
    /** The whole backup as stored, written back on save. */
    JSONObject root;

    static KeyMaps empty() {
        KeyMaps result = new KeyMaps();
        result.root = new JSONObject();
        try {
            result.root.put("keymap_db_version", 25);
            result.root.put("app_version", 297);
            result.root.put("keymap_list", new JSONArray());
            result.root.put("groups", new JSONArray());
        } catch (JSONException ignored) {
        }
        return result;
    }

    String toJson() {
        return root.toString();
    }

    KeyMap find(String uid) {
        for (KeyMap m : maps) if (m.uid.equals(uid)) return m;
        return null;
    }

    /** Adds or replaces (by uid) a key map in the stored backup. */
    void put(JSONObject keyMap) throws JSONException {
        JSONArray list = root.optJSONArray("keymap_list");
        if (list == null) root.put("keymap_list", list = new JSONArray());
        String uid = keyMap.getString("uid");
        for (int i = 0; i < list.length(); i++) {
            if (uid.equals(list.getJSONObject(i).optString("uid"))) {
                list.put(i, keyMap);
                reparse();
                return;
            }
        }
        list.put(keyMap);
        reparse();
    }

    void remove(String uid) throws JSONException {
        JSONArray list = root.optJSONArray("keymap_list");
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            if (uid.equals(list.getJSONObject(i).optString("uid"))) {
                list.remove(i);
                break;
            }
        }
        reparse();
    }

    int nextId() {
        int max = 0;
        for (KeyMap m : maps) max = Math.max(max, m.id);
        return max + 1;
    }

    /** Creates a group and returns its uid. */
    String addGroup(String name) throws JSONException {
        JSONArray list = root.optJSONArray("groups");
        if (list == null) root.put("groups", list = new JSONArray());
        JSONObject g = new JSONObject();
        String uid = java.util.UUID.randomUUID().toString();
        g.put("uid", uid);
        g.put("name", name);
        g.put("constraints", new JSONArray());
        g.put("constraint_mode", CONSTRAINT_MODE_AND);
        g.put("last_opened_date", System.currentTimeMillis());
        list.put(g);
        reparse();
        return uid;
    }

    private void reparse() throws JSONException {
        KeyMaps fresh = parse(root.toString());
        maps.clear();
        maps.addAll(fresh.maps);
        groups.clear();
        groups.putAll(fresh.groups);
        root = fresh.root;
    }

    static KeyMaps parse(String json) throws JSONException {
        KeyMaps result = new KeyMaps();
        JSONObject root = new JSONObject(json);
        result.root = root;

        JSONArray groups = root.optJSONArray("groups");
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                JSONObject o = groups.getJSONObject(i);
                Group g = new Group();
                g.uid = o.optString("uid");
                g.name = o.optString("name", null);
                g.parentUid = o.isNull("parent_uid") ? null : o.optString("parent_uid", null);
                result.groups.put(g.uid, g);
            }
        }

        JSONArray list = root.optJSONArray("keymap_list");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                result.maps.add(parseKeyMap(list.getJSONObject(i)));
            }
        }
        return result;
    }

    static KeyMap parseKeyMap(JSONObject o) throws JSONException {
        KeyMap map = new KeyMap();
        map.raw = o;
        map.id = o.optInt("id");
        map.uid = o.optString("uid");
        map.name = o.isNull("name") ? null : o.optString("name", null);
        map.groupUid = o.isNull("group_uid") ? null : o.optString("group_uid", null);
        map.enabled = o.optBoolean("isEnabled", true);
        map.constraintMode = o.optInt("constraintMode", CONSTRAINT_MODE_AND);

        JSONObject trigger = o.optJSONObject("trigger");
        JSONArray keys = trigger == null ? null : trigger.optJSONArray("keys");
        if (keys == null || keys.length() == 0) {
            map.unsupported = "no trigger buttons";
        } else if (keys.length() > 1) {
            map.unsupported = "multi-button triggers are not supported yet";
        } else {
            map.key = parseKey(keys.getJSONObject(0));
            if (map.key == null) map.unsupported = "this kind of trigger is not supported";
        }
        if (trigger != null) {
            JSONArray extras = trigger.optJSONArray("extras");
            map.longPressDelay = intExtra(extras, "extra_long_press_delay", DEFAULT_LONG_PRESS_DELAY);
            map.doublePressDelay = intExtra(extras, "extra_double_press_timeout", DEFAULT_DOUBLE_PRESS_DELAY);
        }

        JSONArray actions = o.optJSONArray("actionList");
        if (actions != null) {
            for (int i = 0; i < actions.length(); i++) {
                JSONObject a = actions.getJSONObject(i);
                Action action = new Action();
                action.type = a.optString("type");
                action.data = a.optString("data");
                action.flags = a.optInt("flags");
                JSONArray extras = a.optJSONArray("extras");
                action.metaState = intExtra(extras, "extra_meta_state", 0);
                action.label = stringExtra(extras, "extra_app_name");
                if ((action.flags & ACTION_FLAG_DISABLED) != 0) continue;
                String problem = checkAction(action);
                if (problem != null && map.unsupported == null) map.unsupported = problem;
                map.actions.add(action);
            }
        }
        if (map.actions.isEmpty() && map.unsupported == null) map.unsupported = "no actions";

        JSONArray groups = o.optJSONArray("constraintGroups");
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                JSONObject g = groups.getJSONObject(i);
                map.constraintGroupModes.put(g.optString("uid"), g.optInt("mode", CONSTRAINT_MODE_AND));
            }
        }
        JSONArray constraints = o.optJSONArray("constraintList");
        if (constraints != null) {
            for (int i = 0; i < constraints.length(); i++) {
                JSONObject c = constraints.getJSONObject(i);
                Constraint constraint = new Constraint();
                constraint.type = c.optString("type");
                constraint.not = c.optBoolean("isNot", false);
                constraint.groupUid = c.isNull("groupUid") ? null : c.optString("groupUid", null);
                JSONArray extras = c.optJSONArray("extras");
                constraint.packageName = stringExtra(extras, "extra_package_name");
                constraint.appName = stringExtra(extras, "extra_app_name");
                if (!"constraint_app_foreground".equals(constraint.type)
                        && !"constraint_app_not_foreground".equals(constraint.type)) {
                    if (map.unsupported == null) map.unsupported = "condition \"" + constraint.type + "\" is not supported";
                }
                map.constraints.add(constraint);
            }
        }
        return map;
    }

    private static TriggerKey parseKey(JSONObject k) {
        if (k.has("fingerprintGestureType") || k.has("assistantType") || k.has("buttonUid")) return null;
        TriggerKey key = new TriggerKey();
        key.keyCode = k.optInt("keyCode");
        key.scanCode = k.has("scanCode") && !k.isNull("scanCode") ? k.optInt("scanCode") : -1;
        key.clickType = k.optInt("clickType", SHORT_PRESS);
        int flags = k.optInt("flags");
        key.consume = (flags & KEY_FLAG_DO_NOT_CONSUME) == 0;
        key.deviceName = k.isNull("deviceName") ? null : k.optString("deviceName", null);
        if (k.has("deviceProduct")) {
            key.evdev = true;
            key.vendor = k.optInt("deviceVendor", -1);
            key.product = k.optInt("deviceProduct", -1);
            key.useScanCode = (flags & EVDEV_FLAG_DETECT_WITH_SCAN_CODE) != 0;
        } else {
            key.deviceId = k.optString("deviceId", ANY_DEVICE);
            key.useScanCode = (flags & KEYEVENT_FLAG_DETECT_WITH_SCAN_CODE) != 0;
        }
        return key;
    }

    private static String checkAction(Action action) {
        switch (action.type) {
            case "KEY_EVENT":
                try {
                    Integer.parseInt(action.data);
                    return null;
                } catch (NumberFormatException e) {
                    return "key action without a key code";
                }
            case "APP":
                return null;
            case "SYSTEM_ACTION":
                return Actions.isSupportedSystemAction(action.data) ? null
                        : "system action \"" + action.data + "\" is not supported";
            default:
                return "action \"" + action.type + "\" is not supported";
        }
    }

    private static int intExtra(JSONArray extras, String id, int fallback) {
        String value = stringExtra(extras, id);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String stringExtra(JSONArray extras, String id) {
        if (extras == null) return null;
        for (int i = 0; i < extras.length(); i++) {
            JSONObject e = extras.optJSONObject(i);
            if (e != null && id.equals(e.optString("id"))) return e.optString("data", null);
        }
        return null;
    }

    /** Groups in display order, each with its full name ("Parent / Child"). */
    List<String[]> groupTitles() {
        List<String[]> titles = new ArrayList<>();
        for (Group g : groups.values()) titles.add(new String[]{g.uid, groupPath(g.uid)});
        Collections.sort(titles, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return titles;
    }

    String groupPath(String uid) {
        Group g = uid == null ? null : groups.get(uid);
        if (g == null) return "No group";
        String name = g.name == null || g.name.isEmpty() ? "Untitled group" : g.name;
        if (g.parentUid != null && groups.containsKey(g.parentUid) && !g.parentUid.equals(uid)) {
            return groupPath(g.parentUid) + " / " + name;
        }
        return name;
    }
}
