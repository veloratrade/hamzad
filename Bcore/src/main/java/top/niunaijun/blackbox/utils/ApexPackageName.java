package top.niunaijun.blackbox.utils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * PackageInfo.getApexPackageName() for a copy's package whose code lives inside an APEX.
 *
 * Android 17 Google Play images ship Google Play services as an APK-in-APEX
 * (/apex/com.google.android.gmssystem/priv-app/PrebuiltGmsCoreVic@.../PrebuiltGmsCoreVic.apk).
 * The engine built the copy's PackageInfo itself and never set the APEX package name, so
 * GMS 26.11 GmsApplication.attachBaseContext -> chimera module scan (aarm.k) hit
 * checkNotNull(getApexPackageName(), "No apex package name found.") because sourceDir starts
 * with /apex/: the Application failed, the engine fell back to android.app.Application, every
 * GMS provider failed to install, the chimera config was never written and every chimera
 * service answered NullBinder (GMS smoke API 37: deadObject=356..378, gmsApiBad=13/13).
 * The real system knows the name; the copy's PackageInfo now carries it.
 */
public final class ApexPackageName {
    private ApexPackageName() {
    }

    /** Does a PackageInfo with this code path and APEX name need the name filled in? */
    public static boolean needsFill(String sourceDir, String currentApexName) {
        return sourceDir != null && sourceDir.startsWith("/apex/")
                && (currentApexName == null || currentApexName.isEmpty());
    }

    /**
     * Last resort when the system does not tell: the APEX directory name
     * ("/apex/com.google.android.gmssystem/priv-app/..." -> "com.google.android.gmssystem",
     * a versioned "/apex/name@123/..." -> "name").
     */
    public static String fromPath(String sourceDir) {
        if (sourceDir == null || !sourceDir.startsWith("/apex/")) {
            return null;
        }
        String rest = sourceDir.substring("/apex/".length());
        int slash = rest.indexOf('/');
        String dir = slash < 0 ? rest : rest.substring(0, slash);
        int at = dir.indexOf('@');
        if (at >= 0) {
            dir = dir.substring(0, at);
        }
        return dir.isEmpty() ? null : dir;
    }

    /** PackageInfo.getApexPackageName() by reflection (API 34+), null when absent. */
    public static String get(Object packageInfo) {
        if (packageInfo == null) {
            return null;
        }
        try {
            Method m = packageInfo.getClass().getMethod("getApexPackageName");
            Object v = m.invoke(packageInfo);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Fills {@code target}'s APEX package name when its code lives in an APEX and it has none:
     * from the system's own PackageInfo of the package ({@code real}, may be null), else from
     * the APEX directory in the path. Returns the name set, or null when nothing was needed.
     */
    public static String fill(Object target, String sourceDir, Object real) {
        if (target == null || !needsFill(sourceDir, get(target))) {
            return null;
        }
        String name = get(real);
        if (name == null || name.isEmpty()) {
            name = fromPath(sourceDir);
        }
        return name != null && set(target, name) ? name : null;
    }

    /** Sets the hidden PackageInfo APEX package name; false when this platform has none. */
    public static boolean set(Object packageInfo, String apexName) {
        if (packageInfo == null || apexName == null) {
            return false;
        }
        try {
            Method m = packageInfo.getClass().getMethod("setApexPackageName", String.class);
            m.invoke(packageInfo, apexName);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Field f = packageInfo.getClass().getDeclaredField("mApexPackageName");
            f.setAccessible(true);
            f.set(packageInfo, apexName);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
