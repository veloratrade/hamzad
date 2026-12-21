package com.velora.mcsmoke;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.widget.TextView;

import java.util.Arrays;

public class ProbeActivity extends Activity {
    private static final String TAG = "MCSMOKE";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StringBuilder sb = new StringBuilder();
        sb.append("TARGET_STARTED pkg=").append(getPackageName())
                .append(" process=").append(android.app.Application.getProcessName())
                .append(" uid=").append(Process.myUid());
        PackageManager pm = getPackageManager();
        sb.append(" gms=").append(version(pm, "com.google.android.gms"));
        sb.append(" vending=").append(version(pm, "com.android.vending"));
        try {
            PackageInfo self = pm.getPackageInfo(getPackageName(), 0);
            sb.append(" splitNames=").append(Arrays.toString(self.splitNames));
        } catch (Throwable t) {
            sb.append(" splitNames=ERR:").append(t);
        }
        try {
            sb.append(" installer=").append(pm.getInstallSourceInfo(getPackageName()).getInstallingPackageName());
        } catch (Throwable t) {
            sb.append(" installer=ERR:").append(t.getClass().getSimpleName());
        }
        try {
            sb.append(" gmsServices=").append(pm.queryIntentServices(new Intent("com.google.android.gms.measurement.START").setPackage("com.google.android.gms"), 0).size());
        } catch (Throwable t) {
            sb.append(" gmsServices=ERR");
        }
        try {
            Intent lic = new Intent("com.android.vending.licensing.ILicensingService").setPackage("com.android.vending");
            sb.append(" licensing=").append(pm.queryIntentServices(lic, 0).size());
        } catch (Throwable t) {
            sb.append(" licensing=ERR");
        }
        Log.i(TAG, sb.toString());
        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        setContentView(tv);
    }

    private static String version(PackageManager pm, String pkg) {
        try {
            return pm.getPackageInfo(pkg, 0).versionName;
        } catch (Throwable t) {
            return "missing";
        }
    }
}
