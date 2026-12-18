# PrivInstaller 特权安装器

一个面向已 Root 安卓设备的静默 APK 安装器，以 Magisk 模块形式分发。
模块把一个小应用放进 `/system/priv-app`，通过 `privapp-permissions` 授予它
`INSTALL_PACKAGES`，让它可以经 Binder 直接提交 `PackageInstaller` 会话安装应用——
不经过 `pm`、不经过 `adb`、不经过 shell，也不弹安装确认框。

开发和验证基于 **Android 8.1（API 27）** 与 **Magisk v25.2（25200）**。

[English](README.md)

## 为什么做这个

有些厂商 ROM 会阉割 `pm` 命令：替换 `/system/bin/pm` 脚本、封掉 `app_process` 的调用，
或者不给 `shell`/`magisk` 域访问 `PackageInstallerService` 的 SELinux 权限。如果你一直
靠电脑上的 `adb install` 装应用，勉强能用，但设备自身就装不了任何东西——连更新自己的
工具都做不到。

PrivInstaller 不做“改 `pm` 命令”这件事，而是换一条路：把自己变成一个**特权系统应用**，
直接调用安装器 API。

| | `pm install` | PrivInstaller |
| --- | --- | --- |
| 调用者 | shell 脚本 → `app_process` | 特权应用自身进程 |
| 通道 | 命令行参数 | Binder（`PackageInstaller` 会话） |
| 权限依据 | shell / root 的 UID | `android.permission.INSTALL_PACKAGES` |
| 是否受影响于厂商改 `pm` | 是 | 不在调用链上 |

## 工作原理

1. Magisk 模块把 APK 挂载到 `/system/priv-app/PrivInstaller/PrivInstaller.apk`；
2. `system/etc/permissions/privapp-permissions-privinstaller.xml` 为
   `com.privinstaller.app` 白名单 `android.permission.INSTALL_PACKAGES`。该权限是
   `signature|privileged` 级别，priv-app + 显式白名单即可获得，不需要平台签名；
3. 应用把选中的 APK 写入 `PackageInstaller` 会话（`MODE_FULL_INSTALL`）并 `commit()`，
   由系统完成静默安装；
4. 安装结果通过 `PendingIntent` 广播回到界面，显示在日志区。

## 环境要求

- Android 8.1（API 27）。代码只针对 API 27，更高版本需要重新编译并核对
  `PendingIntent` 的 flag 用法；
- Magisk v20.4 以上（在 v25.2 上验证）；
- 约 100 KB 的 `/system` 空间，以及一次重启。

## 安装

从 Releases 页面下载模块 zip，然后：

**Magisk App** —— 模块 → 从本地安装 → 选中 zip → 重启。

**命令行**

```sh
adb push PrivInstaller-magisk-<版本>.zip /data/local/tmp/
adb shell
su
magisk --install-module /data/local/tmp/PrivInstaller-magisk-<版本>.zip
reboot
```

从旧版本升级：直接覆盖刷入即可（同签名），不需要先卸载。

## 验证

```sh
su -c 'dumpsys package com.privinstaller.app | grep -i INSTALL_PACKAGES'   # granted=true
su -c 'pm path com.privinstaller.app'                                      # /system/priv-app/...
su -c 'ls -lZ /system/etc/permissions/privapp-permissions-privinstaller.xml'
```

应用顶部显示绿色「特权状态：已生效」即为正常。红色表示模块没挂载或没重启，此时安装按钮被禁用。

## 使用

- **扫描APK**：列出 `/sdcard/Download`、`/sdcard/apk`、
  `/sdcard/Android/data/com.privinstaller.app/files`、`/sdcard` 下的 `.apk`，
  点一项即装。其中 `Android/data/<包名>/files` 这个投放目录完全不需要存储权限，
  在权限受限的 ROM 上最可靠。
- **选文件**：弹出本机所有可用选择器（系统 DocumentsUI，以及任何注册了
  `ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT` 的第三方文件管理器）。返回的 URI 会依次
  尝试 `openInputStream`、`openFileDescriptor`、MediaStore 真实路径、URI 里的
  `path`/`file` 参数、`document/primary:` 解码。
- **打开方式**：应用注册了 `application/vnd.android.package-archive` 的 `VIEW`/`SEND`，
  在任意文件管理器里「打开方式 → 特权安装器」也可安装。

只支持单个 `.apk`，不支持 `.apks` / `.xapk` 拆分包。

## 编译

```sh
git clone <repo>
cd PrivInstaller
bash scripts/build.sh
```

用 `bash scripts/build.sh` 而不是 `./scripts/build.sh`：仓库里脚本的可执行位不一定保留，
用 `bash` 调用永远有效。

产物输出到 `dist/`。首次运行会把 API 27 平台和 build-tools 30.0.3 下载到
`~/.privinstaller-sdk`，并在 `keystore/privinstaller.p12`（口令 `android`）生成一把自签名密钥。
两者都在 `.gitignore` 里。

可用环境变量覆盖：`SDK_DIR`、`KEYSTORE`、`KS_PASS`、`KEY_ALIAS`、`DIST`。
`module/module.prop` 是 `version` / `versionCode` 的唯一来源。

GitHub Actions 上的发布构建使用仓库里固定的签名密钥（`KEYSTORE_B64` 这个 Secret），
所以 CI 产物和你本地编译的产物是同一张证书——说明见 [CONTRIBUTING.md](CONTRIBUTING.md)。

本项目不用 Gradle，构建是一条约 120 行的 shell 脚本，驱动
`aapt2 → javac → d8 → zipalign → apksigner`，最后打包模块目录。

## 排错

| 现象 | 排查方向 |
| --- | --- |
| 顶部红色未生效 | 模块没挂载（`ls /data/adb/modules/privinstaller`）、没重启，或白名单 XML 没落地（`logcat -d \| grep -i privapp` 出现 `not in privapp-permissions whitelist`） |
| `STATUS_FAILURE_BLOCKED` | 厂商在 `PackageManagerService` 内部拒绝安装，拦截点在本工具之上。`logcat -d \| grep -iE 'PackageManager\|InstallPackage'` 通常会指出拦截包名 |
| `STATUS_FAILURE_CONFLICT` | 签名不一致或降级安装。先卸载旧版本 |
| `STATUS_FAILURE_INVALID` | APK 被截断或重打包损坏，重新传输一遍 |
| 读取时报 `FileNotFoundException` | 选择器返回了失效的 provider URI。改用「扫描APK」，或把文件放到 `Android/data/com.privinstaller.app/files` |
| 刷完找不到应用 | `su -c 'ls -lZ /system/priv-app/PrivInstaller'`，并查看 Magisk 安装日志 |
| 回滚 | Magisk 里移除模块后重启，或 `su -c 'rm -rf /data/adb/modules/privinstaller && reboot'` |

## 安全说明

本模块把一个 `INSTALL_PACKAGES` 权限授予内置应用，这是很大的能力：任何能启动那个界面的
人都可以免确认地装 APK。请只在自己控制的设备上使用，不要把自己签名后的构建分发出去，
并把这把签名密钥当作真正的访问控制来对待。

应用本身刻意做得狭窄：无网络权限、不执行 shell、不调 `su`、没有后台服务、不注入其他进程，
只写自己的缓存目录和 `PackageInstaller` 会话。

## 不支持

- 拆分包（`.apks` / app bundle）；
- 卸载其他应用（只申请 `INSTALL_PACKAGES`，没有 `DELETE_PACKAGES`）；
- 绕过 `PackageManagerService` 内部实现的安装限制。如果 ROM 对任何调用者都拒绝安装，
  本工具会如实报 `BLOCKED` 并停下——这个上限是刻意保留的。

## 许可

MIT，见 [LICENSE](LICENSE)。
