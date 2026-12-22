package top.niunaijun.blackbox.utils;

import android.content.Intent;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 0.2.6: copies do not bind the phone's AdServices (see IActivityManagerProxy.BindServiceCommon). */
public final class AdServicesGate {
    private static final String TAG = "AdServicesGate";
    private static final Set<String> sLogged = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private AdServicesGate() {
    }

    /** Pure: an AdServices service bind (by action or by the AdServices APK package). */
    public static boolean isAdServicesIntent(String action, String pkg) {
        if (action != null && action.startsWith("android.adservices.")) return true;
        return "com.google.android.adservices.api".equals(pkg) || "com.android.adservices.api".equals(pkg)
                || "com.google.android.ext.adservices.api".equals(pkg) || "com.android.ext.adservices.api".equals(pkg);
    }

    static void logRefusalOnce(String copyPkg, String what) {
        if (sLogged.add(copyPkg + "|" + what)) {
            Slog.w(TAG, "copy " + copyPkg + ": AdServices not available in copies (" + what + ")");
        }
    }

    public static void logRefusal(String copyPkg, Intent intent) {
        try {
            logRefusalOnce(copyPkg, String.valueOf(intent.getAction() != null ? intent.getAction() : intent.getComponent()));
        } catch (Throwable ignored) {
        }
    }
}
