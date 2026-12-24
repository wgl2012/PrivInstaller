package com.privinstaller.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

public class InstallResultReceiver extends BroadcastReceiver {

    public static final String ACTION_INSTALL_RESULT = "com.privinstaller.app.INSTALL_RESULT";
    public static final String EXTRA_SESSION = "session";
    public static final String EXTRA_LABEL = "label";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) {
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String label = intent.getStringExtra(EXTRA_LABEL);

        if (MainActivity.sAlive != null && MainActivity.sAlive.get() != null) {
            MainActivity.deliverResult(status, message, label);
        } else {
            // Activity 已不在前台：清理临时副本并至少给一个提示
            MainActivity.cleanupTempStatic();
            String text = (status == PackageInstaller.STATUS_SUCCESS ? "安装成功" : "安装失败")
                    + (message == null ? "" : "：" + message);
            Toast.makeText(context.getApplicationContext(), text, Toast.LENGTH_LONG).show();
        }
    }
}
