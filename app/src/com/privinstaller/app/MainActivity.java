package com.privinstaller.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 特权安装器主界面（Miuix 风格）。
 *
 * 流程：选择 APK（扫描 / 文件选择器 / 打开方式 / 分享）→ 解析并展示图标、应用名、包名、版本、
 * 目标系统、最低系统、硬件架构 → 用户点「安装」或「取消」→ 点「安装」才提交特权
 * PackageInstaller 会话。界面不常驻日志，只在出错时弹窗展示错误日志（可一键复制）。
 * 复制到缓存目录的临时 APK 在安装完成 / 失败 / 取消后一律删除，不碰用户原文件。
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK_APK = 1001;
    private static final int REQ_STORAGE = 1002;
    private static final String PERM_INSTALL = "android.permission.INSTALL_PACKAGES";
    private static final String PERM_STORAGE = Manifest.permission.READ_EXTERNAL_STORAGE;
    private static final String MIME_APK = "application/vnd.android.package-archive";

    static WeakReference<MainActivity> sAlive;

    // ---- 视图 ----
    private ScrollView mScroll;
    private TextView mBanner;
    private TextView mBtnScan;
    private TextView mBtnPick;
    private LinearLayout mDetailCard;
    private ImageView mIcon;
    private TextView mAppName;
    private TextView mAppMeta;
    private TextView mValPkg;
    private TextView mValTarget;
    private TextView mValMin;
    private TextView mValAbi;
    private TextView mValInstalled;
    private LinearLayout mInstalledRow;
    private TextView mStatus;
    private TextView mBtnCancel;
    private TextView mBtnInstall;
    private LinearLayout mListCard;
    private LinearLayout mListContainer;
    private TextView mListTitle;

    // ---- 状态 ----
    private Uri mPendingUri;
    private File mCurrentApk;
    private ApkInfo mCurrentInfo;
    private boolean mInstalling = false;
    private boolean mLoading = false;
    private boolean mInstallDone = false;
    private int mLoadSeq = 0;
    private Drawable mDefaultIcon;

    /** 仅记录当前这次读取/安装的步骤；正常不展示，只在出错时拼进错误日志。 */
    private final List<String> mTrace = new ArrayList<>();

    /** 应用自己复制到 cacheDir 的临时 APK（安装结束 / 失败 / 取消后必须删除，用户原文件不动）。 */
    private File mTempFile;
    private static File sTempFile;

    // =====================================================================
    // 生命周期
    // =====================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(Ui.BG);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } catch (Throwable ignored) {
        }
        try {
            mDefaultIcon = getPackageManager().getDefaultActivityIcon();
        } catch (Throwable ignored) {
        }
        if (mDefaultIcon == null) {
            try {
                mDefaultIcon = getResources().getDrawable(R.drawable.ic_launcher);
            } catch (Throwable ignored) {
            }
        }
        cleanupStaleTemps();
        setContentView(buildUi());
        refreshPrivilege();
        updateButtons();
        sAlive = new WeakReference<MainActivity>(this);
        handleIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPrivilege();
        updateButtons();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadFromUri(data.getData());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            if (mPendingUri != null) {
                Uri u = mPendingUri;
                mPendingUri = null;
                loadFromUri(u);
            } else {
                startScan();
            }
            return;
        }
        if (mPendingUri != null) {
            mPendingUri = null;
            showError("无法读取文件", "缺少存储权限", "没有读取存储的权限，无法读取该文件。\n可以改为把 APK 放进应用投放目录：\n"
                    + externalDropDir().getAbsolutePath());
            return;
        }
        toast("未授予存储权限，只扫描应用私有目录");
        startScan();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sAlive != null && sAlive.get() == this) sAlive = null;
        if (isFinishing()) {
            mLoadSeq++;
            if (!mInstalling) cleanupTemp();
        }
    }

    // =====================================================================
    // 界面构建（纯代码，Miuix 风格）
    // =====================================================================

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private View buildUi() {
        mScroll = new ScrollView(this);
        mScroll.setBackgroundColor(Ui.BG);
        mScroll.setFillViewport(true);

        LinearLayout root = Ui.linear(this, LinearLayout.VERTICAL);
        int padH = Ui.dp(this, 14);
        root.setPadding(padH, Ui.dp(this, 14), padH, Ui.dp(this, 22));
        mScroll.addView(root, new ScrollView.LayoutParams(MATCH, WRAP));

        // ---- 头部：标题 + 版本胶囊 ----
        LinearLayout head = Ui.linear(this, LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.tv(this, "特权安装器", 22, Ui.TEXT, true);
        head.addView(title, Ui.lp(0, WRAP, 1f));
        TextView ver = Ui.tvMedium(this, "v" + appVersion(), 10.5f, Ui.TEXT2);
        ver.setPadding(Ui.dp(this, 9), Ui.dp(this, 3), Ui.dp(this, 9), Ui.dp(this, 3));
        ver.setBackground(Ui.solid(Ui.CHIP_BG, 100, this));
        head.addView(ver);
        root.addView(head);

        TextView sub = Ui.tv(this, "选中 APK 后先看信息，确认无误再点安装", 12, Ui.TEXT2, false);
        root.addView(sub, Ui.lpM(this, MATCH, WRAP, 0, 5, 0, 0));

        // ---- 特权状态条 ----
        mBanner = Ui.tvMedium(this, "", 11.5f, Ui.GREEN);
        mBanner.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 9));
        mBanner.setLineSpacing(Ui.dp(this, 2), 1f);
        root.addView(mBanner, Ui.lpM(this, MATCH, WRAP, 0, 11, 0, 0));

        // ---- 操作按钮 ----
        LinearLayout actions = Ui.linear(this, LinearLayout.HORIZONTAL);
        mBtnScan = Ui.pillButton(this, "扫描本机 APK", Ui.PRIMARY, Color.WHITE, Ui.RIPPLE_LIGHT,
                new Runnable() {
                    @Override
                    public void run() {
                        onScanClicked();
                    }
                });
        mBtnPick = Ui.pillButton(this, "选择文件", Ui.BLUE_SOFT, Ui.PRIMARY, Ui.RIPPLE,
                new Runnable() {
                    @Override
                    public void run() {
                        onPickClicked();
                    }
                });
        LinearLayout.LayoutParams scanLp = Ui.lp(0, WRAP, 1f);
        scanLp.rightMargin = Ui.dp(this, 8);
        actions.addView(mBtnScan, scanLp);
        actions.addView(mBtnPick, Ui.lp(0, WRAP, 1f));
        root.addView(actions, Ui.lpM(this, MATCH, WRAP, 0, 10, 0, 0));

        // ---- APK 详情卡（选中后才显示）----
        mDetailCard = Ui.card(this);
        mDetailCard.setVisibility(View.GONE);

        LinearLayout top = Ui.linear(this, LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        mIcon = new ImageView(this);
        mIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconSize = Ui.dp(this, 52);
        top.addView(mIcon, Ui.lp(iconSize, iconSize));

        LinearLayout nameCol = Ui.linear(this, LinearLayout.VERTICAL);
        mAppName = Ui.tv(this, "", 16, Ui.TEXT, true);
        mAppName.setMaxLines(2);
        mAppName.setEllipsize(TextUtils.TruncateAt.END);
        mAppMeta = Ui.tv(this, "", 11.5f, Ui.TEXT2, false);
        mAppMeta.setLineSpacing(Ui.dp(this, 2), 1f);
        nameCol.addView(mAppName);
        nameCol.addView(mAppMeta, Ui.lpM(this, MATCH, WRAP, 0, 4, 0, 0));
        LinearLayout.LayoutParams nameLp = Ui.lp(0, WRAP, 1f);
        nameLp.leftMargin = Ui.dp(this, 12);
        top.addView(nameCol, nameLp);
        mDetailCard.addView(top);

        mDetailCard.addView(Ui.divider(this));

        mValPkg = addInfoRow(mDetailCard, "包名");
        mValTarget = addInfoRow(mDetailCard, "目标系统");
        mValMin = addInfoRow(mDetailCard, "最低系统");
        mValAbi = addInfoRow(mDetailCard, "硬件架构");
        mValInstalled = addInfoRow(mDetailCard, "当前已装");
        mInstalledRow = (LinearLayout) mValInstalled.getParent();
        mInstalledRow.setVisibility(View.GONE);

        mStatus = Ui.tvMedium(this, "", 12, Ui.PRIMARY);
        mStatus.setGravity(Gravity.CENTER);
        mStatus.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 9));
        mStatus.setVisibility(View.GONE);
        mDetailCard.addView(mStatus, Ui.lpM(this, MATCH, WRAP, 0, 12, 0, 0));

        LinearLayout dbtns = Ui.linear(this, LinearLayout.HORIZONTAL);
        mBtnCancel = Ui.pillButton(this, "取消", Ui.CHIP_BG, 0xFF3A3F4B, 0x33000000,
                new Runnable() {
                    @Override
                    public void run() {
                        onCancelClicked();
                    }
                });
        mBtnInstall = Ui.pillButton(this, "安装", Ui.PRIMARY, Color.WHITE, Ui.RIPPLE_LIGHT,
                new Runnable() {
                    @Override
                    public void run() {
                        onInstallClicked();
                    }
                });
        LinearLayout.LayoutParams cancelLp = Ui.lp(0, WRAP, 1f);
        cancelLp.rightMargin = Ui.dp(this, 8);
        dbtns.addView(mBtnCancel, cancelLp);
        dbtns.addView(mBtnInstall, Ui.lp(0, WRAP, 1.4f));
        mDetailCard.addView(dbtns, Ui.lpM(this, MATCH, WRAP, 0, 12, 0, 0));

        root.addView(mDetailCard, Ui.lpM(this, MATCH, WRAP, 0, 12, 0, 0));

        // ---- 本机 APK 列表卡 ----
        mListCard = Ui.card(this);
        mListCard.setVisibility(View.GONE);
        LinearLayout lhead = Ui.linear(this, LinearLayout.HORIZONTAL);
        lhead.setGravity(Gravity.CENTER_VERTICAL);
        mListTitle = Ui.tv(this, "本机 APK", 14.5f, Ui.TEXT, true);
        lhead.addView(mListTitle, Ui.lp(0, WRAP, 1f));
        mListCard.addView(lhead);
        mListContainer = Ui.linear(this, LinearLayout.VERTICAL);
        mListCard.addView(mListContainer, Ui.lpM(this, MATCH, WRAP, 0, 4, 0, 0));
        root.addView(mListCard, Ui.lpM(this, MATCH, WRAP, 0, 12, 0, 0));

        // ---- 底部说明 ----
        TextView foot = Ui.tv(this,
                "经「打开方式」或「分享」发来的 APK 同样先展示信息，确认后才会安装。临时副本会在安装结束、失败或取消后自动删除。",
                10.5f, Ui.TEXT2, false);
        foot.setLineSpacing(Ui.dp(this, 2), 1f);
        root.addView(foot, Ui.lpM(this, MATCH, WRAP, 2, 14, 2, 0));

        return mScroll;
    }

    private TextView addInfoRow(LinearLayout parent, String label) {
        LinearLayout row = Ui.linear(this, LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        TextView l = Ui.tv(this, label, 12, Ui.TEXT2, false);
        row.addView(l, Ui.lp(Ui.dp(this, 64), WRAP));
        TextView v = Ui.tvMedium(this, "—", 12.5f, Ui.TEXT);
        v.setGravity(Gravity.END);
        row.addView(v, Ui.lp(0, WRAP, 1f));
        parent.addView(row, Ui.lpM(this, MATCH, WRAP, 0, 9, 0, 0));
        return v;
    }

    private String appVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi != null && !TextUtils.isEmpty(pi.versionName)) return pi.versionName;
        } catch (Throwable ignored) {
        }
        return "";
    }

    // =====================================================================
    // 入口 Intent（打开方式 / 分享）
    // =====================================================================

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            try {
                uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            } catch (Throwable ignored) {
            }
        }
        if (uri == null) return;
        loadFromUri(uri);
    }

    /** 读取 Uri 指向的 APK：解析出本地文件（必要时复制到 cacheDir 临时文件）后展示详情，不自动安装。 */
    private void loadFromUri(final Uri uri) {
        if (uri == null) return;
        if (mInstalling) {
            toast("正在安装中，请稍候…");
            return;
        }
        resetSelection();
        final String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        if ("file".equals(scheme) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            if (f.isFile() && f.canRead()) {
                selectFile(f);
                return;
            }
            if (!hasStorage()) {
                mPendingUri = uri;
                requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
                return;
            }
            showError("无法读取文件", "无法读取所选文件", "文件不存在或不可读：\n" + f.getAbsolutePath());
            return;
        }

        final int seq = mLoadSeq;
        mLoading = true;
        updateButtons();
        toast("正在读取 APK…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                persistPermission(uri);
                final Pick pick = resolveUriToLocal(uri);
                final File file = pick == null ? null : pick.file;
                final boolean temp = pick != null && pick.temp;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mLoading = false;
                        if (seq != mLoadSeq) {
                            if (temp) deleteQuietly(file);
                            updateButtons();
                            return;
                        }
                        if (file == null) {
                            updateButtons();
                            if (!hasStorage()) {
                                mPendingUri = uri;
                                requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
                            } else {
                                trace("读取 " + uri + " 失败（已尝试 openInputStream / openFileDescriptor / 真实路径）");
                                showError("无法读取文件", "读取所选文件失败",
                                        "没有文件读取权限，或文件选择器返回了失效地址。\n\n建议：\n· 把 APK 放到 /sdcard/Download 后用「扫描本机 APK」\n· 或放到 "
                                                + externalDropDir().getAbsolutePath());
                            }
                            return;
                        }
                        if (temp) adoptTemp(file);
                        selectFile(file);
                    }
                });
            }
        }, "prepare").start();
    }

    private static final class Pick {
        final File file;
        final boolean temp;

        Pick(File file, boolean temp) {
            this.file = file;
            this.temp = temp;
        }
    }

    /** 把 content:// 等 Uri 解析成本地可读 APK；需要复制时写入 cacheDir 的临时文件。 */
    private Pick resolveUriToLocal(Uri uri) {
        ContentResolver cr = getContentResolver();

        // 1) openInputStream
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
        } catch (Throwable ignored) {
        }
        if (in != null) {
            File tmp = copyStreamToTemp(in);
            if (tmp != null) return new Pick(tmp, true);
        }

        // 2) openFileDescriptor
        ParcelFileDescriptor pfd = null;
        try {
            pfd = cr.openFileDescriptor(uri, "r");
            if (pfd != null) {
                FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                File tmp = copyStreamToTemp(fis);
                if (tmp != null) return new Pick(tmp, true);
            }
        } catch (Throwable ignored) {
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
            }
        }

        // 3) 反查真实文件路径（直接使用原文件，不产生临时副本）
        File real = resolveRealPath(uri);
        if (real != null && real.isFile() && real.canRead()) return new Pick(real, false);

        return null;
    }

    private File copyStreamToTemp(InputStream in) {
        File tmp = null;
        OutputStream out = null;
        try {
            tmp = File.createTempFile("inst_", ".apk", getCacheDir());
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[64 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            out.flush();
            out.close();
            out = null;
            if (total <= 0) {
                deleteQuietly(tmp);
                return null;
            }
            return tmp;
        } catch (Throwable e) {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            deleteQuietly(tmp);
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void persistPermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
    }

    private File resolveRealPath(Uri uri) {
        try {
            // MediaStore DATA
            Cursor c = null;
            try {
                c = getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
                    if (idx >= 0) {
                        String p = c.getString(idx);
                        if (!TextUtils.isEmpty(p)) {
                            File f = new File(p);
                            if (f.isFile() && f.canRead()) return f;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable ignored) {
                    }
                }
            }

            // document/primary:xxx 与 raw:/storage/...
            String ssp = uri.getSchemeSpecificPart();
            if (ssp != null) {
                String s = Uri.decode(ssp);
                int idx = s.indexOf("primary:");
                if (idx >= 0) {
                    String rest = s.substring(idx + "primary:".length());
                    int q = rest.indexOf('?');
                    if (q >= 0) rest = rest.substring(0, q);
                    if (rest.startsWith("/")) rest = rest.substring(1);
                    File f = new File("/storage/emulated/0/" + rest);
                    if (f.isFile() && f.canRead()) return f;
                }
                int raw = s.indexOf("raw:");
                if (raw >= 0) {
                    String rest = s.substring(raw + "raw:".length());
                    int q = rest.indexOf('?');
                    if (q >= 0) rest = rest.substring(0, q);
                    if (rest.startsWith("/")) {
                        File f = new File(rest);
                        if (f.isFile() && f.canRead()) return f;
                    }
                }
            }

            // query 参数 path / file
            String pathParam = uri.getQueryParameter("path");
            if (!TextUtils.isEmpty(pathParam)) {
                File f = new File(pathParam);
                if (f.isFile() && f.canRead()) return f;
            }
            String fileParam = uri.getQueryParameter("file");
            if (!TextUtils.isEmpty(fileParam)) {
                File f = new File(fileParam);
                if (f.isFile() && f.canRead()) return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // =====================================================================
    // 解析 APK 并展示详情（只展示，不自动安装）
    // =====================================================================

    private void selectFile(final File apk) {
        final boolean isTemp = mTempFile != null && mTempFile.equals(apk);
        final int seq = mLoadSeq;
        mLoading = true;
        updateButtons();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ApkInfo info = ApkInfo.parse(MainActivity.this, apk);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != mLoadSeq) {
                            if (isTemp) cleanupTemp();
                            updateButtons();
                            return;
                        }
                        mLoading = false;
                        updateButtons();
                        if (info == null) {
                            if (isTemp) cleanupTemp();
                            showError("无法解析 APK", "这不是一个有效的 APK",
                                    "文件：" + apk.getName() + "（" + Ui.fmtSize(apk.length()) + "）\n\n可能已损坏、未下载完整，或只是改了后缀名。");
                            return;
                        }
                        showDetail(apk, info);
                    }
                });
            }
        }, "parse").start();
    }

    private void showDetail(File apk, ApkInfo info) {
        mCurrentApk = apk;
        mCurrentInfo = info;
        mInstallDone = false;
        mBtnCancel.setText("取消");
        mStatus.setVisibility(View.GONE);

        mIcon.setImageDrawable(info.icon != null ? info.icon : mDefaultIcon);
        mAppName.setText(info.label);
        mAppMeta.setText("v" + info.versionName + "（" + info.versionCode + "） · " + Ui.fmtSize(info.size));

        mValPkg.setText(info.packageName == null ? "—" : info.packageName);
        mValPkg.setTextColor(Ui.TEXT);

        // 目标系统
        if (info.targetSdk <= 0) {
            mValTarget.setText("未声明");
            mValTarget.setTextColor(Ui.TEXT);
        } else {
            mValTarget.setText(androidSystem(info.targetSdk));
            mValTarget.setTextColor(Ui.TEXT);
        }

        // 最低系统（高于本机标红）
        if (info.minSdk <= 0) {
            mValMin.setText("未声明");
            mValMin.setTextColor(Ui.TEXT);
        } else if (info.minSdk > Build.VERSION.SDK_INT) {
            mValMin.setText(androidSystem(info.minSdk) + " · 高于本机");
            mValMin.setTextColor(Ui.RED);
        } else {
            mValMin.setText(androidSystem(info.minSdk));
            mValMin.setTextColor(Ui.TEXT);
        }

        // 硬件架构
        fillAbi(info);

        // 已装版本
        if (info.hasInstalled) {
            String t = "v" + info.installedVersionName + "（" + info.installedVersionCode + "）";
            if (info.versionCode < info.installedVersionCode) t += " · 降级";
            else if (info.versionCode == info.installedVersionCode) t += " · 同版本";
            else t += " · 将覆盖";
            mValInstalled.setText(t);
            mInstalledRow.setVisibility(View.VISIBLE);
        } else {
            mInstalledRow.setVisibility(View.GONE);
        }

        mDetailCard.setVisibility(View.VISIBLE);
        updateButtons();
        mScroll.post(new Runnable() {
            @Override
            public void run() {
                mScroll.fullScroll(View.FOCUS_UP);
            }
        });
    }

    private void fillAbi(ApkInfo info) {
        if (info.abis == null || info.abis.isEmpty()) {
            mValAbi.setText("无原生库 · 全架构通用");
            mValAbi.setTextColor(Ui.TEXT);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < info.abis.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(info.abis.get(i));
        }
        boolean compat = isAbiCompatible(info.abis);
        if (!compat) sb.append(" · 本机不支持");
        mValAbi.setText(sb.toString());
        mValAbi.setTextColor(compat ? Ui.TEXT : Ui.RED);
    }

    private boolean isAbiCompatible(List<String> abis) {
        String[] supported = null;
        try {
            supported = Build.SUPPORTED_ABIS;
        } catch (Throwable ignored) {
        }
        if (supported == null) return true;
        for (String s : supported) {
            if (s == null) continue;
            if (abis.contains(s)) return true;
            if ("armeabi-v7a".equals(s) && abis.contains("armeabi")) return true;
        }
        return false;
    }

    private static String androidSystem(int api) {
        return "Android " + apiVersionName(api) + " · API " + api;
    }

    private static String apiVersionName(int api) {
        switch (api) {
            case 1: return "1.0";
            case 2: return "1.1";
            case 3: return "1.5";
            case 4: return "1.6";
            case 5: return "2.0";
            case 6: return "2.0.1";
            case 7: return "2.1";
            case 8: return "2.2";
            case 9: return "2.3";
            case 10: return "2.3.3";
            case 11: return "3.0";
            case 12: return "3.1";
            case 13: return "3.2";
            case 14: return "4.0";
            case 15: return "4.0.3";
            case 16: return "4.1";
            case 17: return "4.2";
            case 18: return "4.3";
            case 19: return "4.4";
            case 20: return "4.4W";
            case 21: return "5.0";
            case 22: return "5.1";
            case 23: return "6.0";
            case 24: return "7.0";
            case 25: return "7.1";
            case 26: return "8.0";
            case 27: return "8.1";
            case 28: return "9";
            case 29: return "10";
            case 30: return "11";
            case 31: return "12";
            case 32: return "12L";
            case 33: return "13";
            case 34: return "14";
            case 35: return "15";
            case 36: return "16";
            default: return String.valueOf(api);
        }
    }

    private void resetSelection() {
        mLoadSeq++;
        cleanupTemp();
        mCurrentApk = null;
        mCurrentInfo = null;
        mInstallDone = false;
        mTrace.clear();
        if (mDetailCard != null) mDetailCard.setVisibility(View.GONE);
        if (mStatus != null) mStatus.setVisibility(View.GONE);
        if (mInstalledRow != null) mInstalledRow.setVisibility(View.GONE);
        if (mBtnCancel != null) mBtnCancel.setText("取消");
    }

    private void onCancelClicked() {
        if (mInstalling) return;
        resetSelection();
        updateButtons();
        toast("已取消");
    }

    // =====================================================================
    // 扫描本机 APK
    // =====================================================================

    private void onScanClicked() {
        if (mLoading || mInstalling) return;
        if (hasStorage()) startScan();
        else requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
    }

    private void startScan() {
        if (mLoading || mInstalling) return;
        mLoading = true;
        updateButtons();
        toast("正在扫描…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<File> found = scanApks();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mLoading = false;
                        updateButtons();
                        renderList(found);
                    }
                });
            }
        }, "scan").start();
    }

    private List<File> scanApks() {
        List<File> out = new ArrayList<File>();
        LinkedHashSet<String> seen = new LinkedHashSet<String>();
        List<File> roots = new ArrayList<File>();
        roots.add(new File("/sdcard/Download"));
        roots.add(new File("/sdcard/Download/s"));
        roots.add(new File("/sdcard/apk"));
        roots.add(new File("/sdcard/APK"));
        try {
            File ext = getExternalFilesDir(null);
            if (ext != null) roots.add(ext);
        } catch (Throwable ignored) {
        }
        roots.add(getFilesDir());
        roots.add(new File("/sdcard"));
        long deadline = System.currentTimeMillis() + 8000L;
        for (File r : roots) {
            if (r == null || !r.isDirectory()) continue;
            walk(r, 0, 3, 60, deadline, out, seen);
            if (out.size() >= 60 || System.currentTimeMillis() > deadline) break;
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long d = b.lastModified() - a.lastModified();
                if (d > 0) return 1;
                if (d < 0) return -1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }

    private void walk(File dir, int depth, int maxDepth, int maxCount, long deadline,
                      List<File> out, LinkedHashSet<String> seen) {
        if (depth > maxDepth || out.size() >= maxCount || System.currentTimeMillis() > deadline) return;
        File[] list = null;
        try {
            list = dir.listFiles();
        } catch (Throwable ignored) {
        }
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= maxCount || System.currentTimeMillis() > deadline) return;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth == 0 && ("Android".equals(n) || "LOST.DIR".equals(n))) continue;
                walk(f, depth + 1, maxDepth, maxCount, deadline, out, seen);
            } else if (n.toLowerCase(Locale.ROOT).endsWith(".apk") && f.length() > 0) {
                String p = f.getAbsolutePath();
                if (seen.add(p)) out.add(f);
            }
        }
    }

    private File externalDropDir() {
        try {
            File ext = getExternalFilesDir(null);
            if (ext != null) return ext;
        } catch (Throwable ignored) {
        }
        return getFilesDir();
    }

    private void renderList(List<File> found) {
        mListContainer.removeAllViews();
        if (found == null || found.isEmpty()) {
            mListTitle.setText("本机 APK");
            TextView empty = Ui.tv(this,
                    "未找到 APK。\n把文件放到 /sdcard/Download，或放到投放目录：\n" + externalDropDir().getAbsolutePath() + "\n然后重新扫描或重启应用。",
                    12, Ui.TEXT2, false);
            empty.setLineSpacing(Ui.dp(this, 3), 1f);
            empty.setPadding(Ui.dp(this, 2), Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 6));
            mListContainer.addView(empty);
        } else {
            mListTitle.setText("本机 APK · " + found.size());
            for (int i = 0; i < found.size(); i++) {
                mListContainer.addView(buildListItem(found.get(i)));
            }
        }
        mListCard.setVisibility(View.VISIBLE);
    }

    private View buildListItem(final File f) {
        LinearLayout item = Ui.linear(this, LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setBackground(Ui.rippleMask(this, 12));
        int padH = Ui.dp(this, 6);
        int padV = Ui.dp(this, 8);
        item.setPadding(padH, padV, padH, padV);
        item.setClickable(true);
        item.setFocusable(true);
        item.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onApkItemClicked(f);
            }
        });

        TextView badge = Ui.tvMedium(this, "APK", 9, Color.WHITE);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.solid(Ui.PRIMARY, 9, this));
        int bsz = Ui.dp(this, 36);
        item.addView(badge, Ui.lp(bsz, bsz));

        LinearLayout col = Ui.linear(this, LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = Ui.lp(0, WRAP, 1f);
        clp.leftMargin = Ui.dp(this, 10);
        clp.rightMargin = Ui.dp(this, 4);

        TextView name = Ui.tvMedium(this, f.getName(), 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TextView sub = Ui.tv(this, Ui.fmtSize(f.length()) + " · " + shortDir(f), 10.5f, Ui.TEXT2, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.START);
        col.addView(name);
        col.addView(sub, Ui.lpM(this, MATCH, WRAP, 0, 2, 0, 0));
        item.addView(col, clp);

        TextView arrow = Ui.tv(this, "›", 18, Ui.TEXT2, false);
        item.addView(arrow);
        return item;
    }

    private String shortDir(File f) {
        File p = f.getParentFile();
        if (p == null) return "/";
        String s = p.getAbsolutePath();
        if (s.startsWith("/storage/emulated/0")) {
            s = "/sdcard" + s.substring("/storage/emulated/0".length());
        }
        return s;
    }

    private void onApkItemClicked(File f) {
        if (mInstalling) {
            toast("正在安装中，请稍候…");
            return;
        }
        resetSelection();
        selectFile(f);
    }

    // =====================================================================
    // 文件选择器
    // =====================================================================

    private void onPickClicked() {
        if (mLoading || mInstalling) return;
        pickApk();
    }

    private Intent buildGetContent(String mime) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return i;
    }

    private List<Intent> enumeratePickers() {
        List<Intent> out = new ArrayList<Intent>();
        LinkedHashSet<String> pkgSeen = new LinkedHashSet<String>();
        PackageManager pm = getPackageManager();
        Intent[] probes = new Intent[]{
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(MIME_APK),
                new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(MIME_APK),
                new Intent(Intent.ACTION_PICK).setType(MIME_APK)
        };
        for (Intent probe : probes) {
            List<ResolveInfo> ris = null;
            try {
                ris = pm.queryIntentActivities(probe, 0);
            } catch (Throwable ignored) {
            }
            if (ris == null) continue;
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || !pkgSeen.add(pkg)) continue;
                Intent launch = new Intent(probe);
                launch.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
                launch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                out.add(launch);
            }
        }
        return out;
    }

    private void pickApk() {
        final List<Intent> pickers = enumeratePickers();
        if (pickers.isEmpty()) {
            startPicker(Intent.createChooser(buildGetContent("*/*"), "选择 APK"));
            return;
        }
        if (pickers.size() == 1) {
            startPicker(pickers.get(0));
            return;
        }
        final String[] labels = new String[pickers.size()];
        PackageManager pm = getPackageManager();
        for (int i = 0; i < pickers.size(); i++) {
            Intent it = pickers.get(i);
            String label = null;
            try {
                ResolveInfo ri = pm.resolveActivity(it, 0);
                if (ri != null && ri.loadLabel(pm) != null) label = ri.loadLabel(pm).toString();
            } catch (Throwable ignored) {
            }
            if (TextUtils.isEmpty(label) && it.getComponent() != null) {
                label = it.getComponent().getPackageName();
            }
            labels[i] = TextUtils.isEmpty(label) ? "文件管理器" : label;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择文件管理器")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startPicker(pickers.get(which));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startPicker(Intent intent) {
        try {
            startActivityForResult(intent, REQ_PICK_APK);
        } catch (Throwable e) {
            try {
                startActivityForResult(Intent.createChooser(buildGetContent("*/*"), "选择 APK"), REQ_PICK_APK);
            } catch (Throwable e2) {
                showError("无法打开文件选择器", "没有可用的文件选择器", describe(e2));
            }
        }
    }

    // =====================================================================
    // 手动安装（用户点「安装」后执行）
    // =====================================================================

    private void onInstallClicked() {
        if (mInstalling || mCurrentApk == null || mCurrentInfo == null) return;
        if (mInstallDone) return;
        if (!isPrivileged()) {
            refreshPrivilege();
            showError("无法安装", "特权未生效",
                    "android.permission.INSTALL_PACKAGES 没有被授予。\n\n请确认已通过 Magisk 刷入 PrivInstaller 模块并重启设备，然后用下面的命令确认：\n"
                            + "su -c 'dumpsys package com.privinstaller.app | grep -i INSTALL_PACKAGES'\n（应显示 granted=true）");
            return;
        }
        if (!mCurrentApk.isFile()) {
            showError("无法安装", "APK 文件已不存在", "安装前文件已被删除或移动：" + mCurrentApk.getAbsolutePath());
            return;
        }
        final File apk = mCurrentApk;
        final ApkInfo info = mCurrentInfo;
        mInstalling = true;
        mTrace.clear();
        setStatus("正在安装…", Ui.PRIMARY, Ui.BLUE_SOFT);
        updateButtons();
        new Thread(new Runnable() {
            @Override
            public void run() {
                doInstall(apk, info);
            }
        }, "install").start();
    }

    private void doInstall(final File apk, final ApkInfo info) {
        trace("安装目标 " + info.packageName + " v" + info.versionName + "（" + info.versionCode + "）");
        trace("APK 文件 " + apk.getAbsolutePath() + " · " + Ui.fmtSize(apk.length())
                + (apk.equals(mTempFile) ? "（临时副本）" : ""));
        PackageInstaller installer = null;
        PackageInstaller.Session session = null;
        try {
            installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setSize(apk.length());
            int sessionId = installer.createSession(params);
            trace("创建安装会话 #" + sessionId);
            session = installer.openSession(sessionId);

            FileInputStream in = new FileInputStream(apk);
            long total = 0;
            try {
                OutputStream out = session.openWrite("base.apk", 0, apk.length());
                try {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    out.flush();
                    session.fsync(out);
                } finally {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                    }
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            trace("写入会话 " + Ui.fmtSize(total));
            if (total <= 0) throw new IllegalStateException("读取 APK 得到 0 字节");

            Intent resultIntent = new Intent(this, InstallResultReceiver.class)
                    .setAction(InstallResultReceiver.ACTION_INSTALL_RESULT)
                    .putExtra(InstallResultReceiver.EXTRA_SESSION, sessionId)
                    .putExtra(InstallResultReceiver.EXTRA_LABEL, info.label);
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, resultIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            session.commit(pending.getIntentSender());
            session = null;
            trace("会话已提交，等待系统返回结果");
        } catch (final Throwable e) {
            trace("提交安装失败：" + describe(e));
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {
                }
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    mInstalling = false;
                    cleanupTemp(); // 安装失败：清理临时副本
                    setStatus("✗ 安装失败", Ui.RED, Ui.RED_SOFT);
                    updateButtons();
                    showError("安装异常", "提交安装失败",
                            "异常：" + describe(e) + "\n\n" + buildErrorTail(-1, null));
                }
            });
        }
    }

    /** 由 InstallResultReceiver 回调（主线程）。 */
    static void deliverResult(int status, String message, String label) {
        MainActivity act = sAlive == null ? null : sAlive.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.onInstallResult(status, message, label);
        } else {
            cleanupTempStatic();
        }
    }

    private void onInstallResult(int status, String message, String label) {
        mInstalling = false;
        cleanupTemp(); // 安装完成或失败：清理复制到临时目录的 APK
        if (status == PackageInstaller.STATUS_SUCCESS) {
            mInstallDone = true;
            mTrace.clear();
            setStatus("✓ 安装成功" + (TextUtils.isEmpty(label) ? "" : "：" + label), Ui.GREEN, Ui.GREEN_SOFT);
            mBtnCancel.setText("关闭");
            refreshInstalledAfterSuccess();
            toast("安装成功" + (TextUtils.isEmpty(label) ? "" : "：" + label));
            updateButtons();
            return;
        }
        trace("安装结果：status=" + status + (TextUtils.isEmpty(message) ? "" : "，message=" + message));
        setStatus("✗ 安装失败", Ui.RED, Ui.RED_SOFT);
        String head = statusHeadline(status);
        showError("安装异常", "安装失败：" + head, buildErrorTail(status, message));
        toast("安装失败：" + head);
        updateButtons();
    }

    private void refreshInstalledAfterSuccess() {
        ApkInfo i = mCurrentInfo;
        if (i == null) return;
        try {
            PackageInfo cur = getPackageManager().getPackageInfo(i.packageName, 0);
            i.hasInstalled = true;
            i.installedVersionName = cur.versionName == null ? "?" : cur.versionName;
            i.installedVersionCode = cur.versionCode;
            mValInstalled.setText("v" + i.installedVersionName + "（" + i.installedVersionCode + "） · 已安装");
            mInstalledRow.setVisibility(View.VISIBLE);
        } catch (Throwable ignored) {
        }
    }

    private static String statusHeadline(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "安装被阻止（BLOCKED）";
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "安装被中止（ABORTED）";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "APK 无效（INVALID）";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "签名或版本冲突（CONFLICT）";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "存储空间不足（STORAGE）";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "与系统不兼容（INCOMPATIBLE）";
            case PackageInstaller.STATUS_FAILURE: return "安装失败（FAILURE）";
            default: return "安装失败（status=" + status + "）";
        }
    }

    private static String hintFor(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "ROM 在 PackageManagerService 内部拒绝了安装（拦截点高于本工具），可抓 logcat 查看 PackageManager / InstallPackage 相关日志。";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "签名不一致或版本降级，请先卸载旧版本后重试。";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "APK 被截断或已损坏，请重新传输文件。";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "存储空间不足，清理空间后再试。";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "系统版本或 CPU 架构与本机不兼容。";
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "安装被中止（可能被其他应用或系统打断）。";
            default:
                return "请查看上面的系统消息与执行记录。";
        }
    }

    private String buildErrorTail(int status, String message) {
        StringBuilder sb = new StringBuilder();
        ApkInfo i = mCurrentInfo;
        if (i != null) {
            sb.append("应用：").append(i.label).append("  v").append(i.versionName)
                    .append("（").append(i.versionCode).append("）\n");
            sb.append("包名：").append(i.packageName).append("\n");
        }
        if (status >= 0) {
            sb.append("状态码：").append(status).append("\n");
            sb.append("系统消息：").append(TextUtils.isEmpty(message) ? "（无）" : message).append("\n");
            sb.append("提示：").append(hintFor(status)).append("\n");
        }
        sb.append("\n执行记录（").append(timestamp()).append("）\n");
        synchronized (mTrace) {
            if (mTrace.isEmpty()) sb.append("· （无）\n");
            for (String line : mTrace) sb.append("· ").append(line).append("\n");
        }
        return sb.toString();
    }

    // =====================================================================
    // 错误日志（只在异常时弹窗展示）
    // =====================================================================

    private void showError(String title, final String headline, final String body) {
        if (isFinishing() || isDestroyed()) return;
        final String full = headline + "\n\n" + body;
        TextView tv = Ui.tv(this, full, 12, Ui.TEXT, false);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(Ui.dp(this, 3), 1f);
        int pad = Ui.dp(this, 18);
        ScrollView sc = new ScrollView(this);
        sc.setPadding(pad, Ui.dp(this, 6), pad, 0);
        sc.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sc)
                .setPositiveButton("复制错误日志", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyText(full);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void copyText(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("PrivInstaller error", text));
                toast("错误日志已复制");
            }
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    // 临时副本管理
    // =====================================================================

    private void adoptTemp(File f) {
        mTempFile = f;
        sTempFile = f;
    }

    /** 只删除应用自己复制到 cacheDir 的临时 APK，绝不删用户原文件。 */
    private void cleanupTemp() {
        File f = mTempFile != null ? mTempFile : sTempFile;
        mTempFile = null;
        sTempFile = null;
        deleteQuietly(f);
    }

    static void cleanupTempStatic() {
        File f = sTempFile;
        sTempFile = null;
        deleteQuietly(f);
    }

    /** 启动时清理上次异常退出（进程被杀等）残留的临时副本。 */
    private void cleanupStaleTemps() {
        File[] files = null;
        try {
            files = getCacheDir().listFiles();
        } catch (Throwable ignored) {
        }
        if (files == null) return;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName();
            if (n.startsWith("inst_") && n.endsWith(".apk")) deleteQuietly(f);
        }
    }

    private static void deleteQuietly(File f) {
        if (f == null) return;
        try {
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    // 状态与通用工具
    // =====================================================================

    private boolean isPrivileged() {
        try {
            return checkSelfPermission(PERM_INSTALL) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean hasStorage() {
        try {
            return checkSelfPermission(PERM_STORAGE) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    private void refreshPrivilege() {
        if (mBanner == null) return;
        if (isPrivileged()) {
            mBanner.setText("● 特权已生效 · 已获得 INSTALL_PACKAGES");
            mBanner.setTextColor(Ui.GREEN);
            mBanner.setBackground(Ui.solid(Ui.GREEN_SOFT, 12, this));
        } else {
            mBanner.setText("● 特权未生效 · 请刷入 Magisk 模块并重启设备");
            mBanner.setTextColor(Ui.RED);
            mBanner.setBackground(Ui.solid(Ui.RED_SOFT, 12, this));
        }
    }

    private void updateButtons() {
        boolean busy = mInstalling || mLoading;
        Ui.setEnabled(mBtnScan, !busy);
        Ui.setEnabled(mBtnPick, !busy);
        boolean fileOk = mCurrentApk != null && mCurrentApk.isFile();
        if (mBtnInstall != null) {
            mBtnInstall.setText(mInstalling ? "安装中…" : (mInstallDone ? "已安装" : "安装"));
            Ui.setEnabled(mBtnInstall, fileOk && !busy && !mInstallDone);
        }
        Ui.setEnabled(mBtnCancel, mCurrentApk != null && !mInstalling);
    }

    private void setStatus(String text, int color, int bgColor) {
        if (mStatus == null) return;
        mStatus.setText(text);
        mStatus.setTextColor(color);
        mStatus.setBackground(Ui.solid(bgColor, 10, this));
        mStatus.setVisibility(View.VISIBLE);
    }

    private void trace(String line) {
        if (line == null) return;
        synchronized (mTrace) {
            mTrace.add(line);
            if (mTrace.size() > 80) mTrace.remove(0);
        }
    }

    private static String timestamp() {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        } catch (Throwable e) {
            return "";
        }
    }

    private static String describe(Throwable e) {
        if (e == null) return "未知错误";
        String msg = e.getMessage();
        return e.getClass().getSimpleName() + (TextUtils.isEmpty(msg) ? "" : "：" + msg);
    }

    private void toast(String text) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    // APK 信息解析
    // =====================================================================

    static final class ApkInfo {
        String path;
        long size;
        String packageName;
        String label;
        String versionName;
        int versionCode;
        int minSdk;
        int targetSdk;
        Drawable icon;
        List<String> abis = new ArrayList<String>();
        boolean hasInstalled;
        String installedVersionName;
        int installedVersionCode;

        static ApkInfo parse(Context ctx, File apk) {
            if (ctx == null || apk == null || !apk.isFile() || apk.length() <= 0) return null;
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi;
            try {
                pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            } catch (Throwable e) {
                return null;
            }
            if (pi == null || TextUtils.isEmpty(pi.packageName)) return null;

            ApkInfo info = new ApkInfo();
            info.path = apk.getAbsolutePath();
            info.size = apk.length();
            info.packageName = pi.packageName;
            info.versionName = pi.versionName == null ? "?" : pi.versionName;
            info.versionCode = pi.versionCode;
            info.label = pi.packageName;

            ApplicationInfo ai = pi.applicationInfo;
            if (ai != null) {
                ai.sourceDir = apk.getAbsolutePath();
                ai.publicSourceDir = apk.getAbsolutePath();
                try {
                    CharSequence l = ai.loadLabel(pm);
                    if (l != null && l.length() > 0) info.label = l.toString();
                } catch (Throwable ignored) {
                }
                try {
                    info.icon = ai.loadIcon(pm);
                } catch (Throwable ignored) {
                }
                info.minSdk = ai.minSdkVersion;
                info.targetSdk = ai.targetSdkVersion;
            }
            info.abis = readAbis(apk);
            try {
                PackageInfo cur = pm.getPackageInfo(info.packageName, 0);
                info.hasInstalled = true;
                info.installedVersionName = cur.versionName == null ? "?" : cur.versionName;
                info.installedVersionCode = cur.versionCode;
            } catch (Throwable ignored) {
            }
            return info;
        }

        private static List<String> readAbis(File apk) {
            LinkedHashSet<String> set = new LinkedHashSet<String>();
            ZipFile zf = null;
            try {
                zf = new ZipFile(apk);
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e == null) continue;
                    String n = e.getName();
                    if (n == null || !n.startsWith("lib/")) continue;
                    int slash = n.indexOf('/', 4);
                    if (slash > 4) set.add(n.substring(4, slash));
                }
            } catch (Throwable ignored) {
            } finally {
                if (zf != null) {
                    try {
                        zf.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            List<String> list = new ArrayList<String>(set);
            Collections.sort(list);
            return list;
        }
    }
}