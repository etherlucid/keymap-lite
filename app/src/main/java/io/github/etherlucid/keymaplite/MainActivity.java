package io.github.etherlucid.keymaplite;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/** Status, import, and the list of imported key maps (labels and groups as in Key Mapper). */
public final class MainActivity extends Activity {
    private static final int REQUEST_IMPORT = 1;
    private static final int REQUEST_SHIZUKU = 2;
    private static final int REQUEST_EXPORT = 3;

    private LinearLayout content;
    private final Shizuku.OnRequestPermissionResultListener shizukuListener = (code, result) -> runOnUiThread(this::render);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(0x1b, 0x22, 0x26));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(32);
        content.setPadding(pad, dp(24), pad, dp(24));
        scroll.addView(content);
        setContentView(scroll);
        Shizuku.addRequestPermissionResultListener(shizukuListener);
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuListener);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        // Rebuilding the screen drops focus, so note what had it (by tag) and give it back.
        View focused = content.findFocus();
        Object focusTag = focused == null ? null : focused.getTag();
        content.removeAllViews();
        title(getString(R.string.app_name), 26);

        boolean serviceOn = serviceEnabled();
        boolean shizukuRunning = Injector.shizukuRunning();
        boolean shizukuOk = Injector.shizukuGranted();
        status("Remapping service", serviceOn ? "On" : "Off: turn on KeyMap Lite in Accessibility settings", serviceOn);
        boolean paused = Storage.paused(this);
        if (paused) status("Remapping", "Paused (hold Home 10 seconds, or use the button below, to resume)", false);
        status("Shizuku (to send keys)", shizukuOk ? "Allowed"
                : shizukuRunning ? "Running, not allowed yet" : "Not running", shizukuOk);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(12), 0, dp(12));
        content.addView(buttons);
        Button addButton = button(buttons, "Add mapping", v -> startActivity(new Intent(this, EditActivity.class)));
        button(buttons, "Import Key Mapper backup", v -> confirmImport());
        button(buttons, "Export backup", v -> startExport());
        Button pauseButton = button(buttons, paused ? "Resume" : "Pause", v -> {
            RemapService service = RemapService.get();
            if (service != null) service.setPaused(!paused);
            else Storage.setPaused(this, !paused);
            render();
        });
        pauseButton.setTag("pause");
        if (!serviceOn) button(buttons, "Accessibility settings", v -> openAccessibilitySettings());
        if (shizukuRunning && !shizukuOk) button(buttons, "Allow Shizuku", v -> requestShizuku());
        boolean logging = Storage.logKeys(this);
        Button logButton = button(buttons, logging ? "Key log: on" : "Key log: off", v -> {
            Storage.setLogKeys(this, !logging);
            render();
        });
        logButton.setTag("log");
        addButton.requestFocus();
        restoreFocus(focusTag);

        KeyMaps maps = Storage.load(this);
        if (maps.maps.isEmpty()) {
            text("No key maps yet. Add one, or import a Key Mapper backup (in Key Mapper: "
                    + "\"Back up everything\").", 16, Color.LTGRAY);
            return;
        }
        text("Safety switch: hold Home on a remote for 10 seconds to pause or resume all remapping.",
                14, Color.LTGRAY);

        int usable = 0;
        for (KeyMaps.KeyMap m : maps.maps) if (m.usable()) usable++;
        text(usable + " of " + maps.maps.size() + " key maps active", 16, Color.LTGRAY);

        List<String[]> groups = maps.groupTitles();
        groups.add(new String[]{null, "No group"});
        for (String[] group : groups) {
            List<KeyMaps.KeyMap> inGroup = new ArrayList<>();
            for (KeyMaps.KeyMap m : maps.maps) {
                if (TextUtils.equals(m.groupUid, group[0]) || (group[0] == null && !maps.groups.containsKey(m.groupUid))) {
                    inGroup.add(m);
                }
            }
            if (inGroup.isEmpty()) continue;
            title(group[1], 20);
            for (KeyMaps.KeyMap m : inGroup) keyMapRow(m);
        }
        restoreFocus(focusTag);
    }

    private void restoreFocus(Object tag) {
        View view = tag == null ? null : content.findViewWithTag(tag);
        if (view != null) view.requestFocus();
    }

    private void keyMapRow(KeyMaps.KeyMap m) {
        StringBuilder detail = new StringBuilder(m.describeTrigger());
        detail.append("  →  ");
        for (int i = 0; i < m.actions.size(); i++) {
            if (i > 0) detail.append(", ");
            detail.append(m.actions.get(i).describe());
        }
        for (KeyMaps.Constraint c : m.constraints) detail.append("  (").append(c.describe()).append(")");
        if (!m.enabled) detail.append("\nDisabled in Key Mapper");
        else if (m.unsupported != null) detail.append("\nSkipped: ").append(m.unsupported);

        TextView row = text(m.label() + "\n" + detail, 15, m.usable() ? Color.WHITE : Color.rgb(0xff, 0xb7, 0x4d));
        row.setTag(m.uid);
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnClickListener(v -> startActivity(new Intent(this, EditActivity.class).putExtra(EditActivity.EXTRA_UID, m.uid)));
        row.setBackgroundResource(android.R.drawable.list_selector_background);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
    }

    private boolean serviceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String me = new ComponentName(this, RemapService.class).flattenToString();
        String meShort = new ComponentName(this, RemapService.class).flattenToShortString();
        return enabled != null && (enabled.contains(me) || enabled.contains(meShort));
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No Accessibility settings screen on this device.", Toast.LENGTH_LONG).show();
        }
    }

    private void requestShizuku() {
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) Shizuku.requestPermission(REQUEST_SHIZUKU);
        } catch (Throwable t) {
            Toast.makeText(this, "Shizuku is not available: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmImport() {
        int count = Storage.load(this).maps.size();
        if (count == 0) {
            startImport();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Replace your " + count + " mappings?")
                .setMessage("Importing replaces all current mappings with the ones in the backup. "
                        + "Export a backup first if you want to keep them.")
                .setPositiveButton("Import", (d, w) -> startImport())
                .setNegativeButton("Cancel", null).show();
    }

    private void startExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "keymap_lite_" + new java.text.SimpleDateFormat(
                "yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".zip");
        try {
            startActivityForResult(intent, REQUEST_EXPORT);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No file picker on this device.", Toast.LENGTH_LONG).show();
        }
    }

    private void startImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/json", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQUEST_IMPORT);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No file picker on this device.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQUEST_EXPORT) {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                Storage.exportBackup(Storage.load(this), out);
                Toast.makeText(this, "Backup saved", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (requestCode != REQUEST_IMPORT) return;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            KeyMaps maps = Storage.importBackup(this, in);
            RemapService service = RemapService.get();
            if (service != null) service.reload();
            int usable = 0;
            for (KeyMaps.KeyMap m : maps.maps) if (m.usable()) usable++;
            Toast.makeText(this, "Imported " + maps.maps.size() + " key maps (" + usable + " active)", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Import failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        render();
    }

    private TextView title(String text, int sp) {
        TextView view = text(text, sp, Color.WHITE);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(16), 0, dp(6));
        return view;
    }

    private void status(String label, String value, boolean ok) {
        text(label + ":  " + value, 16, ok ? Color.rgb(0x80, 0xcb, 0xc4) : Color.rgb(0xff, 0xb7, 0x4d));
    }

    private TextView text(String text, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setPadding(0, dp(2), 0, dp(2));
        content.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMarginEnd(dp(12));
        parent.addView(button, params);
        return button;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
