package com.privinstaller.app;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_PICK_APK = 1001;
    private static final int REQ_STORAGE = 1002;
    private static final String PERM_INSTALL = "android.permission.INSTALL_PACKAGES";
    private static final String PERM_STORAGE = Manifest.permission.READ_EXTERNAL_STORAGE;

    static WeakReference<MainActivity> sAlive;

    private TextView mTvPrivilege;
    private TextView mTvInfo;
    private TextView mTvLog;
    private Button mBtnScan;
    private Button mBtnPick;
    private ListView mList;

    private final SimpleDateFormat mTimeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final List<File> mApks = new ArrayList<>();
    private ArrayAdapter<String> mAdapter;
    private Uri mPendingUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        mTvPrivilege = findViewById(R.id.tv_privilege);
        mTvInfo = findViewById(R.id.tv_info);
        mTvLog = findViewById(R.id.tv_log);
        mBtnScan = findViewById(R.id.btn_scan);
        mBtnPick = findViewById(R.id.btn_pick);
        mList = findViewById(R.id.list_apk);

        mAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, new ArrayList<String>()) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    ((TextView) v).setSingleLine(true);
                    ((TextView) v).setEllipsize(TextUtils.TruncateAt.MIDDLE);
                }
                return v;
            }
        };
        mList.setAdapter(mAdapter);
        mList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < mApks.size()) {
                    installFile(mApks.get(position));
                }
            }
        });

        mBtnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ensureStorageThenScan();
            }
        });
        mBtnPick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickApk();
            }
        });

        sAlive = new WeakReference<>(this);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPrivilege();
    }

    @Override
    protected void onDestroy() {
        if (sAlive != null && sAlive.get() == this) {
            sAlive = null;
        }
        super.onDestroy();
    }

    // ---------------- 特权与权限 ----------------

    private boolean isPrivileged() {
        return checkSelfPermission(PERM_INSTALL) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasStorage() {
        return checkSelfPermission(PERM_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshPrivilege() {
        if (isPrivileged()) {
            mTvPrivilege.setText("特权状态：已生效（INSTALL_PACKAGES 已授予）");
            mTvPrivilege.setTextColor(0xFF2E7D32);
            mBtnScan.setEnabled(true);
            mBtnPick.setEnabled(true);
        } else {
            mTvPrivilege.setText("特权状态：未生效 —— 请刷入模块并重启");
            mTvPrivilege.setTextColor(0xFFC62828);
            mBtnScan.setEnabled(false);
            mBtnPick.setEnabled(false);
        }
    }

    private void ensureStorageThenScan() {
        if (hasStorage()) {
            startScan();
        } else {
            requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                log("已获得存储读取权限");
                if (mPendingUri != null) {
                    Uri u = mPendingUri;
                    mPendingUri = null;
                    log("继续安装之前选择的文件…");
                    installFromUri(u);
                } else {
                    startScan();
                }
            } else {
                log("未授予存储权限，只扫描应用私有目录（其余位置不可读）");
                mPendingUri = null;
                startScan();
            }
        }
    }

    // ---------------- 扫描本机 APK ----------------

    private File externalDropDir() {
        File d = getExternalFilesDir(null);
        if (d == null) {
            d = new File(Environment.getExternalStorageDirectory(), "PrivInstaller");
        }
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    private void startScan() {
        log("开始扫描本机 APK…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<File> found = scanApks();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mApks.clear();
                        mApks.addAll(found);
                        mAdapter.clear();
                        for (File f : found) {
                            mAdapter.add(f.getName() + "  (" + formatSize(f.length()) + ")");
                        }
                        mAdapter.notifyDataSetChanged();
                        if (found.isEmpty()) {
                            log("未找到 APK。请放到 /sdcard/Download/ 或 "
                                    + externalDropDir().getAbsolutePath() + " 后重试");
                        } else {
                            log("找到 " + found.size() + " 个 APK，点击列表项安装");
                        }
                    }
                });
            }
        }).start();
    }

    private List<File> scanApks() {
        List<File> out = new ArrayList<>();
        LinkedHashSet<File> roots = new LinkedHashSet<>();
        File ext = Environment.getExternalStorageDirectory();
        roots.add(new File(ext, "Download"));
        roots.add(new File(ext, "Downloads"));
        roots.add(new File(ext, "apk"));
        roots.add(new File(ext, "APK"));
        roots.add(externalDropDir());
        roots.add(getFilesDir());
        roots.add(ext);

        long deadline = System.currentTimeMillis() + 8000;
        for (File r : roots) {
            if (out.size() >= 60 || System.currentTimeMillis() > deadline) break;
            walk(r, 0, 3, out, deadline);
        }
        return out;
    }

    private void walk(File dir, int depth, int maxDepth, List<File> out, long deadline) {
        if (dir == null || out.size() >= 60 || System.currentTimeMillis() > deadline) return;
        File[] list;
        try {
            list = dir.listFiles();
        } catch (Throwable e) {
            return;
        }
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= 60 || System.currentTimeMillis() > deadline) return;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth == 0 && ("Android".equals(name) || "LOST.DIR".equals(name))) continue;
                if (depth < maxDepth) walk(f, depth + 1, maxDepth, out, deadline);
            } else if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                boolean dup = false;
                for (File e : out) {
                    if (e.getAbsolutePath().equals(f.getAbsolutePath())) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) out.add(f);
            }
        }
    }

    // ---------------- 选择文件（系统选择器 + 第三方文件管理器） ----------------

    /** 列出本机所有能“选文件”的入口，同一应用只保留最适合的那个 */
    private List<Intent> enumeratePickers() {
        PackageManager pm = getPackageManager();
        List<Intent> out = new ArrayList<>();
        java.util.LinkedHashSet<String> seenPkg = new java.util.LinkedHashSet<>();

        List<Intent> probes = new ArrayList<>();
        probes.add(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"));
        probes.add(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/vnd.android.package-archive"));
        probes.add(new Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"));
        probes.add(new Intent(Intent.ACTION_GET_CONTENT)
                .setType("application/vnd.android.package-archive"));
        probes.add(new Intent(Intent.ACTION_PICK)
                .setType("application/vnd.android.package-archive"));

        for (Intent probe : probes) {
            List<android.content.pm.ResolveInfo> list;
            try {
                list = pm.queryIntentActivities(probe, 0);
            } catch (Throwable e) {
                continue;
            }
            for (android.content.pm.ResolveInfo ri : list) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (seenPkg.contains(pkg)) continue;
                seenPkg.add(pkg);
                Intent i = new Intent(probe);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                i.setClassName(pkg, ri.activityInfo.name);
                out.add(i);
            }
        }
        return out;
    }

    private void pickApk() {
        final List<Intent> pickers = enumeratePickers();
        if (pickers.isEmpty()) {
            log("本机没有可用的文件选择器，请用“扫描APK”安装");
            return;
        }
        if (pickers.size() == 1) {
            startPicker(pickers.get(0));
            return;
        }
        final String[] labels = new String[pickers.size()];
        for (int i = 0; i < pickers.size(); i++) {
            Intent it = pickers.get(i);
            String label = null;
            try {
                label = String.valueOf(getPackageManager()
                        .getApplicationLabel(getPackageManager()
                                .getApplicationInfo(it.getComponent().getPackageName(), 0)));
            } catch (Throwable ignored) {
            }
            if (TextUtils.isEmpty(label) || "null".equals(label)) {
                label = it.getComponent().getPackageName();
            }
            labels[i] = label;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择文件管理器")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        startPicker(pickers.get(which));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startPicker(Intent intent) {
        log("打开选择器 " + intent.getComponent().flattenToShortString()
                + " action=" + intent.getAction());
        try {
            startActivityForResult(intent, REQ_PICK_APK);
        } catch (Throwable e) {
            log("选择器启动失败 " + describe(e));
            // 再退一步：用系统通用选择框把所有能处理它的应用列出来
            try {
                Intent chooser = Intent.createChooser(
                        new Intent(Intent.ACTION_GET_CONTENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*"), "选择 APK");
                startActivityForResult(chooser, REQ_PICK_APK);
            } catch (Throwable e2) {
                log("均无法启动选择器 " + describe(e2));
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                installFromUri(data.getData());
            } else if (resultCode == RESULT_CANCELED) {
                log("已取消选择");
            } else {
                log("选择器返回异常 resultCode=" + resultCode);
            }
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri != null) {
            final Uri target = uri;
            mBtnScan.post(new Runnable() {
                @Override
                public void run() {
                    installFromUri(target);
                }
            });
        }
    }

    // ---------------- 安装流程 ----------------

    private void installFromUri(Uri uri) {
        if (!isPrivileged()) {
            refreshPrivilege();
            log("拒绝安装：" + PERM_INSTALL + " 未授予");
            return;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        String authority = uri.getAuthority() == null ? "" : uri.getAuthority();
        log("收到文件 " + scheme + "://" + authority + " " + uri.getLastPathSegment());

        if ("file".equals(scheme) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            if (f.isFile() && f.canRead()) {
                log("按本地路径读取 " + f.getAbsolutePath());
                installFile(f);
                return;
            }
            log("本地路径不可读（可能缺存储权限） " + f.getAbsolutePath());
            if (!hasStorage()) {
                mPendingUri = uri;
                requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
                return; // 授权后自动继续
            }
        }

        persistPermission(uri);

        File tmp = tryCopy(uri, "openInputStream", 1);
        if (tmp == null) tmp = tryCopy(uri, "openFileDescriptor", 2);
        if (tmp == null) {
            File real = resolveRealPath(uri);
            if (real != null && real.isFile() && real.canRead()) {
                log("还原真实路径成功 " + real.getAbsolutePath());
                installFile(real);
                return;
            }
        }
        if (tmp == null && !hasStorage()) {
            mPendingUri = uri;
            log("读取失败且无存储权限，申请权限后重试");
            requestPermissions(new String[]{PERM_STORAGE}, REQ_STORAGE);
            return;
        }
        if (tmp == null) {
            log("读取文件失败。请把 APK 放到 " + externalDropDir().getAbsolutePath()
                    + " 或 /sdcard/Download/ 后用“扫描”安装");
            return;
        }
        doInstall(tmp, tmp.getName());
    }

    private void persistPermission(Uri uri) {
        if (Build.VERSION.SDK_INT >= 19) {
            try {
                getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
                // 来自 SEND/VIEW 的 uri 不支持持久授权，忽略
            }
        }
    }

    private File tryCopy(Uri uri, String how, int idx) {
        File tmp = new File(getCacheDir(), "inst_" + idx + ".apk");
        InputStream in = null;
        try {
            if (idx == 2) {
                ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) {
                    log("策略" + idx + "(" + how + ") 返回空 fd");
                    return null;
                }
                in = new FileInputStream(pfd.getFileDescriptor());
            } else {
                in = getContentResolver().openInputStream(uri);
            }
            if (in == null) {
                log("策略" + idx + "(" + how + ") 返回空流");
                return null;
            }
            long size = copy(in, tmp);
            log("策略" + idx + "(" + how + ") 成功 复制 " + formatSize(size));
            return tmp;
        } catch (Throwable e) {
            log("策略" + idx + "(" + how + ") 失败 " + describe(e));
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    private long copy(InputStream in, File dst) throws IOException {
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            out.flush();
            out.getFD().sync();
            return total;
        } finally {
            closeQuietly(out);
        }
    }

    private File resolveRealPath(Uri uri) {
        File byMedia = resolveMediaStore(uri);
        if (byMedia != null) return byMedia;
        try {
            String p = uri.getPath();
            if (p == null) return null;
            int i = p.indexOf("/document/");
            if (i >= 0) {
                String doc = Uri.decode(p.substring(i + "/document/".length()));
                if (doc.startsWith("primary:")) {
                    return new File(Environment.getExternalStorageDirectory(),
                            doc.substring("primary:".length()));
                }
                // 形如 1A2B-3C4D:Download/x.apk（SD 卡）
                int c = doc.indexOf(':');
                if (c > 0) {
                    String vol = doc.substring(0, c);
                    File sd = new File("/storage/" + vol, doc.substring(c + 1));
                    if (sd.exists()) return sd;
                }
            }
            // 第三方文件管理器常把真实路径塞在 query 里
            String qp = uri.getQueryParameter("path");
            if (qp == null) qp = uri.getQueryParameter("file");
            if (qp != null && qp.startsWith("/")) return new File(qp);
            if (p.startsWith("/")) return new File(p);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** content://media/... → MediaStore 里的真实路径（需要存储权限） */
    private File resolveMediaStore(Uri uri) {
        if (!"media".equals(uri.getAuthority())) return null;
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(uri,
                    new String[]{android.provider.MediaStore.MediaColumns.DATA},
                    null, null, null);
            if (c != null && c.moveToFirst()) {
                String path = c.getString(0);
                if (!TextUtils.isEmpty(path)) {
                    File f = new File(path);
                    if (f.isFile() && f.canRead()) return f;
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
        return null;
    }

    private void installFile(final File apk) {
        if (!isPrivileged()) {
            refreshPrivilege();
            log("拒绝安装：" + PERM_INSTALL + " 未授予");
            return;
        }
        if (apk == null || !apk.isFile()) {
            log("文件不存在 " + apk);
            return;
        }
        if (!apk.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            log("不是 .apk 文件 " + apk.getName());
            return;
        }
        doInstall(apk, apk.getName());
    }

    private void doInstall(final File apk, String displayName) {
        PackageManager pm = getPackageManager();
        PackageInfo archive = null;
        try {
            archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        } catch (Throwable e) {
            log("解析 APK 异常 " + describe(e));
        }
        if (archive == null || TextUtils.isEmpty(archive.packageName)) {
            log("解析失败：不是有效 APK（" + displayName + "）");
            return;
        }

        String pkg = archive.packageName;
        String label = pkg;
        try {
            ApplicationInfo ai = archive.applicationInfo;
            if (ai != null) {
                ai.sourceDir = apk.getAbsolutePath();
                ai.publicSourceDir = apk.getAbsolutePath();
                CharSequence l = ai.loadLabel(pm);
                if (!TextUtils.isEmpty(l)) label = l.toString();
            }
        } catch (Throwable ignored) {
        }

        String versionDesc = "v" + (archive.versionName == null ? "?" : archive.versionName)
                + " (" + archive.versionCode + ")";
        String existing = "";
        try {
            PackageInfo cur = pm.getPackageInfo(pkg, 0);
            existing = "  已装 v" + cur.versionName + " (" + cur.versionCode + ")，将覆盖";
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        mTvInfo.setText("目标 " + label + "\n包名 " + pkg + "\n版本 " + versionDesc + existing);
        log("准备安装 " + label + " " + pkg + " " + versionDesc);

        PackageInstaller installer = pm.getPackageInstaller();
        PackageInstaller.Session session = null;
        int sessionId = -1;
        try {
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setSize(apk.length());
            sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);

            long total = 0;
            FileInputStream in = new FileInputStream(apk);
            try {
                OutputStream out = session.openWrite("base.apk", 0, apk.length());
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    out.flush();
                    session.fsync(out);
                } finally {
                    closeQuietly(out);
                }
            } finally {
                closeQuietly(in);
            }
            log("已写入会话 " + formatSize(total));

            Intent resultIntent = new Intent(this, InstallResultReceiver.class)
                    .setAction(InstallResultReceiver.ACTION_INSTALL_RESULT)
                    .putExtra(InstallResultReceiver.EXTRA_SESSION, sessionId)
                    .putExtra(InstallResultReceiver.EXTRA_LABEL, label);
            PendingIntent pending = PendingIntent.getBroadcast(
                    this, sessionId, resultIntent, PendingIntent.FLAG_UPDATE_CURRENT);

            session.commit(pending.getIntentSender());
            session = null;
            log("会话已提交，等待系统返回结果…");
        } catch (Throwable e) {
            log("提交安装失败 " + describe(e));
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void deliverResult(int status, String message, String label) {
        MainActivity act = sAlive == null ? null : sAlive.get();
        if (act != null) {
            act.onInstallResult(status, message, label);
        }
    }

    private void onInstallResult(int status, String message, String label) {
        String statusText;
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                statusText = "安装成功";
                break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                statusText = "安装被阻止（BLOCKED）";
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                statusText = "安装被中止（ABORTED）";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                statusText = "APK 无效（INVALID）";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                statusText = "与已装版本冲突（CONFLICT）";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                statusText = "存储空间不足（STORAGE）";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                statusText = "系统不兼容（INCOMPATIBLE）";
                break;
            case PackageInstaller.STATUS_FAILURE:
                statusText = "安装失败（FAILURE）";
                break;
            default:
                statusText = "未知状态（" + status + "）";
                break;
        }
        String who = TextUtils.isEmpty(label) ? "" : "【" + label + "】";
        String full = who + statusText + (TextUtils.isEmpty(message) ? "" : "：" + message);
        log(full);
        Toast.makeText(this, full, Toast.LENGTH_LONG).show();
    }

    // ---------------- 工具 ----------------

    private static String describe(Throwable e) {
        String msg = e.getMessage();
        return e.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void log(String line) {
        String ts = mTimeFmt.format(new Date());
        mTvLog.append("[" + ts + "] " + line + "\n");
        CharSequence t = mTvLog.getText();
        if (t.length() > 4000) {
            mTvLog.setText(t.subSequence(t.length() - 4000, t.length()));
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        return String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f);
    }
}
