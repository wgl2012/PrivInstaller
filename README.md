# PrivInstaller

A silent APK installer for rooted Android devices, delivered as a Magisk module.
It installs a small app into `/system/priv-app` and grants it `INSTALL_PACKAGES`
through `privapp-permissions`, so the app can commit `PackageInstaller` sessions
directly through Binder — no `pm`, no `adb`, no shell, no per-install prompts.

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
3. The app copies the selected APK into a `PackageInstaller` session
   (`MODE_FULL_INSTALL`), calls `commit()`, and the system installs it silently.
4. The result comes back through a `PendingIntent` broadcast and is shown in the log pane.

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

The app header turns green (`privileged: active`) when the permission is granted.
A red header means the module is not mounted or the device was not rebooted; the
install buttons are disabled in that state.

## Usage

- **Scan** — lists `.apk` files under `/sdcard/Download`, `/sdcard/apk`,
  `/sdcard/Android/data/com.privinstaller.app/files` and `/sdcard`. Tap one to install.
  The `Android/data/<package>/files` drop folder needs no permission at all, which makes
  it the most reliable target on locked-down ROMs.
- **Pick file** — shows every picker installed on the device (system DocumentsUI and any
  third-party file manager that handles `ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT`).
  Returned URIs are resolved through `openInputStream`, `openFileDescriptor`, MediaStore
  path lookup, `path`/`file` query parameters, and `document/primary:` decoding.
- **Open with** — the app also registers `application/vnd.android.package-archive` for
  `VIEW` and `SEND`, so "Open with → PrivInstaller" works from any file manager.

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
| Header is red | Module not mounted (`ls /data/adb/modules/privinstaller`), or not rebooted, or the whitelist XML did not land (`logcat -d \| grep -i privapp` shows `not in privapp-permissions whitelist`) |
| `STATUS_FAILURE_BLOCKED` | The vendor rejects the install inside `PackageManagerService`, i.e. the gate is above this tool. `logcat -d \| grep -iE 'PackageManager\|InstallPackage'` usually names the blocking package |
| `STATUS_FAILURE_CONFLICT` | Different signing key or a downgrade against the installed copy. Uninstall the old version first |
| `STATUS_FAILURE_INVALID` | Truncated or repacked APK. Re-push the file |
| `FileNotFoundException` while reading | The picker returned a dead provider URI. Use **Scan**, or drop the file into `Android/data/com.privinstaller.app/files` |
| App missing after flashing | `su -c 'ls -lZ /system/priv-app/PrivInstaller'`, and read the Magisk install log |
| Rollback | Remove the module in Magisk and reboot, or `su -c 'rm -rf /data/adb/modules/privinstaller && reboot'` |

## Security notes

This module grants `INSTALL_PACKAGES` to one bundled app. That is a broad capability:
anyone who can start that activity can install an APK without confirmation. Keep the
module on devices you control, do not redistribute a signed build with your key, and
treat the signing key as the real access control.

The app is intentionally narrow: no network access, no shell execution, no `su` calls,
no background services, no hooks into other processes. It writes only into its own
cache directory and into a `PackageInstaller` session.

## Not supported

- Split APKs / app bundles.
- Uninstalling other packages (only `INSTALL_PACKAGES` is requested; there is no
  `DELETE_PACKAGES`).
- Circumventing a restriction enforced inside `PackageManagerService`. If the ROM
  rejects every install regardless of caller, this tool reports `BLOCKED` and stops —
  that ceiling is deliberate.

## License

MIT — see [LICENSE](LICENSE).
