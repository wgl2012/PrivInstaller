# Changelog

All notable changes to this project. Versions follow the `version` field in
`module/module.prop`.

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
