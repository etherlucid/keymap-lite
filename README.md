# KeyMap Lite

A small remote-button remapper for Android TV, made to use as little memory as possible. It reads
[Key Mapper](https://github.com/keymapperorg/KeyMapper) backups, so you can move your existing
mappings over without setting them up again.

- **One small process.** An accessibility service catches the buttons. Keys are sent through
  [Shizuku](https://shizuku.rikka.app/) from the app's own process, so no extra helper process
  runs. The APK is about 80 KB and uses no AndroidX UI libraries.
- **Imports Key Mapper backups** (the `.zip`, or the `data.json` inside it). Labels, groups,
  per-remote triggers, short/long/double presses, repeat and hold-down, modifiers, and "only in" /
  "except in" app conditions are kept. Mappings it can't run are listed with the reason.
- **Per remote.** A mapping can apply to one remote or to any remote. When both exist for the
  same button, the one for that remote wins.
- **Mappings can trigger other mappings.** For example, a button that sends Home can be caught by
  a "Home opens my launcher" mapping.
- **Editor.** Record a button from a remote and choose:
  - the press type;
  - the action: a system action, a key with modifiers, or opening an app;
  - a condition, a label and a group.
- **Export.** Saves a backup that Key Mapper can also import.
- **Safety switch.** Hold **Home** on a remote for 10 seconds to pause or resume all remapping.
  This works no matter what the mappings do. The pause is remembered across restarts.

## Setup

1. Install [Shizuku](https://shizuku.rikka.app/) and start it.
2. Install the APK from [Releases](../../releases) and open **KeyMap Lite**.
3. Select **Allow Shizuku**.
4. Turn on **KeyMap Lite** in Settings → Accessibility.
5. Select **Import Key Mapper backup** (or **Add mapping**).

If you are moving from Key Mapper, pause or uninstall Key Mapper so both apps don't act on the
same buttons.

## Limits

- Triggers can only use one button. Key Mapper's multi-button triggers, and its fingerprint,
  assistant and floating-button triggers, are skipped.
- Only app-in-front conditions are supported.
- Sending keys needs Shizuku to be running. System actions (Back, Home and others) work without
  it.

## Building

```sh
./gradlew :app:assembleRelease
```

You need the Android SDK (platform 36). Sign the APK with your own key, for example using
`apksigner`.
