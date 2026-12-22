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
     * 0.2.6: the uid a call to ANOTHER copy's provider must carry: the uid that provider's
     * process reports from its hooked Binder.getCallingUid() for us, which the AttributionSource
     * read from the parcel is checked against ("Calling uid: X doesn't match source uid: Y").
     * Since 0.2.6 round 2 that is the caller's own virtual uid ([callerUid], resolved per call by
     * pid in the provider's process, see resolveHostCaller). Pure.
     */
    public static int copyProviderSourceUid(int callerUid, int hostUid) {
        if (callerUid > 0 && callerUid < android.os.Process.LAST_APPLICATION_UID) {
            return callerUid;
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

    /**
     * 0.2.10: String arguments equal to the copy's own package ([ownPkg]) become [hostPkg]; every
     * other argument (another app's package, a tag, a payload) is left alone. For services whose
     * calls mix the caller's package with other packages (ISliceManager.grantSlicePermission(pkg,
     * toPkg, uri)), where {@link #rewriteCallingPackages} would also clear the next String.
     * Pure; returns how many changed.
     */
    public static int ownPackageToHost(Object[] args, String ownPkg, String hostPkg) {
        if (args == null || ownPkg == null || ownPkg.isEmpty() || hostPkg == null || ownPkg.equals(hostPkg)) return 0;
        int n = 0;
        for (int i = 0; i < args.length; i++) {
            if (ownPkg.equals(args[i])) {
                args[i] = hostPkg;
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

    // ---------------------------------------------------------------- 0.2.6 round 2: callers

    /** appId of the copy process with that Linux pid, or -1 (not a copy process / unknown). */
    public interface PidAppIds {
        int appIdOf(int pid);
    }

    /** A virtual app uid as the engine hands them out (BPackageManagerService appIds). */
    public static boolean isAppUid(int uid) {
        return uid >= android.os.Process.FIRST_APPLICATION_UID && uid <= android.os.Process.LAST_APPLICATION_UID;
    }

    /**
     * 0.2.6 round 2 (phone log 0.2.5, "GoogleApiManager: SecurityException: Unknown calling
     * package name 'com.hark.android'"): which virtual uid an incoming binder call of the HOST
     * Linux uid comes from. Every copy process runs as the host uid, so the real
     * Binder.getCallingUid() cannot tell copies apart; until 0.2.6 NativeCore answered with the
     * receiving process's callingBUid (the uid that caused THIS process to start), the same
     * value for every caller. Google Play services in a copy then compared the calling package
     * of a GoogleApi request (the cloned app) with getPackagesForUid(that uid) (= GMS itself, or
     * whoever started GMS) and refused it. The caller is now identified per call by its Linux
     * pid, which the engine maps to its process record.
     *
     * Pure. Returns the caller's virtual uid, or -1 when unknown (the caller then keeps the old
     * per-process answer).
     */
    public static int resolveHostCaller(int callingPid, int myPid, int ownAppId, PidAppIds lookup) {
        if (callingPid > 0 && callingPid == myPid) {
            // no incoming transaction (or a call within this process): the copy itself
            return isAppUid(ownAppId) ? ownAppId : -1;
        }
        if (callingPid <= 0 || lookup == null) return -1; // oneway call: the kernel gives no pid
        int a;
        try {
            a = lookup.appIdOf(callingPid);
        } catch (Throwable t) {
            return -1;
        }
        return isAppUid(a) ? a : -1;
    }

    /** pid -> appId answers of the engine, kept briefly (a pid never changes app while alive). */
    static final class PidCache {
        static final long HIT_TTL_MS = 60_000L;
        static final long MISS_TTL_MS = 1_000L;
        private final Map<Integer, long[]> map = new ConcurrentHashMap<>();

        int get(int pid, long now, PidAppIds source) {
            long[] e = map.get(pid);
            if (e != null && e[1] > now) return (int) e[0];
            int a = -1;
            try {
                a = source.appIdOf(pid);
            } catch (Throwable ignored) {
            }
            if (map.size() > 512) map.clear();
            map.put(pid, new long[]{a, now + (isAppUid(a) ? HIT_TTL_MS : MISS_TTL_MS)});
            return a;
        }
    }

    private static final PidCache sPidCache = new PidCache();
    private static final ThreadLocal<Boolean> sResolving = new ThreadLocal<>();

    /** Engine lookup (BActivityManagerService.getAppIdForPid), cached, never re-entered. */
    public static final PidAppIds ENGINE_PIDS = pid -> {
        if (Boolean.TRUE.equals(sResolving.get())) return -1;
        sResolving.set(Boolean.TRUE);
        try {
            return sPidCache.get(pid, android.os.SystemClock.uptimeMillis(),
                    p -> top.niunaijun.blackbox.BlackBoxCore.getBActivityManager().getAppIdForPid(p));
        } finally {
            sResolving.set(null);
        }
    };

    /**
     * Runtime side of {@link #resolveHostCaller}: the caller of the current binder call when its
     * real uid is the host uid, inside a copy process; -1 outside a copy or when unknown.
     */
    public static int currentHostCaller() {
        if (Boolean.TRUE.equals(sResolving.get())) return -1;
        top.niunaijun.blackbox.entity.AppConfig c;
        try {
            c = top.niunaijun.blackbox.app.BActivityThread.getAppConfig();
        } catch (Throwable t) {
            return -1;
        }
        if (c == null) return -1;
        int pid = android.os.Binder.getCallingPid();
        int me = android.os.Process.myPid();
        int r = resolveHostCaller(pid, me, top.niunaijun.blackbox.core.system.user.BUserHandle.getAppId(c.buid), ENGINE_PIDS);
        if (r < 0 && pid > 0 && pid != me && sMissLogged.size() < 64 && sMissLogged.add(pid)) {
            // once per pid: a host-uid caller the engine does not know (host main / engine
            // process, or a copy process not registered yet); the old per-process answer is used
            Slog.w(TAG, "MultiCloneCaller MISS pid=" + pid + " in " + c.processName
                    + " -> callingBUid " + c.callingBUid);
        }
        return r;
    }

    private static final Set<Integer> sMissLogged = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());

    // ---------------------------------------------------------------- 0.2.6 round 2: AppOps

    /**
     * 0.2.6 round 2 (phone log 0.2.5, FATAL NullPointerException "SyncNotedAppOp.getOpMode() on
     * a null object reference"): IAppOpsService.noteOperation / noteProxyOperation /
     * startOperation / startProxyOperation return a SyncNotedAppOp (API 30+), not an int. The
     * AppOps proxy answered every check/note/start with the Integer MODE_ALLOWED; since 0.2.5
     * SafeReturn turns a wrong-typed value into the type's default, i.e. null, and
     * AppOpsManager.noteOpNoThrow dereferenced it. The allowed answer is now built for the
     * method's real return type. Pure (the SyncNotedAppOp class is whatever the method declares).
     */
    public static Object appOpsAllowed(Class<?> returnType, Object[] args) {
        if (returnType == null || returnType == void.class || returnType == Void.class) return null;
        if (returnType == int.class || returnType == Integer.class) return android.app.AppOpsManager.MODE_ALLOWED;
        if (returnType == boolean.class || returnType == Boolean.class) return Boolean.TRUE;
        if ("SyncNotedAppOp".equals(returnType.getSimpleName())) {
            return newSyncNotedAppOp(returnType, firstInt(args), firstPackageString(args));
        }
        return SafeReturn.defaultOf(returnType);
    }

    private static int firstInt(Object[] args) {
        if (args != null) for (Object a : args) if (a instanceof Integer) return (Integer) a;
        return 0;
    }

    /** The first package-like String argument (the package name of note/start calls). */
    private static String firstPackageString(Object[] args) {
        if (args == null) return null;
        String first = null;
        for (Object a : args) {
            if (a instanceof String) {
                if (looksLikePackage((String) a)) return (String) a;
                if (first == null) first = (String) a;
            }
        }
        return first;
    }

    /** SyncNotedAppOp(MODE_ALLOWED, op, null, pkg) on any of its known constructor shapes. */
    static Object newSyncNotedAppOp(Class<?> type, int op, String pkg) {
        Object o = null;
        java.lang.reflect.Constructor<?>[] ctors = type.getDeclaredConstructors();
        // most specific first: (int mode, int op, String tag, String pkg), then (int, int, ...)
        java.util.Arrays.sort(ctors, (a, b) -> b.getParameterTypes().length - a.getParameterTypes().length);
        for (java.lang.reflect.Constructor<?> c : ctors) {
            Class<?>[] p = c.getParameterTypes();
            Object[] v = new Object[p.length];
            int ints = 0, strings = 0;
            boolean ok = true;
            for (int i = 0; i < p.length; i++) {
                if (p[i] == int.class) {
                    // (mode, op): mode first when two ints, else just the op
                    v[i] = (ints == 0 && countInts(p) >= 2) ? android.app.AppOpsManager.MODE_ALLOWED : op;
                    ints++;
                } else if (p[i] == String.class) {
                    v[i] = (strings == 0 && countStrings(p) >= 2) ? null : pkg;
                    strings++;
                } else if (!p[i].isPrimitive()) {
                    v[i] = null;
                } else {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            try {
                c.setAccessible(true);
                o = c.newInstance(v);
                break;
            } catch (Throwable ignored) {
            }
        }
        if (o == null) return null;
        // whatever the constructor did with the mode (the public (op, tag) one sets MODE_IGNORED)
        for (Class<?> k = o.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField("mOpMode");
                f.setAccessible(true);
                f.setInt(o, android.app.AppOpsManager.MODE_ALLOWED);
                break;
            } catch (Throwable ignored) {
            }
        }
        return o;
    }

    private static int countInts(Class<?>[] p) {
        int n = 0;
        for (Class<?> c : p) if (c == int.class) n++;
        return n;
    }

    private static int countStrings(Class<?>[] p) {
        int n = 0;
        for (Class<?> c : p) if (c == String.class) n++;
        return n;
    }

    // ---------------------------------------------------------------- 0.2.6 round 2: AM answers

    /**
     * 0.2.6 round 2 (phone log 0.2.5: getUidProcessState and getCurrentUserId still threw
     * SecurityException). Both need PACKAGE_USAGE_STATS / INTERACT_ACROSS_USERS, which Google
     * Play services has on a phone but the host does not, so the real system refuses them for
     * every copy whatever uid is passed. They are answered locally for a copy:
     * getCurrentUserId = the host's Android user; getUidProcessState(uid) = the state of the
     * host-uid processes that run that virtual uid (from the importance the real system reports
     * for our own processes, which needs no permission). Pure mapping, inverse of
     * ActivityManager.RunningAppProcessInfo.procStateToImportance.
     */
    public static int procStateForImportance(int importance) {
        if (importance <= 100) return 2;   // FOREGROUND -> PROCESS_STATE_TOP
        if (importance <= 125) return 4;   // FOREGROUND_SERVICE
        if (importance <= 200) return 6;   // VISIBLE -> IMPORTANT_FOREGROUND
        if (importance <= 230) return 7;   // PERCEPTIBLE -> IMPORTANT_BACKGROUND
        if (importance <= 300) return 10;  // SERVICE
        if (importance <= 325) return 12;  // TOP_SLEEPING
        if (importance <= 350) return 13;  // CANT_SAVE_STATE -> HEAVY_WEIGHT
        if (importance < 1000) return 16;  // CACHED -> CACHED_ACTIVITY
        return 20;                         // GONE -> NONEXISTENT
    }

    public static final int PROCESS_STATE_NONEXISTENT = 20;

    /**
     * Pure: process state of virtual uid [uid] from our processes' (pid, importance) pairs.
     * [uid] equal to the host uid means "the calling copy itself" (0.2.5 rewrote self-uid args).
     */
    public static int uidProcessState(int uid, int hostUid, int ownAppId, int myPid,
                                      int[] pids, int[] importances, PidAppIds lookup) {
        int target = (uid == hostUid) ? ownAppId : uid;
        int best = Integer.MAX_VALUE;
        for (int i = 0; pids != null && i < pids.length; i++) {
            int a = pids[i] == myPid ? ownAppId : (lookup == null ? -1 : lookup.appIdOf(pids[i]));
            if (a == target && importances[i] < best) best = importances[i];
        }
        return best == Integer.MAX_VALUE ? PROCESS_STATE_NONEXISTENT : procStateForImportance(best);
    }

    /** Pure: whether getUidProcessState(uid) is about a copy's uid (or the host's), so answered locally. */
    public static boolean isOwnSideUid(int uid, int hostUid, VirtualUids virtualUids) {
        return uid == hostUid || (isAppUid(uid) && virtualUids != null && virtualUids.isVirtualUid(uid));
    }

    public interface VirtualUids {
        boolean isVirtualUid(int uid);
    }

    /** A uid that has packages in this copy's engine user. */
    public static final VirtualUids RUNTIME_UIDS = uid -> {
        try {
            if (uid == top.niunaijun.blackbox.app.BActivityThread.getBAppId()) return true;
            String[] p = top.niunaijun.blackbox.BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            return p != null && p.length > 0;
        } catch (Throwable t) {
            return false;
        }
    };

    // ---------------------------------------------------------------- 0.2.6 round 2: installer

    /** installerAnswer: "return an empty ParceledListSlice". */
    public static final Object INSTALLER_EMPTY_LIST = new Object();

    /**
     * IPackageInstaller calls from a copy (see IPackageManagerProxy.GetPackageInstaller). Pure.
     * Returns null when the call goes to the real installer unchanged (no copy package in it),
     * INSTALLER_EMPTY_LIST for getMySessions of a copy's package, or a SecurityException to throw
     * for every other call that names a copy's package (create / abandon / uninstall / ...):
     * nothing is installed or removed on the phone on behalf of a copy, and the real system
     * never sees a copy's package with the host uid.
     */
    public static Object installerAnswer(String method, Object[] args, String hostPkg, VirtualPackages virtual) {
        if (args == null || method == null) return null;
        String copyPkg = null;
        for (Object a : args) {
            if (a instanceof String && !a.equals(hostPkg) && looksLikePackage((String) a)
                    && virtual.isVirtual((String) a)) {
                copyPkg = (String) a;
                break;
            }
        }
        if (copyPkg == null) return null;
        if ("getMySessions".equals(method)) return INSTALLER_EMPTY_LIST;
        return new SecurityException("Installer sessions are not available inside a copy (" + method + ")");
    }

    // ---------------------------------------------------------------- 0.2.6 round 2: permissions

    /**
     * checkPermission(perm, pid, uid) from a copy about a COPY's uid (Google Play services in a
     * copy checking its caller, the cloned app: "uid 10001 does not have any of
     * [ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION]", emulator GMS smoke API 35). The real
     * system knows no app with that number (or a different one), so it is asked about the host
     * uid, whose permissions are the ones every copy actually runs with. Pure: returns the uid to
     * ask the real system about.
     */
    public static int permissionCheckUid(int uid, int hostUid, int ownUid, VirtualUids virtualUids) {
        if (uid == hostUid) return uid;
        if (uid == ownUid && isAppUid(uid)) return hostUid;
        if (isAppUid(uid) && virtualUids != null && virtualUids.isVirtualUid(uid)) return hostUid;
        return uid;
    }

    /**
     * MediaStore collections that are the phone's real ones inside a copy (0.2.5: the public
     * Download folder is the real one): content://media/<volume>/downloads[/...]. Pure, on the
     * URI path. Images / video / audio stay in the copy's own gallery.
     */
    public static boolean isRealMediaPath(String path) {
        if (path == null) return false;
        String[] seg = path.startsWith("/") ? path.substring(1).split("/") : path.split("/");
        return seg.length >= 2 && "downloads".equals(seg[1]);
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
