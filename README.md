# PrivInstaller

A privileged APK installer for rooted Android devices, delivered as a Magisk module.
It installs a small app into `/system/priv-app` and grants it `INSTALL_PACKAGES`
through `privapp-permissions`, so the app can commit `PackageInstaller` sessions
directly through Binder — no `pm`, no `adb`, no shell.

Before anything is installed, the app parses the chosen APK and shows its icon, app
name, package name, version, target/min SDK and native ABIs; installation starts only
after you tap **安装** (Install), and **取消** (Cancel) discards the selection. There is
no permanent log pane — an error log dialog (with a copy button) appears only when
something goes wrong, and temporary copies in the app cache are deleted after every
install, failure or cancel.

Built and tested against **Android 8.1 (API 27)** and **Magisk v25.2 (25200)**.

[中文说明](README.zh-CN.md)

## Why

Some vendor ROMs cripple the `pm` command: `/system/bin/pm` is replaced by a
vendor script, `app_process` is blocked, or the SELinux domain of `shell`/`magisk`
is not allowed to talk to `PackageInstallerService`. If you only ever install APKs
over `adb install` from a PC, that is workable — but it makes the device unable to
install anything on its own, including updating your own tooling.

PrivInstaller takes a different route instead of fighting the command layer: it
becomes a **privileged system app** and calls the installer API directly.

| | `pm install` | PrivInstaller |
| --- | --- | --- |
| Caller | shell script → `app_process` | privileged app, own process |
| Channel | command line args | Binder (`PackageInstaller` session) |
| Authority | shell / root UID | `android.permission.INSTALL_PACKAGES` |
| Blocked by vendor `pm` patch | yes | not on the call path |

## How it works

1. The Magisk module mounts the app at `/system/priv-app/PrivInstaller/PrivInstaller.apk`.
2. `system/etc/permissions/privapp-permissions-privinstaller.xml` whitelists
   `android.permission.INSTALL_PACKAGES` for `com.privinstaller.app`. The permission
   is `signature|privileged`, so a priv-app plus an explicit whitelist entry is enough —
   no platform signature required.
3. When the user picks an APK (scan, file picker, "Open with" or "Share"), the app
   parses it and shows a detail card (icon, name, package, version, target/min SDK,
   native ABIs, installed version) with **Install** / **Cancel** buttons. Nothing is
   installed at this point.
4. After the user taps **Install**, the APK is copied into a `PackageInstaller` session
   (`MODE_FULL_INSTALL`) on a background thread, `commit()` is called, and the system
   installs it silently without a system confirmation dialog.
5. The result comes back through a `PendingIntent` broadcast. Success shows a green
   status banner and a toast; failure opens an error-log dialog with the status code,
   system message, hints and the steps recorded for that attempt.
6. A temporary copy in the app cache is deleted after success, failure, cancel, an
   invalid APK or a stale load; leftovers from a killed process are removed at next
   launch. The user's own file is never deleted.

## Requirements

- Android 8.1 (API 27). The code targets API 27 only; newer releases need a rebuild
  and a review of the `PendingIntent` flags.
- Magisk v20.4 or newer (tested on v25.2). An unlocked bootloader is implied.
- About 100 KB of `/system` space, plus a reboot.

## Install

Download the module zip from [Releases](../../releases), then:

**Magisk app** — Modules → Install from storage → pick the zip → reboot.

**Command line**

```sh
adb push PrivInstaller-magisk-<version>.zip /data/local/tmp/
adb shell
su
magisk --install-module /data/local/tmp/PrivInstaller-magisk-<version>.zip
reboot
```

Upgrading from an older release: flash over the top, same signing key, no uninstall needed.

## Verify

```sh
su -c 'dumpsys package com.privinstaller.app | grep -i INSTALL_PACKAGES'   # granted=true
su -c 'pm path com.privinstaller.app'                                      # /system/priv-app/...
su -c 'ls -lZ /system/etc/permissions/privapp-permissions-privinstaller.xml'
```

The top status banner turns green (`● 特权已生效`) when the permission is granted.
A red banner means the module is not mounted or the device was not rebooted; scanning
and previewing still work in that state, but tapping Install shows an error dialog
explaining that `INSTALL_PACKAGES` is missing.

## Usage

- **Scan ("扫描本机 APK")** — lists `.apk` files under `/sdcard/Download`, `/sdcard/apk`,
  `/sdcard/Android/data/com.privinstaller.app/files` and `/sdcard` as tappable rows.
  Tap one to open its detail card; then tap **安装** to install or **取消** to close.
  The `Android/data/<package>/files` drop folder needs no permission at all, which makes
  it the most reliable target on locked-down ROMs.
- **Pick file ("选择文件")** — shows every picker installed on the device (system
  DocumentsUI and any third-party file manager that handles `ACTION_OPEN_DOCUMENT` /
  `ACTION_GET_CONTENT`). Returned URIs are resolved through `openInputStream`,
  `openFileDescriptor`, MediaStore path lookup, `path`/`file` query parameters, and
  `document/primary:` / `raw:` decoding. URIs that need copying are copied into the app
  cache and cleaned up afterwards.
- **Open with / Share** — the app also registers `application/vnd.android.package-archive`
  for `VIEW` and `SEND`, so "Open with → 特权安装器" works from any file manager. The
  APK is only parsed and previewed; it is not installed until you tap **安装**.
- **Detail card** — shows the APK icon, app name, version, size, package name, target
  SDK, min SDK, native ABIs (highlighted red when incompatible with the device or when
  min SDK is above the current Android version) and the currently installed version if
  the package already exists.

Single `.apk` files only. Split/`.apks`/`.xapk` bundles are not supported.

## Build

```sh
git clone <repo>
cd PrivInstaller
bash scripts/build.sh
```

Use `bash scripts/build.sh` rather than `./scripts/build.sh`: the executable bit is not
guaranteed through the GitHub web upload path, and `bash` works either way.

Outputs land in `dist/`. The script downloads the API 27 platform and build-tools 30.0.3
into `~/.privinstaller-sdk` on first run, and generates a self-signed key at
`keystore/privinstaller.p12` (password `android`) if none exists. Both are gitignored.

Override with `SDK_DIR`, `KEYSTORE`, `KS_PASS`, `KEY_ALIAS`, `DIST`.
`module/module.prop` is the single source of truth for `version` / `versionCode`.

Release builds on GitHub Actions are signed with the fixed repository keystore
(the `KEYSTORE_B64` secret), so CI and local builds share one certificate — see
[CONTRIBUTING.md](CONTRIBUTING.md#release-signing-maintainers).

This project does not use Gradle; the build is a ~120-line shell script that drives
`aapt2 → javac → d8 → zipalign → apksigner` and then zips the module tree.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Status banner is red | Module not mounted (`ls /data/adb/modules/privinstaller`), or not rebooted, or the whitelist XML did not land (`logcat -d \| grep -i privapp` shows `not in privapp-permissions whitelist`) |
| `STATUS_FAILURE_BLOCKED` | The vendor rejects the install inside `PackageManagerService`, i.e. the gate is above this tool. `logcat -d \| grep -iE 'PackageManager\|InstallPackage'` usually names the blocking package |
| `STATUS_FAILURE_CONFLICT` | Different signing key or a downgrade against the installed copy. Uninstall the old version first |
| `STATUS_FAILURE_INVALID` | Truncated or repacked APK. Re-push the file |
| `FileNotFoundException` while reading | The picker returned a dead provider URI. Use **Scan**, or drop the file into `Android/data/com.privinstaller.app/files` |
| App missing after flashing | `su -c 'ls -lZ /system/priv-app/PrivInstaller'`, and read the Magisk install log |
| Rollback | Remove the module in Magisk and reboot, or `su -c 'rm -rf /data/adb/modules/privinstaller && reboot'` |

## Security notes

This module grants `INSTALL_PACKAGES` to one bundled app. That is a broad capability:
the app itself asks for an in-app confirmation (Install / Cancel) and never installs
without a tap, but it still bypasses the system confirmation dialog, so anyone who can
tap through the UI on the device can install an APK. Keep the module on devices you
control, do not redistribute a signed build with your key, and treat the signing key as
the real access control.

The app is intentionally narrow: no network access, no shell execution, no `su` calls,
no background services, no hooks into other processes. It writes only into its own
cache directory (temporary copies, deleted after each install/failure/cancel) and into
a `PackageInstaller` session.

## Not supported

- Split APKs / app bundles.
- Uninstalling other packages (only `INSTALL_PACKAGES` is requested; there is no
  `DELETE_PACKAGES`).
- Circumventing a restriction enforced inside `PackageManagerService`. If the ROM
  rejects every install regardless of caller, this tool reports `BLOCKED` and stops —
  that ceiling is deliberate.

## License

MIT — see [LICENSE](LICENSE).
