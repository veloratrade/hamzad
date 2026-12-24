package top.niunaijun.blackbox.proxy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

import androidx.annotation.Nullable;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.HookManager;
import top.niunaijun.blackbox.fake.service.HCallbackProxy;
import top.niunaijun.blackbox.proxy.record.ProxyActivityRecord;
import top.niunaijun.blackbox.utils.IntentSanitizer;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.Slog;


public class ProxyActivity extends Activity {
    public static final String TAG = "ProxyActivity";

    
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.d(TAG, "onCreate");
        finish();

        HookManager.get().checkEnv(HCallbackProxy.class);


        ProxyActivityRecord record = ProxyActivityRecord.create(getIntent());
        // 0.2.21 (owner, Android 17 "tapping a copy opens Hamzad"): this stub's own onCreate only
        // runs when the copy process did not swap it for the copy's activity (HCallbackProxy). Say
        // so in the log and in a small file Hamzad's launch watch adds to its automatic report.
        noteFallback(record);
        if (record.mTarget != null) {
            record.mTarget.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
            IntentSanitizer.restoreSanitizedClassExtras(record.mTarget, BActivityThread.getApplication().getClassLoader());
            startActivity(record.mTarget);
            return;
        }
    }

    private void noteFallback(ProxyActivityRecord record) {
        try {
            String target = record.mTarget == null ? "null"
                    : (record.mTarget.getComponent() != null ? record.mTarget.getComponent().flattenToShortString() : String.valueOf(record.mTarget.getPackage()));
            String info = record.mActivityInfo == null ? "null" : record.mActivityInfo.packageName + "/" + record.mActivityInfo.name;
            String line = System.currentTimeMillis() + "\t" + getClass().getSimpleName() + " user=" + record.mUserId
                    + " target=" + target + " info=" + info + " appConfig=" + (BActivityThread.getAppConfig() != null)
                    + " sdk=" + android.os.Build.VERSION.SDK_INT;
            Log.w("MultiCloneLaunch", "proxy fallback: " + line);
            android.content.Context host = BlackBoxCore.getContext();
            if (host == null) return;
            java.io.File dir = new java.io.File(host.getApplicationInfo().dataDir, "files");
            java.io.File f = new java.io.File(dir, "launch-fallback.txt");
            if (f.length() > 16 * 1024) f.delete();
            try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
                w.write(line + "\n");
            }
        } catch (Throwable t) {
            Log.w("MultiCloneLaunch", "proxy fallback note failed: " + t);
        }
    }

    public static class P0 extends ProxyActivity {

    }

    public static class P1 extends ProxyActivity {

    }

    public static class P2 extends ProxyActivity {

    }

    public static class P3 extends ProxyActivity {

    }

    public static class P4 extends ProxyActivity {

    }

    public static class P5 extends ProxyActivity {

    }

    public static class P6 extends ProxyActivity {

    }

    public static class P7 extends ProxyActivity {

    }

    public static class P8 extends ProxyActivity {

    }

    public static class P9 extends ProxyActivity {

    }

    public static class P10 extends ProxyActivity {

    }

    public static class P11 extends ProxyActivity {

    }

    public static class P12 extends ProxyActivity {

    }

    public static class P13 extends ProxyActivity {

    }

    public static class P14 extends ProxyActivity {

    }

    public static class P15 extends ProxyActivity {

    }

    public static class P16 extends ProxyActivity {

    }

    public static class P17 extends ProxyActivity {

    }

    public static class P18 extends ProxyActivity {

    }

    public static class P19 extends ProxyActivity {

    }

    public static class P20 extends ProxyActivity {

    }

    public static class P21 extends ProxyActivity {

    }

    public static class P22 extends ProxyActivity {

    }

    public static class P23 extends ProxyActivity {

    }

    public static class P24 extends ProxyActivity {

    }

    public static class P25 extends ProxyActivity {

    }

    public static class P26 extends ProxyActivity {

    }

    public static class P27 extends ProxyActivity {

    }

    public static class P28 extends ProxyActivity {

    }

    public static class P29 extends ProxyActivity {

    }

    public static class P30 extends ProxyActivity {

    }

    public static class P31 extends ProxyActivity {

    }

    public static class P32 extends ProxyActivity {

    }

    public static class P33 extends ProxyActivity {

    }

    public static class P34 extends ProxyActivity {

    }

    public static class P35 extends ProxyActivity {

    }

    public static class P36 extends ProxyActivity {

    }

    public static class P37 extends ProxyActivity {

    }

    public static class P38 extends ProxyActivity {

    }

    public static class P39 extends ProxyActivity {

    }

    public static class P40 extends ProxyActivity {

    }

    public static class P41 extends ProxyActivity {

    }

    public static class P42 extends ProxyActivity {

    }

    public static class P43 extends ProxyActivity {

    }

    public static class P44 extends ProxyActivity {

    }

    public static class P45 extends ProxyActivity {

    }

    public static class P46 extends ProxyActivity {

    }

    public static class P47 extends ProxyActivity {

    }

    public static class P48 extends ProxyActivity {

    }

    public static class P49 extends ProxyActivity {

    }
}
