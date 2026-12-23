package com.velora.mcsmoke;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 0.2.17 smoke (phase screentoggle): a run-time receiver of SCREEN_ON / SCREEN_OFF, like the one
 * Google Play services registers (gms.scheduler.DeviceStateReceiver). When the property
 * debug.mcsmoke.slowrcv holds a number of milliseconds (set with adb shell setprop), it blocks
 * the main thread that long on every screen broadcast — a copy that is busy when the screen
 * turns off. Android delivers these broadcasts ordered and waits; a copy that answered late was
 * ended with a background ANR on the 0.2.15 phone. Logs "SCREEN_RCV act=... ordered=... slow=...".
 */
final class ScreenProbe {
    private static boolean sRegistered;

    static synchronized void register(Context context) {
        if (sRegistered) return;
        sRegistered = true;
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                long slow = slowMs();
                Log.i("MCSMOKE", "SCREEN_RCV act=" + intent.getAction() + " ordered=" + isOrderedBroadcast()
                        + " slow=" + slow + " pid=" + Process.myPid());
                if (slow > 0) SystemClock.sleep(slow);
            }
        };
        try {
            context.getApplicationContext().registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            context.getApplicationContext().registerReceiver(r, f);
        }
    }

    private static long slowMs() {
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"getprop", "debug.mcsmoke.slowrcv"});
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String s = br.readLine();
                return s == null || s.trim().isEmpty() ? 0 : Math.min(30_000, Long.parseLong(s.trim()));
            }
        } catch (Throwable t) {
            return 0;
        }
    }
}
