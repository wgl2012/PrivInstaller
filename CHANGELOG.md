# Changelog

All notable changes to this project. Versions follow the `version` field in
`module/module.prop`.

## 1.3 — 2026-12-24

- **Miuix-style UI**: rebuilt the whole screen in code (light grey background, white
  rounded cards, blue primary colour, pill buttons), light status/navigation bars, no
  action bar. Still fits 320×360 screens; the APK list is rendered as tappable rows in
  the same scroll view instead of a separate `ListView`.
- **No permanent log pane**: the log view is gone. Only when an error happens (invalid
  APK, unreadable URI, install failure, privilege missing) an error dialog appears with
  the failure details and the steps recorded for that attempt, plus a "copy error log"
  button.
- **APK preview before installing**: picking / opening / sharing an APK no longer
  installs it automatically. The app parses and shows the icon, app name, package name,
  version name/code, size, target SDK, min SDK, native ABIs (with compatibility warnings
  against `Build.SUPPORTED_ABIS`, and min SDK above the device is highlighted), and the
  currently installed version if any.
- **Explicit confirmation**: installation starts only after the user taps "安装"
  (Install); "取消" (Cancel) closes the preview. The actual install path is still the
  privileged `PackageInstaller` session (no system confirm dialog).
- **Temporary copy cleanup**: APKs copied into the app cache directory are deleted after
  a successful install, a failed install, a cancel, an invalid APK, or a stale load;
  leftovers from a previous killed process are removed on next launch. User-owned files
  are never touched. Session writing now happens on a background thread.
- `PendingIntent` now uses `FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE`; result delivery to a
  finished activity cleans the temp file and falls back to a toast.

## 1.2 — 2026-12-18

- **Pick file** now enumerates every picker on the device instead of hard-coding the
  system DocumentsUI, so third-party file managers (MT, ES, Solid, RAR, vendor "Files")
  can be chosen from a dialog.
- Three probe families are merged and de-duplicated per package:
  `ACTION_OPEN_DOCUMENT` (`*/*` and APK MIME), `ACTION_GET_CONTENT` (same),
  `ACTION_PICK`.
- URI reading gained MediaStore path resolution and `path` / `file` query parameter
  decoding, covering what third-party providers commonly return.
- When storage permission is missing, the picked URI is remembered and the install
  resumes automatically after the grant, instead of asking the user to pick again.
- Falls back to a generic chooser if a specific picker activity refuses to start.

## 1.1 — 2026-12-18

- Added **Scan**: lists `.apk` files under `/sdcard/Download`, `/sdcard/apk`,
  `/sdcard/Android/data/<package>/files` and `/sdcard`, so installing no longer depends
  on a working content provider. Fixes `FileNotFoundException` during copy on ROMs whose
  pickers return dead URIs.
- Added the `READ_EXTERNAL_STORAGE` runtime request.
- Copy path now retries three ways (`openInputStream`, `openFileDescriptor`, real-path
  resolution) and logs the strategy index plus the full exception for each failure.
- Reworked the layout for small screens; removed the overlapping text at the bottom.

## 1.0 — 2026-12-18

- Initial release: Magisk module mounting a priv-app with a
  `privapp-permissions` whitelist for `INSTALL_PACKAGES`, and an app that installs
  APKs through `PackageInstaller` sessions.
