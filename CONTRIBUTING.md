# Contributing

Small project, small rules.

## Reporting a bug

Include:

- device model, ROM name and Android version;
- Magisk version;
- the app version from `module/module.prop`;
- the relevant log lines from the app's log pane, and if the install failed,
  `adb logcat -d | grep -iE 'PackageManager|PackageInstaller|InstallPackage'`;
- what you expected and what happened.

If the install returns `STATUS_FAILURE_BLOCKED`, say so explicitly — that means the ROM
rejects the install inside `PackageManagerService`, and the report is more useful as a
"this ROM cannot be supported" data point than as a bug.

## Pull requests

- Keep the build system as-is. There is no Gradle here on purpose: the whole build is
  `scripts/build.sh` driving `aapt2 → javac → d8 → zipalign → apksigner`. Adding a
  Gradle wrapper is fine only if the plain script keeps working.
- Bump `version` and `versionCode` in `module/module.prop` for user-visible changes.
  That file is the single source of truth; the build reads it.
- Add a `CHANGELOG.md` entry.
- Do not commit `dist/`, `keystore/`, or any signed artifact. `.gitignore` covers them;
  do not weaken it.
- Code style: 4 spaces, no tabs, Java 8 language level, keep it dependency-free —
  no AndroidX, no third-party libraries. The app is intentionally tiny and has to stay
  compilable with a bare `javac`.
- New permissions need a justification in the PR: this app holds a privileged
  installation capability, and every extra line of attack surface is a real cost.

## Release signing (maintainers)

Every published APK must carry the same signature, or installed copies cannot be upgraded
in place. The release keystore is kept out of git and stored as the repository secret
`KEYSTORE_B64` (base64 of the PKCS12 file `keystore/privinstaller.p12`).

To set it up on a fork:

```sh
base64 -w0 keystore/privinstaller.p12        # copy the output
```

Then add a repository secret named `KEYSTORE_B64` under
Settings → Secrets and variables → Actions. Optional secrets: `KS_PASS` (default
`android`), `KEY_ALIAS` (default `privinstaller`). The workflow fails on purpose when
`KEYSTORE_B64` is missing, rather than silently signing with a throwaway key.

## Ideas worth having

- Extract the hard-coded Chinese UI strings into `res/values` / `res/values-zh` so the
  interface can be translated.
- Split APK (`.apks`) support through multiple `PackageInstaller` sessions.
- A `post-fs-data.sh` drop folder watcher, so APKs pushed to
  `Android/data/<package>/files` install automatically after boot.
