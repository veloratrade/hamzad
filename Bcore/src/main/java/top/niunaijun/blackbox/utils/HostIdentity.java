package top.niunaijun.blackbox.utils;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The one place that decides which identity a copy reports to the REAL Android system
 * (system services and providers of real apps) — 0.2.4, "Package com.android.vending does not
 * belong to 10490".
 *
 * Every process of every copy runs as the host's Linux uid. The system checks, for each call
 * that names a caller (an AttributionSource, a callingPackage string, an attribution tag), that
 * the package belongs to the calling uid. A copy's own package name (com.android.vending,
 * com.google.android.gms, the cloned app) does not belong to the host uid, so the system throws
 * SecurityException. 0.2.3 and older sent exactly that: AttributionSourceUtils put the copy's
 * package with the host uid, ContentProviderStub replaced every String argument with the copy's
 * package, and IConnectivityManager calls (listenForNetwork, requestNetwork, ...) went out with
 * the copy's callingPackageName untouched.
 *
 * Rule: anything that leaves a copy towards the real system names the HOST package with the HOST
 * uid, and no attribution tag (the copy's tags are not declared by the host's manifest, and an
 * undeclared tag is itself a SecurityException for targetSdk 31+).
 *
 * The reflective part works on any layout of AttributionSource: API 31-36 keep the values in an
 * AttributionSourceState field (mAttributionSourceState); newer releases may rename or move it,
 * so the state is found by its type, not its field name, with direct fields as a fallback.
 * The pure methods (taking host package / uid / sdk / predicate) are unit-tested on the JVM.
 */
public final class HostIdentity {
    private static final String TAG = "HostIdentity";
    private static final int MAX_DEPTH = 8;

    private static final String[] PKG_FIELDS = {"packageName", "mPackageName"};
    private static final String[] UID_FIELDS = {"uid", "mUid"};
    private static final String[] TAG_FIELDS = {"attributionTag", "mAttributionTag"};
    private static final String[] NEXT_FIELDS = {"next", "mNext"};

    /** Google packages a copy can carry in its slot; always virtual when they come from a copy. */
    private static final Set<String> GOOGLE = Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList("com.google.android.gms", "com.google.android.gsf",
                    "com.android.vending", "com.google.android.gsf.login")));

    private static final Map<String, Boolean> sVirtualCache = new ConcurrentHashMap<>();

    private HostIdentity() {
    }

    /** Whether [pkg] is a package name of a copy (not the host). */
    public interface VirtualPackages {
        boolean isVirtual(String pkg);
    }

    // ---------------------------------------------------------------- pure core (unit-tested)

    /** True for android.content.AttributionSource / AttributionSourceState (by class name). */
    public static boolean isAttributionObject(Object o) {
        if (o == null) return false;
        String n = o.getClass().getSimpleName();
        return "AttributionSource".equals(n) || "AttributionSourceState".equals(n);
    }

    /**
     * Rewrites one AttributionSource or AttributionSourceState, including its whole "next" chain,
     * to [hostPkg] / [hostUid] with no attribution tag. Returns how many states were changed.
     */
    public static int rewriteAttribution(Object source, String hostPkg, int hostUid) {
        return rewrite(source, hostPkg, hostUid, 0, new IdentityHashMap<>());
    }

    private static int rewrite(Object o, String hostPkg, int hostUid, int depth, Map<Object, Boolean> seen) {
        if (o == null || depth > MAX_DEPTH || seen.put(o, Boolean.TRUE) != null) return 0;
        if (o.getClass().isArray()) {
            int n = 0;
            for (int i = 0; i < Array.getLength(o); i++) n += rewrite(Array.get(o, i), hostPkg, hostUid, depth + 1, seen);
            return n;
        }
        String simple = o.getClass().getSimpleName();
        int changed = 0;
        if ("AttributionSourceState".equals(simple)) {
            changed += setIdentity(o, hostPkg, hostUid) ? 1 : 0;
            Object next = getField(o, NEXT_FIELDS);
            changed += rewrite(next, hostPkg, hostUid, depth + 1, seen);
            return changed;
        }
        // AttributionSource (any version): every field holding a state (or a state array, or a
        // nested AttributionSource) is rewritten, found by type.
        boolean foundState = false;
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Class<?> t = f.getType();
                Class<?> e = t.isArray() ? t.getComponentType() : t;
                String en = e.getSimpleName();
                if (!"AttributionSourceState".equals(en) && !"AttributionSource".equals(en)) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v != null) {
                        foundState |= "AttributionSourceState".equals(en);
                        changed += rewrite(v, hostPkg, hostUid, depth + 1, seen);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Layouts without a state object keep the values in the AttributionSource itself.
        if (!foundState && setIdentity(o, hostPkg, hostUid)) changed++;
        return changed;
    }

    /** Sets package / uid / tag on one object; true when a package or uid field existed. */
    private static boolean setIdentity(Object o, String hostPkg, int hostUid) {
        boolean pkg = setField(o, PKG_FIELDS, hostPkg);
        boolean uid = setField(o, UID_FIELDS, hostUid);
        setField(o, TAG_FIELDS, null);
        return pkg || uid;
    }

    /**
     * Calls whose String arguments name the caller (IConnectivityManager: ...,
     * String callingPackageName, String callingAttributionTag). Each String that is a copy's
     * package becomes [hostPkg]; a String parameter right after it is its attribution tag and
     * becomes null. Other strings are left alone. Returns how many packages were replaced.
     */
    public static int rewriteCallingPackages(Class<?>[] types, Object[] args, String hostPkg,
                                             VirtualPackages virtualPackages) {
        if (args == null || hostPkg == null) return 0;
        int n = 0;
        for (int i = 0; i < args.length; i++) {
            if (!(args[i] instanceof String)) continue;
            String s = (String) args[i];
            if (s.equals(hostPkg) || !looksLikePackage(s) || !virtualPackages.isVirtual(s)) continue;
            args[i] = hostPkg;
            n++;
            int t = i + 1;
            if (t < args.length && (args[t] == null || args[t] instanceof String)
                    && (types == null || (t < types.length && types[t] == String.class))) {
                Object tag = args[t];
                if (tag == null || !(looksLikePackage((String) tag) && virtualPackages.isVirtual((String) tag))) {
                    args[t] = null;
                    i = t;
                }
            }
        }
        return n;
    }

    /**
     * IContentProvider before Android 12 names the caller with plain strings:
     * API 29: (String callingPkg, ...); API 30: (String callingPkg, String featureId, ...).
     * From API 31 the caller is an AttributionSource and every String is payload (authority,
     * method, arg, mode), which must never be touched. Returns whether anything changed.
     */
    public static boolean rewriteLegacyProviderCaller(Class<?>[] types, Object[] args, int sdk, String hostPkg) {
        if (sdk >= 31 || args == null || args.length == 0 || types == null || types.length == 0) return false;
        if (types[0] != String.class) return false;
        args[0] = hostPkg;
        if (sdk == 30 && args.length > 1 && types.length > 1 && types[1] == String.class) {
            args[1] = null;
        }
        return true;
    }

    static boolean looksLikePackage(String s) {
        if (s == null || s.length() < 3 || s.length() > 255 || s.indexOf('.') <= 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '_')) return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- runtime (host values)

    public static String hostPkg() {
        return top.niunaijun.blackbox.BlackBoxCore.getHostPkg();
    }

    public static int hostUid() {
        return top.niunaijun.blackbox.BlackBoxCore.getHostUid();
    }

    /** The copy's own package, a Google package from the slot, or any package installed in the engine. */
    public static final VirtualPackages RUNTIME = pkg -> {
        if (pkg == null) return false;
        String host = hostPkg();
        if (pkg.equals(host)) return false;
        try {
            if (pkg.equals(top.niunaijun.blackbox.app.BActivityThread.getAppPackageName())) return true;
        } catch (Throwable ignored) {
        }
        if (GOOGLE.contains(pkg)) return true;
        Boolean cached = sVirtualCache.get(pkg);
        if (cached != null) return cached;
        boolean installed = false;
        try {
            installed = top.niunaijun.blackbox.BlackBoxCore.get().isInstalled(pkg,
                    top.niunaijun.blackbox.app.BActivityThread.getUserId());
        } catch (Throwable ignored) {
        }
        if (installed) sVirtualCache.put(pkg, Boolean.TRUE);
        return installed;
    };

    /**
     * Every AttributionSource in [args] (directly, in arrays, or in a Bundle) gets the host
     * identity. Cheap when there is none. Never throws.
     */
    public static void sanitizeAttributionArgs(Object[] args) {
        sanitizeAttributionArgs(args, -1);
    }

    /**
     * 0.2.6: the uid a call to ANOTHER copy's provider must carry. That provider runs in an
     * engine stub process (host Linux uid) whose Binder.getCallingUid() hook (NativeCore) reports
     * its process's callingBUid for every host-uid caller when that is an app uid; the
     * AttributionSource read from the parcel is checked against exactly that value. Pure.
     */
    public static int copyProviderSourceUid(int targetCallingBUid, int hostUid) {
        if (targetCallingBUid > 0 && targetCallingBUid < android.os.Process.LAST_APPLICATION_UID) {
            return targetCallingBUid;
        }
        return hostUid;
    }

    /** Same as {@link #sanitizeAttributionArgs(Object[])}, with [uidOverride] (> 0) as the uid. */
    public static void sanitizeAttributionArgs(Object[] args, int uidOverride) {
        if (args == null) return;
        String host = null;
        int uid = 0;
        for (Object a : args) {
            if (a == null) continue;
            try {
                if (isAttributionObject(a) || (a instanceof Object[] && containsAttribution((Object[]) a))) {
                    if (host == null) { host = hostPkg(); uid = uidOverride > 0 ? uidOverride : hostUid(); }
                    rewriteAttribution(a, host, uid);
                } else if (a instanceof android.os.Bundle) {
                    android.os.Bundle b = (android.os.Bundle) a;
                    for (String k : b.keySet()) {
                        Object v = b.get(k);
                        if (isAttributionObject(v)) {
                            if (host == null) { host = hostPkg(); uid = uidOverride > 0 ? uidOverride : hostUid(); }
                            rewriteAttribution(v, host, uid);
                        }
                    }
                }
            } catch (Throwable t) {
                Slog.w(TAG, "attribution rewrite failed: " + t);
            }
        }
    }

    private static boolean containsAttribution(Object[] a) {
        for (Object o : a) if (isAttributionObject(o)) return true;
        return false;
    }

    /**
     * 0.2.5: system calls about "my own uid" from a copy. Inside a copy Process.myUid() is the
     * copy's virtual uid, so ConnectivityManager.getNetworkInfo -> getNetworkInfoForUid(virtual)
     * and ActivityManager.getUidImportance -> getUidProcessState(virtual) asked about ANOTHER uid,
     * which needs NETWORK_STACK / PACKAGE_USAGE_STATS: SecurityException (Cronet in Play Store,
     * downloads in copies) and the null-unboxing crash loop in Google Play services (phone
     * reports 0.2.4). For these methods an int argument equal to the copy's virtual uid is
     * replaced by the host uid, which is what the real system sees as the caller anyway.
     */
    public static final Set<String> UID_SELF_METHODS = Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "getNetworkInfoForUid", "getActiveNetworkForUid", "getActiveNetworkInfoForUid",
                    "isUidNetworkingBlocked", "isUidRestrictedOnMeteredNetworks", "getUidProcessState",
                    "getUidProcessCapabilities", "getRestrictBackgroundStatusByCaller",
                    "getUidPolicy", "isUidForeground", "getMultipathPreference")));

    /** Returns how many arguments were changed. Pure: [virtualUids] are the copy's uids. */
    public static int rewriteSelfUidArgs(String methodName, Object[] args, int[] virtualUids, int hostUid) {
        if (args == null || methodName == null || !UID_SELF_METHODS.contains(methodName)) return 0;
        int n = 0;
        for (int i = 0; i < args.length; i++) {
            if (!(args[i] instanceof Integer)) continue;
            int v = (Integer) args[i];
            if (v == hostUid || v < android.os.Process.FIRST_APPLICATION_UID) continue;
            for (int vu : virtualUids) {
                if (vu > 0 && vu != hostUid && v == vu) {
                    args[i] = hostUid;
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    public static void sanitizeSelfUidArgs(Method method, Object[] args) {
        if (args == null || method == null || !UID_SELF_METHODS.contains(method.getName())) return;
        try {
            int host = hostUid();
            int buid = -1, appId = -1;
            try {
                top.niunaijun.blackbox.entity.AppConfig c = top.niunaijun.blackbox.BlackBoxCore.getAppConfig();
                if (c != null) buid = c.buid;
            } catch (Throwable ignored) {
            }
            try {
                appId = top.niunaijun.blackbox.app.BActivityThread.getBAppId();
            } catch (Throwable ignored) {
            }
            int fake = -1;
            try {
                fake = android.system.Os.getuid(); // hooked inside a copy: the copy's virtual uid
            } catch (Throwable ignored) {
            }
            rewriteSelfUidArgs(method.getName(), args, new int[]{buid, appId, fake}, host);
            rewriteCallingPackages(method.getParameterTypes(), args, hostPkg(), RUNTIME);
        } catch (Throwable t) {
            Slog.w(TAG, "uid rewrite failed: " + t);
        }
    }

    /** A call to a content provider (real or another copy's): host identity for the caller. */
    public static void sanitizeProviderCall(Method method, Object[] args) {
        if (args == null) return;
        try {
            rewriteLegacyProviderCaller(method.getParameterTypes(), args,
                    android.os.Build.VERSION.SDK_INT, hostPkg());
        } catch (Throwable t) {
            Slog.w(TAG, "provider caller rewrite failed: " + t);
        }
        sanitizeAttributionArgs(args);
        try {
            for (Object a : args) {
                if (a instanceof android.content.ContentValues) {
                    rewritePackageValues((android.content.ContentValues) a, hostPkg(), RUNTIME);
                } else if (a instanceof android.content.ContentValues[]) {
                    for (android.content.ContentValues v : (android.content.ContentValues[]) a) {
                        rewritePackageValues(v, hostPkg(), RUNTIME);
                    }
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "content values rewrite failed: " + t);
        }
    }

    /**
     * 0.2.5: columns in which a provider of the phone expects the CALLER's package:
     * DownloadManager's "notificationpackage" (checked against the calling uid, decides the
     * app-private destination folder) and MediaStore's "owner_package_name". A copy's package
     * there is replaced by the host's. Returns how many values changed.
     */
    public static final String[] PACKAGE_COLUMNS = {"notificationpackage", "owner_package_name"};

    public static int rewritePackageValues(android.content.ContentValues v, String hostPkg, VirtualPackages virtual) {
        if (v == null) return 0;
        int n = 0;
        for (String col : PACKAGE_COLUMNS) {
            if (!v.containsKey(col)) continue;
            Object o = v.get(col);
            if (o instanceof String && !o.equals(hostPkg) && virtual.isVirtual((String) o)) {
                v.put(col, hostPkg);
                n++;
            }
        }
        return n;
    }

    /** A call to a system service that names its caller with String arguments. */
    public static void sanitizeCallingPackageCall(Method method, Object[] args) {
        if (args == null) return;
        try {
            rewriteCallingPackages(method.getParameterTypes(), args, hostPkg(), RUNTIME);
        } catch (Throwable t) {
            Slog.w(TAG, "calling package rewrite failed: " + t);
        }
        sanitizeAttributionArgs(args);
    }

    // ---------------------------------------------------------------- reflection helpers

    private static Field findField(Class<?> c, String name) {
        for (; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object getField(Object o, String[] names) {
        for (String n : names) {
            Field f = findField(o.getClass(), n);
            if (f != null) {
                try {
                    return f.get(o);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static boolean setField(Object o, String[] names, Object value) {
        for (String n : names) {
            Field f = findField(o.getClass(), n);
            if (f == null || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            try {
                Class<?> t = f.getType();
                if (t == int.class) {
                    if (!(value instanceof Integer)) continue;
                    f.setInt(o, (Integer) value);
                } else if (t == String.class) {
                    if (value != null && !(value instanceof String)) continue;
                    f.set(o, value);
                } else {
                    continue;
                }
                return true;
            } catch (Throwable ignored) {
                // final field on a newer release: try the next name
            }
        }
        return false;
    }
}
