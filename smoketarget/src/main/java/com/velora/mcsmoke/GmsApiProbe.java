package com.velora.mcsmoke;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.android.gms.appset.AppSet;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Task;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 0.2.6 round 2 smoke: the copy CALLS Google Play services APIs the way real apps do (Hark on the
 * owner's phone: "GoogleApiManager: SecurityException: Unknown calling package name"), not just
 * binds GMS services. Each call goes through GoogleApiManager -> the GMS service broker in the
 * copy, which checks the calling package against the calling uid:
 *   appset : AppSet.getClient().getAppSetIdInfo()          (no permission needed)
 *   loc    : FusedLocationProviderClient.getLocationAvailability() (GoogleLocationManagerService)
 *   last   : FusedLocationProviderClient.getLastLocation()
 *   modules: GoogleApiAvailability.checkApiAvailability(location client)
 * A round every 30 s for as long as the process lives (max 40 rounds), one log line per round:
 * "GMSAPI round=N appset=... loc=... last=... modules=..." with OK:<detail>, ERR:<status>:<msg>
 * or TIMEOUT. The smoke compares the copy's outcomes with the same probe run natively.
 */
final class GmsApiProbe {
    private static final String TAG = "MCSMOKE";
    private static final long PERIOD_MS = 30_000L;
    private static final long TIMEOUT_MS = 25_000L;
    private static final int MAX_ROUNDS = 40;
    private static boolean sStarted;

    private GmsApiProbe() {
    }

    static synchronized void start(Context context) {
        if (sStarted) return;
        sStarted = true;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final Handler h = new Handler(Looper.getMainLooper());
        final AtomicInteger round = new AtomicInteger();
        h.post(new Runnable() {
            @Override
            public void run() {
                int n = round.incrementAndGet();
                try {
                    runRound(app, h, n);
                } catch (Throwable t) {
                    Log.i(TAG, "GMSAPI round=" + n + " ERR_SETUP:" + t.getClass().getSimpleName() + ":" + clean(t.getMessage()));
                }
                if (n < MAX_ROUNDS) h.postDelayed(this, PERIOD_MS);
            }
        });
    }

    private static void runRound(Context ctx, Handler h, int n) {
        final String[] r = new String[4];
        final String[] names = {"appset", "loc", "last", "modules"};
        final AtomicInteger left = new AtomicInteger(r.length);
        final boolean[] logged = {false};
        final Runnable emit = () -> {
            if (logged[0]) return;
            logged[0] = true;
            StringBuilder sb = new StringBuilder("GMSAPI round=").append(n);
            for (int i = 0; i < r.length; i++) {
                sb.append(' ').append(names[i]).append('=').append(r[i] == null ? "TIMEOUT" : r[i]);
            }
            Log.i(TAG, sb.toString());
        };
        Task<?>[] tasks = new Task<?>[4];
        try {
            tasks[0] = AppSet.getClient(ctx).getAppSetIdInfo();
        } catch (Throwable t) {
            r[0] = "ERR_CALL:" + t.getClass().getSimpleName() + ":" + clean(t.getMessage());
        }
        try {
            tasks[1] = LocationServices.getFusedLocationProviderClient(ctx).getLocationAvailability();
        } catch (Throwable t) {
            r[1] = "ERR_CALL:" + t.getClass().getSimpleName() + ":" + clean(t.getMessage());
        }
        try {
            tasks[2] = LocationServices.getFusedLocationProviderClient(ctx).getLastLocation();
        } catch (Throwable t) {
            r[2] = "ERR_CALL:" + t.getClass().getSimpleName() + ":" + clean(t.getMessage());
        }
        try {
            tasks[3] = GoogleApiAvailability.getInstance().checkApiAvailability(LocationServices.getFusedLocationProviderClient(ctx));
        } catch (Throwable t) {
            r[3] = "ERR_CALL:" + t.getClass().getSimpleName() + ":" + clean(t.getMessage());
        }
        for (int i = 0; i < tasks.length; i++) {
            final int k = i;
            if (tasks[i] == null) {
                if (left.decrementAndGet() == 0) emit.run();
                continue;
            }
            tasks[i].addOnCompleteListener(t -> {
                if (t.isSuccessful()) {
                    Object v = t.getResult();
                    r[k] = "OK:" + describe(v);
                } else {
                    Exception e = t.getException();
                    if (e instanceof ApiException) {
                        r[k] = "ERR:" + ((ApiException) e).getStatusCode() + ":" + clean(e.getMessage());
                    } else if (t.isCanceled()) {
                        r[k] = "ERR:CANCELED";
                    } else {
                        r[k] = "ERR:" + (e == null ? "?" : e.getClass().getSimpleName() + ":" + clean(e.getMessage()));
                    }
                }
                if (left.decrementAndGet() == 0) emit.run();
            });
        }
        h.postDelayed(emit, TIMEOUT_MS);
    }

    private static String describe(Object v) {
        if (v == null) return "null";
        String s = v.getClass().getSimpleName();
        if (s.contains("AppSetIdInfo")) return "id";
        if (s.contains("LocationAvailability")) return "avail";
        if (s.contains("ModuleAvailabilityResponse")) return "modules";
        return s.isEmpty() ? "obj" : s;
    }

    private static String clean(String s) {
        if (s == null) return "";
        s = s.replace(' ', '_').replace('\n', '_');
        return s.length() > 120 ? s.substring(0, 120) : s;
    }
}
