package com.velora.mcsmoke;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.widget.TextView;

import com.google.android.gms.common.GoogleApiAvailability;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;

public class ProbeActivity extends Activity {
    private static final String TAG = "MCSMOKE";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StringBuilder sb = new StringBuilder();
        sb.append("TARGET_STARTED pkg=").append(getPackageName())
                .append(" process=").append(android.app.Application.getProcessName())
                .append(" uid=").append(Process.myUid())
                .append(" pid=").append(Process.myPid());
        // Private-data persistence probe: a run counter in this copy's own files dir. The smoke
        // test reads it back after the host upgrade (the copy's data must survive) and on a new
        // copy (each copy must have its own data).
        sb.append(" runs=").append(bumpRuns());
        sb.append(" filesDir=").append(getFilesDir().getAbsolutePath());
        // 0.2.9: per-copy Android Keystore + clipboard from a copy (KeystoreProbe).
        sb.append(KeystoreProbe.run(this));
        // 0.2.10: this app's own AccountManager account (account backup/restore check).
        sb.append(AccountProbe.run(this));
        // 0.2.22: fake signed-in mail login (prefs + SQLite + file) for the delete-data-wipe smoke.
        sb.append(LoginProbe.run(this));
        PackageManager pm = getPackageManager();
        sb.append(" gms=").append(version(pm, "com.google.android.gms"));
        sb.append(" vending=").append(version(pm, "com.android.vending"));
        // What an app like Hark checks before it runs: Google Play services + Play Store present,
        // Google-signed, same signature (0 = SUCCESS, 1 = SERVICE_MISSING, 9 = SERVICE_INVALID).
        try {
            sb.append(" gmsAvail=").append(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this));
        } catch (Throwable t) {
            sb.append(" gmsAvail=ERR:").append(t.getClass().getSimpleName());
        }
        sb.append(" gmsSig=").append(signature(pm, "com.google.android.gms"));
        sb.append(" vendingSig=").append(signature(pm, "com.android.vending"));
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
        // 0.2.18: provider lookups for authorities the copy does not have (Xiaomi recursion);
        // logged before TARGET_STARTED so the phase that waits for TARGET_STARTED has it.
        Log.i(TAG, ProviderProbe.run(this));
        Log.i(TAG, sb.toString());
        // 0.2.17: screen on/off receiver (slow on request) for the screentoggle smoke phase
        ScreenProbe.register(this);
        wakeGoogle();
        // 0.2.6 round 2: GoogleApi calls (AppSet, fused location) every 30 s while alive.
        GmsApiProbe.start(this);
        // 0.2.5: downloads / MediaStore / share from inside the copy (only when asked, so the
        // other smoke phases keep their timing).
        // 0.2.10: the marker may hold the download URL (emulator smoke: local server via adb reverse).
        File ioMark = new File(getFilesDir(), "io-once");
        if (getIntent() != null && getIntent().getBooleanExtra("io", false) || ioMark.exists()) {
            String url = getIntent() != null ? getIntent().getStringExtra("iourl") : null;
            if (url == null && ioMark.isFile()) {
                try {
                    url = new String(Files.readAllBytes(ioMark.toPath()), StandardCharsets.UTF_8).trim();
                } catch (Throwable t) {
                    Log.w(TAG, "io marker unreadable", t);
                }
            }
            ioMark.delete();
            IoProbe.start(this, url);
        }
        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        setContentView(tv);
    }

    /**
     * 0.2.4 gms smoke: makes Google Play services and Play Store run inside the copy, the way an
     * app that uses them does (bind their services, read the Gservices provider). The smoke then
     * watches logcat for 30 s: no crash of a copy process and no "does not belong to <uid>"
     * (0.2.3 on Android 17: GMS / Play Store processes in copies crashed at start).
     */
    private void wakeGoogle() {
        StringBuilder sb = new StringBuilder("WAKE");
        sb.append(" gms=").append(bind(new Intent("com.google.android.gms.measurement.START")
                .setPackage("com.google.android.gms")));
        sb.append(" vending=").append(bind(new Intent("com.android.vending.licensing.ILicensingService")
                .setPackage("com.android.vending")));
        try (android.database.Cursor c = getContentResolver().query(
                android.net.Uri.parse("content://com.google.android.gsf.gservices"),
                null, null, new String[]{"android_id"}, null)) {
            sb.append(" gservices=ok:").append(c == null ? "null" : String.valueOf(c.getCount()));
        } catch (Throwable t) {
            sb.append(" gservices=ERR:").append(t.getClass().getSimpleName()).append(":")
                    .append(String.valueOf(t.getMessage()).replace(' ', '_'));
        }
        Log.i(TAG, sb.toString());
    }

    private String bind(Intent intent) {
        try {
            boolean ok = bindService(intent, new android.content.ServiceConnection() {
                @Override
                public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
                    Log.i(TAG, "WAKE_CONNECTED " + name.flattenToShortString());
                }

                @Override
                public void onServiceDisconnected(android.content.ComponentName name) {
                    Log.i(TAG, "WAKE_DISCONNECTED " + name.flattenToShortString());
                }
            }, BIND_AUTO_CREATE);
            return String.valueOf(ok);
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName();
        }
    }

    private int bumpRuns() {
        try {
            File f = new File(getFilesDir(), "mcsmoke-runs.txt");
            int n = 0;
            if (f.isFile()) {
                n = Integer.parseInt(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim());
            }
            n++;
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(String.valueOf(n).getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            return n;
        } catch (Throwable t) {
            Log.w(TAG, "runs counter failed", t);
            return -1;
        }
    }

    /** First 16 hex chars of SHA-256 of the package's first signing certificate. */
    @SuppressWarnings("deprecation")
    private static String signature(PackageManager pm, String pkg) {
        try {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            if (pi.signatures == null || pi.signatures.length == 0 || pi.signatures[0] == null) return "none";
            byte[] d = MessageDigest.getInstance("SHA-256").digest(pi.signatures[0].toByteArray());
            StringBuilder h = new StringBuilder();
            for (int i = 0; i < 8; i++) h.append(String.format("%02x", d[i]));
            return h.toString();
        } catch (PackageManager.NameNotFoundException e) {
            return "missing";
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName();
        }
    }

    private static String version(PackageManager pm, String pkg) {
        try {
            return pm.getPackageInfo(pkg, 0).versionName;
        } catch (Throwable t) {
            return "missing";
        }
    }
}
