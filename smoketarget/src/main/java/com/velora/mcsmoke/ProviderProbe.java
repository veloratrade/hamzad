package com.velora.mcsmoke;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Process;

/**
 * 0.2.18 smoke (phase provider): content-provider lookups from inside the copy for authorities
 * the copy itself does not have. On a Xiaomi phone 0.2.17's engine answered such a lookup by
 * calling its own hooked lookup again, without end (StackOverflowError, the copy never opened).
 * Logs "PROVRES none=... settings=... media=... gsf=..." (package of the provider,
 * null, or ERR:<exception>).
 */
final class ProviderProbe {
    static final String NONE = "com.velora.mcsmoke.no.such.authority";

    static String run(Context context) {
        PackageManager pm = context.getPackageManager();
        StringBuilder sb = new StringBuilder("PROVRES");
        sb.append(" none=").append(resolve(pm, NONE));
        sb.append(" settings=").append(resolve(pm, "settings"));
        sb.append(" media=").append(resolve(pm, "media"));
        sb.append(" gsf=").append(resolve(pm, "com.google.android.gsf.gservices"));
        sb.append(" pid=").append(Process.myPid());
        return sb.toString();
    }

    private static String resolve(PackageManager pm, String authority) {
        try {
            ProviderInfo pi = pm.resolveContentProvider(authority, 0);
            return pi == null ? "null" : pi.packageName;
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName();
        }
    }
}
