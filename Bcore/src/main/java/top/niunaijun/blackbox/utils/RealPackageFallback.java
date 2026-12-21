package top.niunaijun.blackbox.utils;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import java.lang.reflect.Method;

/**
 * 0.2.6: getPackageInfo from a copy for a package no copy carries used to answer
 * NameNotFoundException even for packages every phone of that model has (Play Store in a copy:
 * "Cannot find managing app package ... NameNotFoundException: com.samsung.android.kgclient",
 * phone report 0.2.4). Such a lookup now goes to the phone's real package manager, and the
 * answer is passed on only when it is a SYSTEM app (preinstalled or an update of one): apps the
 * owner installed stay invisible to copies, as before.
 */
public final class RealPackageFallback {
    private static final String TAG = "RealPackageFallback";

    private RealPackageFallback() {
    }

    /** Pure: whether a lookup of [pkg] may be asked of the real package manager. */
    public static boolean mayAskReal(String pkg, String hostPkg, HostIdentity.VirtualPackages virtual) {
        if (pkg == null || !HostIdentity.looksLikePackage(pkg)) return false;
        if (pkg.equals(hostPkg) || pkg.startsWith(hostPkg + ":")) return false;
        // Google packages follow the slot logic of IPackageManagerProxy (copy's own or fake).
        if (pkg.equals("com.google.android.gms") || pkg.equals("com.google.android.gsf")
                || pkg.equals("com.android.vending") || pkg.equals("com.google.android.gsf.login")) {
            return false;
        }
        return !virtual.isVirtual(pkg);
    }

    /** Pure: ApplicationInfo.flags of a system app (FLAG_SYSTEM or FLAG_UPDATED_SYSTEM_APP). */
    public static boolean isSystemApp(int appFlags) {
        return (appFlags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
    }

    /** Real getPackageInfo for [pkg] (args already pointing at the host user); null unless a system app. */
    public static PackageInfo query(Object who, Method method, Object[] args) {
        try {
            Object r = method.invoke(who, args);
            if (r instanceof PackageInfo) {
                PackageInfo pi = (PackageInfo) r;
                if (pi.applicationInfo != null && isSystemApp(pi.applicationInfo.flags)) {
                    return pi;
                }
            }
        } catch (Throwable t) {
            // not on this phone either: NameNotFound for the copy, as before
        }
        return null;
    }
}
