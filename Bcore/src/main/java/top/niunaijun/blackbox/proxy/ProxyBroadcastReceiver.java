package top.niunaijun.blackbox.proxy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.RemoteException;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class ProxyBroadcastReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxyBroadcastReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        intent.setExtrasClassLoader(context.getClassLoader());
        ProxyBroadcastRecord record = ProxyBroadcastRecord.create(intent);
        if (record.mIntent == null) {
            return;
        }
        PendingResult pendingResult = goAsync();
        // 0.2.22: never let a stuck engine hold this broadcast to the ANR timeout.
        // finish() is idempotent for our purpose; the engine path may finish earlier.
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try { pendingResult.finish(); } catch (Throwable ignored) {}
        }, 5000);
        try {
            BlackBoxCore.getBActivityManager().scheduleBroadcastReceiver(record.mIntent, new PendingResultData(pendingResult), record.mUserId);
        } catch (Throwable e) {
            try { pendingResult.finish(); } catch (Throwable ignored) {}
        }
    }
}