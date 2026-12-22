package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.softks.FullRestore;
import top.niunaijun.blackbox.core.softks.Km;
import top.niunaijun.blackbox.core.softks.SoftCrypto;
import top.niunaijun.blackbox.core.softks.SoftKey;
import top.niunaijun.blackbox.core.softks.SoftKeyRouting;
import top.niunaijun.blackbox.core.softks.SoftKeyStore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.KeystoreNamespace;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.9: one Android Keystore per copy (keystore2, Android 12+).
 *
 * Copies run under the host's uid, so without this every copy saw and changed the same keys.
 * Owner's phone (API 37): a signed-out Hark copy in another slot deleted
 * "hark_better_auth_session_token_v1", the key the signed-in Hark copy had encrypted its
 * session with; that copy lost its session on its next cold start (close from Recents).
 *
 * Each alias of the APP domain is mapped into the copy's namespace ({@link KeystoreNamespace}).
 * Keys from before (legacy, no namespace) stay readable and are never deleted by a copy: a delete
 * hides the legacy alias for that copy only. Key-id / grant / blob descriptors pass unchanged.
 *
 * Full restore («بازگردانی کامل حساب», per copy, off by default): new keys of a copy with the
 * option on are made by a software keystore ({@link SoftKeyStore}: Hamzad's own encrypted file,
 * included in Hamzad's encrypted backup) instead of the phone's hardware, so a restored copy can
 * still decrypt what the app stored. Lookups try the software keys first, then the real keystore
 * as above (keys made before the option was turned on keep working). Algorithms software cannot
 * stand in for (attestation, fingerprint/lock-bound keys, 3DES, Curve25519) stay in the real
 * keystore. A copy's delete never removes key material: software keys become tombstones, real
 * keys are hidden for that copy.
 */
public class IKeystoreServiceProxy extends BinderInvocationStub {
    public static final String TAG = "KeystoreNs";
    static final String SERVICE = "android.system.keystore2.IKeystoreService/default";

    public IKeystoreServiceProxy() {
        super(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(SERVICE);
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.system.keystore2.IKeystoreService$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable t) {
            Slog.w(TAG, "keystore2 not available: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        if (!BlackBoxCore.get().isBlackProcess()) return; // only inside a copy
        if (BRServiceManager.get().getService(SERVICE) != null) {
            replaceSystemService(SERVICE);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // ------------------------------------------------------------------ copy identity

    private static volatile KeystoreNamespace sNs;
    private static volatile KeystoreNamespace.HiddenLegacy sHidden;
    private static volatile String sNsKey;
    private static volatile SoftKeyStore sSoft;
    private static volatile int sSlot;
    private static volatile String sPkg;

    /** The running copy's namespace, or null outside a copy / before the copy is bound. */
    static KeystoreNamespace ns() {
        try {
            if (!BlackBoxCore.get().isBlackProcess()) return null;
            String pkg = BActivityThread.getAppPackageName();
            if (pkg == null || pkg.isEmpty()) return null;
            int userId = BActivityThread.getUserId();
            String key = userId + ":" + pkg;
            if (!key.equals(sNsKey)) {
                synchronized (IKeystoreServiceProxy.class) {
                    if (!key.equals(sNsKey)) {
                        sNs = new KeystoreNamespace(userId, pkg);
                        File dir = new File(BEnvironment.getDataDir(pkg, userId), "no_backup");
                        sHidden = new KeystoreNamespace.HiddenLegacy(new File(dir, ".hamzad_keystore_legacy_deleted"));
                        sSlot = userId;
                        sPkg = pkg;
                        try {
                            sSoft = FullRestore.store(userId, pkg);
                        } catch (Throwable t) {
                            sSoft = null;
                            Slog.w(TAG, "software keystore unavailable: " + t);
                        }
                        sNsKey = key;
                    }
                }
            }
            return sNs;
        } catch (Throwable t) {
            return null;
        }
    }

    static Set<String> hidden() {
        KeystoreNamespace.HiddenLegacy h = sHidden;
        return h == null ? java.util.Collections.<String>emptySet() : h.get();
    }

    // ------------------------------------------------------------------ full restore (software keys)

    static boolean fullRestoreOn() {
        String pkg = sPkg;
        return pkg != null && sSoft != null && FullRestore.isOn(sSlot, pkg);
    }

    /** The copy's live software key the descriptor names (APP alias or KEY_ID), else null. */
    static SoftKey softKey(Object kd) {
        SoftKeyStore store = sSoft;
        if (store == null || kd == null || !store.exists()) return null;
        try {
            int domain = kd.getClass().getField("domain").getInt(kd);
            if (domain == KeystoreNamespace.DOMAIN_APP) {
                String a = (String) kd.getClass().getField("alias").get(kd);
                return a == null ? null : store.live(a);
            }
            if (domain == Km.DOMAIN_KEY_ID) return store.byId(kd.getClass().getField("nspace").getLong(kd));
        } catch (Throwable t) {
            Slog.w(TAG, "software keystore read failed: " + t);
        }
        return null;
    }

    /** A real key this copy deleted while in full-restore mode (hidden, never deleted). */
    static boolean hiddenReal(Object kd) {
        SoftKeyStore store = sSoft;
        if (store == null || !isApp(kd) || !store.exists()) return false;
        try {
            return store.isHiddenReal(alias(kd));
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<String> softAliases() {
        SoftKeyStore store = sSoft;
        if (store == null || !store.exists()) return java.util.Collections.emptyList();
        try {
            return store.liveAliases();
        } catch (Throwable t) {
            Slog.w(TAG, "software keystore list failed: " + t);
            return java.util.Collections.emptyList();
        }
    }

    /** The real keystore's aliases this copy sees, without the ones it deleted in full-restore mode. */
    private static List<String> withoutHiddenReal(List<String> real) {
        SoftKeyStore store = sSoft;
        if (store == null || !store.exists()) return real;
        List<String> out = new ArrayList<>();
        for (String a : real) {
            try {
                if (!store.isHiddenReal(a)) out.add(a);
            } catch (Throwable t) {
                out.add(a);
            }
        }
        return out;
    }

    private static RuntimeException notFound(String what) {
        return SoftKeystoreBridge.error(KeystoreNamespace.KEY_NOT_FOUND, what);
    }

    /** The real security level object for a level number (null when the phone has none). */
    private Object realLevel(int level) {
        try {
            Object base = getBase();
            Method m = findMethod(base, "getSecurityLevel");
            if (m == null) return null;
            return call(m, base, new Object[]{level});
        } catch (Throwable t) {
            if (level != Km.SL_TEE) return realLevel(Km.SL_TEE);
            return null;
        }
    }

    // ------------------------------------------------------------------ IKeystoreService

    private static final Object NOT_HANDLED = new Object();

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        KeystoreNamespace ns = ns();
        if (ns == null || args == null) {
            return super.invoke(proxy, method, args);
        }
        try {
            Object r = dispatch(ns, method, args);
            if (r != NOT_HANDLED) return r;
        } catch (SecurityException | android.os.RemoteException e) {
            throw e;
        } catch (java.io.IOException e) {
            // the copy's software keystore file could not be read or written
            Slog.w(TAG, method.getName() + ": software keystore: " + e);
            throw SoftKeystoreBridge.error(Km.RC_SYSTEM_ERROR, "software keystore: " + e.getMessage());
        } catch (ReflectiveOperationException | LinkageError e) {
            // A framework member missing on this Android: the call goes through unchanged.
            Slog.w(TAG, method.getName() + " not mapped: " + e);
        } catch (RuntimeException e) {
            // ServiceSpecificException (keystore's own error) and anything else unexpected go to the app.
            if (isServiceSpecific(e) || !(e instanceof ClassCastException || e instanceof NullPointerException)) throw e;
            Slog.w(TAG, method.getName() + " not mapped: " + e);
        }
        return super.invoke(proxy, method, args);
    }

    private Object dispatch(KeystoreNamespace ns, Method method, Object[] args) throws Throwable {
        Object base = getBase();
        switch (method.getName()) {
            case "getKeyEntry": {
                SoftKey sk = args.length > 0 ? softKey(args[0]) : null;
                if (sk != null) {
                    return SoftKeystoreBridge.entryResponse(sk, args[0].getClass(),
                            wrapSecurityLevel(ns, realLevel(sk.securityLevel), sk.securityLevel));
                }
                if (args.length > 0 && hiddenReal(args[0])) throw notFound("deleted");
                return wrapEntry(ns, getKeyEntry(ns, base, method, args));
            }
            case "deleteKey":
                if (deleteFullRestore(ns, base, args)) return null;
                deleteKey(ns, base, method, args);
                return null;
            case "listEntries":
                if (args.length >= 2 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    return toDescriptors(ns, method.getReturnType().getComponentType(),
                            SoftKeyStore.merge(withoutHiddenReal(ns.visible(aliases((Object[]) call(method, base, args)), hidden())),
                                    softAliases()), args);
                }
                break;
            case "listEntriesBatched":
                if (args.length >= 3 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    Method list = findMethod(base, "listEntries");
                    if (list != null) {
                        List<String> all = SoftKeyStore.merge(withoutHiddenReal(
                                ns.visible(aliases((Object[]) call(list, base, new Object[]{args[0], args[1]})), hidden())), softAliases());
                        return toDescriptors(ns, method.getReturnType().getComponentType(),
                                KeystoreNamespace.after(all, (String) args[2]), args);
                    }
                }
                break;
            case "getNumberOfEntries":
                if (args.length >= 2 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    Method list = findMethod(base, "listEntries");
                    if (list != null) {
                        return SoftKeyStore.merge(withoutHiddenReal(
                                ns.visible(aliases((Object[]) call(list, base, new Object[]{args[0], args[1]})), hidden())), softAliases()).size();
                    }
                }
                break;
            case "updateSubcomponent":
                if (args.length >= 3) {
                    SoftKey sk = softKey(args[0]);
                    if (sk != null) {
                        sSoft.setCertificates(sk.keyId, (byte[]) args[1], (byte[]) args[2]);
                        return null;
                    }
                }
                // fall through
            case "grant":
            case "ungrant":
                if (args.length > 0 && !"updateSubcomponent".equals(method.getName()) && softKey(args[0]) != null) {
                    // a grant shares a key with another app's uid; software keys stay inside the copy
                    throw SoftKeystoreBridge.error(6 /* PERMISSION_DENIED */, "software key");
                }
                if (args.length > 0) {
                    if (hiddenReal(args[0])) throw notFound("deleted");
                    Object[] a = args.clone();
                    a[0] = existing(ns, base, a[0]);
                    return call(method, base, a);
                }
                break;
            case "getSecurityLevel":
                return wrapSecurityLevel(ns, call(method, base, args),
                        args.length > 0 && args[0] instanceof Integer ? (Integer) args[0] : Km.SL_TEE);
            default:
                break;
        }
        return NOT_HANDLED;
    }

    /**
     * Full restore: a copy's delete of a software key makes it a tombstone; with the option on,
     * deleting a real key only hides it for this copy. True when handled here.
     */
    private boolean deleteFullRestore(KeystoreNamespace ns, Object base, Object[] args) throws Throwable {
        SoftKeyStore store = sSoft;
        if (store == null || args.length == 0) return false;
        Object kd = args[0];
        SoftKey sk = softKey(kd);
        if (sk == null && !(isApp(kd) && fullRestoreOn())) return false;
        boolean any = false;
        if (sk != null) {
            any = store.delete(sk.alias);
            Slog.d(TAG, "software key soft-deleted (kept, restorable): " + sk.alias);
        }
        if (isApp(kd) && !store.isHiddenReal(alias(kd)) && realVisible(ns, base, kd)) {
            store.hideReal(alias(kd));
            Slog.d(TAG, "real key hidden for this copy (not deleted): " + alias(kd));
            any = true;
        }
        if (!any) throw notFound("no such key");
        return true;
    }

    private boolean realVisible(KeystoreNamespace ns, Object base, Object kd) throws Throwable {
        if (exists(base, withAlias(kd, ns.toReal(alias(kd))))) return true;
        return ns.mayUseLegacy(alias(kd), hidden()) && exists(base, kd);
    }

    private Object getKeyEntry(KeystoreNamespace ns, Object base, Method method, Object[] args) throws Throwable {
        Object kd = args[0];
        if (!isApp(kd)) return call(method, base, args);
        String alias = alias(kd);
        try {
            return call(method, base, new Object[]{withAlias(kd, ns.toReal(alias))});
        } catch (RuntimeException e) {
            if (!isKeyNotFound(e) || !ns.mayUseLegacy(alias, hidden())) throw e;
            return call(method, base, new Object[]{kd}); // a key made before 0.2.9
        }
    }

    private void deleteKey(KeystoreNamespace ns, Object base, Method method, Object[] args) throws Throwable {
        Object kd = args[0];
        if (!isApp(kd)) {
            call(method, base, args);
            return;
        }
        String alias = alias(kd);
        RuntimeException notFound = null;
        boolean deleted = false;
        try {
            call(method, base, new Object[]{withAlias(kd, ns.toReal(alias))});
            deleted = true;
        } catch (RuntimeException e) {
            if (!isKeyNotFound(e)) throw e;
            notFound = e;
        }
        if (ns.mayUseLegacy(alias, hidden()) && exists(base, kd)) {
            // Never delete a legacy key: another copy may still use it. Hide it for this copy.
            KeystoreNamespace.HiddenLegacy h = sHidden;
            if (h != null) h.add(alias);
            Slog.d(TAG, "legacy key hidden for this copy: " + alias);
            deleted = true;
        }
        if (!deleted && notFound != null) throw notFound;
    }

    /** A descriptor naming an existing key: the copy's own, else a legacy one it may use. */
    private Object existing(KeystoreNamespace ns, Object base, Object kd) throws Throwable {
        if (!isApp(kd)) return kd;
        if (hiddenReal(kd)) throw notFound("deleted");
        String alias = alias(kd);
        Object real = withAlias(kd, ns.toReal(alias));
        if (exists(base, real)) return real;
        if (ns.mayUseLegacy(alias, hidden()) && exists(base, kd)) return kd;
        return real;
    }

    private boolean exists(Object base, Object kd) throws Throwable {
        Method get = findMethod(base, "getKeyEntry");
        if (get == null) return false;
        try {
            call(get, base, new Object[]{kd});
            return true;
        } catch (RuntimeException e) {
            if (isKeyNotFound(e)) return false;
            throw e;
        }
    }

    // ------------------------------------------------------------------ IKeystoreSecurityLevel

    private Object wrapEntry(KeystoreNamespace ns, Object response) {
        if (response == null) return null;
        try {
            Field f = response.getClass().getField("iSecurityLevel");
            Field m = response.getClass().getField("metadata");
            Object md = m.get(response);
            int sl = Km.SL_TEE;
            try {
                if (md != null) sl = md.getClass().getField("keySecurityLevel").getInt(md);
            } catch (Throwable ignored) {
            }
            Object level = f.get(response);
            if (level != null) f.set(response, wrapSecurityLevel(ns, level, sl));
            fixMetadata(ns, md);
        } catch (Throwable t) {
            Slog.w(TAG, "entry not wrapped: " + t);
        }
        return response;
    }

    private static final Object PASS = new Object();

    /**
     * The copy's IKeystoreSecurityLevel: aliases mapped into its namespace (PR #11) and, with full
     * restore, key generation / import and operations of software keys served here. [level] is the
     * real object (null: none on this phone; then only software keys work through it).
     */
    private Object wrapSecurityLevel(KeystoreNamespace ns, Object level, int sl) {
        if (level != null && Proxy.isProxyClass(level.getClass())) return level;
        try {
            Class<?>[] ifaces = level != null ? MethodParameterUtils.getAllInterface(level.getClass())
                    : new Class<?>[]{Class.forName(SoftKeystoreBridge.P + "IKeystoreSecurityLevel")};
            ClassLoader cl = level != null ? level.getClass().getClassLoader() : ifaces[0].getClassLoader();
            final Object real = level;
            final android.os.IBinder ownBinder = level == null ? new android.os.Binder() : null;
            return Proxy.newProxyInstance(cl, ifaces, (p, m, a0) -> {
                Object soft = softLevelCall(m, a0, sl);
                if (soft != PASS) return soft;
                if (real == null) {
                    switch (m.getName()) {
                        case "asBinder": return ownBinder;
                        case "getInterfaceVersion": return 1;
                        case "getInterfaceHash": return "";
                        case "hashCode": return System.identityHashCode(p);
                        case "equals": return a0 != null && p == a0[0];
                        case "toString": return "HamzadSoftKeystoreSecurityLevel";
                        default: throw notFound("no security level " + sl);
                    }
                }
                Object[] a = a0;
                if (a != null && a.length > 0) try {
                    switch (m.getName()) {
                        case "generateKey":
                        case "importKey":
                            a = a.clone();
                            if (isApp(a[0])) a[0] = withAlias(a[0], ns.toReal(alias(a[0])));
                            if (a.length > 1 && isApp(a[1])) a[1] = existing(ns, getBase(), a[1]);
                            break;
                        case "importWrappedKey":
                            a = a.clone();
                            if (isApp(a[0])) a[0] = withAlias(a[0], ns.toReal(alias(a[0])));
                            if (a.length > 1 && isApp(a[1])) a[1] = existing(ns, getBase(), a[1]);
                            break;
                        case "createOperation":
                        case "convertStorageKeyToEphemeral":
                            a = a.clone();
                            if (isApp(a[0])) a[0] = existing(ns, getBase(), a[0]);
                            break;
                        default:
                            break;
                    }
                } catch (ReflectiveOperationException | ClassCastException | NullPointerException | LinkageError e) {
                    Slog.w(TAG, m.getName() + " not mapped: " + e);
                    a = a0;
                }
                Object r = call(m, real, a);
                if (r != null && ("generateKey".equals(m.getName()) || "importKey".equals(m.getName())
                        || "importWrappedKey".equals(m.getName()))) {
                    fixMetadata(ns, r);
                    // a new real key of this alias is visible again after a full-restore delete
                    if (a0 != null && a0.length > 0 && isApp(a0[0]) && sSoft != null && sSoft.exists()) {
                        try {
                            sSoft.unhideReal(alias(a0[0]));
                        } catch (Throwable t) {
                            Slog.w(TAG, "unhide: " + t);
                        }
                    }
                }
                return r;
            });
        } catch (Throwable t) {
            Slog.w(TAG, "security level not wrapped: " + t);
            return level;
        }
    }

    /** Full restore: generateKey / importKey / createOperation served by the software keystore, else PASS. */
    private Object softLevelCall(Method m, Object[] a, int sl) throws Throwable {
        SoftKeyStore store = sSoft;
        if (store == null || a == null || a.length == 0) return PASS;
        String name = m.getName();
        try {
            switch (name) {
                case "generateKey":
                case "importKey": {
                    if (!isApp(a[0]) || a.length < 5) return PASS;
                    boolean on = fullRestoreOn();
                    if (!on) return PASS;
                    List<Km.Param> params = SoftKeystoreBridge.params(a[2]);
                    SoftKeyRouting.Decision d = SoftKeyRouting.forNewKey(true, params, a[1] != null);
                    String alias = alias(a[0]);
                    if (!d.software()) {
                        Slog.w(TAG, "full restore: " + alias + " stays in the real keystore: " + d.reason);
                        return PASS;
                    }
                    long now = System.currentTimeMillis();
                    int level = sl == Km.SL_STRONGBOX ? Km.SL_STRONGBOX : Km.SL_TEE;
                    SoftKey k = "generateKey".equals(name)
                            ? SoftCrypto.generate(alias, params, level, now)
                            : SoftCrypto.importKey(alias, params, (byte[]) a[4], level, now);
                    Object metadata = SoftKeystoreBridge.metadata(k, a[0].getClass());
                    try {
                        store.put(k);
                    } catch (java.io.IOException e) {
                        Slog.w(TAG, "full restore: software keystore not writable, real keystore used: " + e);
                        return PASS;
                    }
                    Slog.d(TAG, "full restore: " + name + " " + alias + " in software (" + d.reason + ")");
                    return metadata;
                }
                case "createOperation": {
                    SoftKey k = softKey(a[0]);
                    if (k == null) return PASS;
                    SoftCrypto.Op op = SoftCrypto.begin(k, SoftKeystoreBridge.params(a.length > 1 ? a[1] : null));
                    return SoftKeystoreBridge.createOperationResponse(op);
                }
                default:
                    return PASS;
            }
        } catch (Km.Error e) {
            throw SoftKeystoreBridge.error(e);
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            // a framework member missing on this Android: the real keystore handles it
            Slog.w(TAG, "full restore: " + name + " not emulated here: " + e);
            return PASS;
        }
    }

    /** A KeyMetadata naming the key by our real alias names it by the copy's alias again. */
    private static void fixMetadata(KeystoreNamespace ns, Object metadata) {
        if (metadata == null) return;
        try {
            Field k = metadata.getClass().getField("key");
            Object kd = k.get(metadata);
            if (isApp(kd)) {
                String guest = ns.toGuest(alias(kd));
                if (guest != null) k.set(metadata, withAlias(kd, guest));
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ KeyDescriptor helpers

    static boolean isApp(Object kd) {
        if (kd == null) return false;
        try {
            return kd.getClass().getField("domain").getInt(kd) == KeystoreNamespace.DOMAIN_APP
                    && kd.getClass().getField("alias").get(kd) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    static String alias(Object kd) throws Exception {
        return (String) kd.getClass().getField("alias").get(kd);
    }

    /** A copy of the descriptor with another alias (the caller's object is never changed). */
    static Object withAlias(Object kd, String alias) throws Exception {
        Class<?> c = kd.getClass();
        Object n = c.getConstructor().newInstance();
        c.getField("domain").setInt(n, c.getField("domain").getInt(kd));
        c.getField("nspace").setLong(n, c.getField("nspace").getLong(kd));
        c.getField("alias").set(n, alias);
        c.getField("blob").set(n, c.getField("blob").get(kd));
        return n;
    }

    private static List<String> aliases(Object[] descriptors) throws Exception {
        List<String> out = new ArrayList<>();
        if (descriptors == null) return out;
        for (Object d : descriptors) {
            if (d == null) continue;
            String a = (String) d.getClass().getField("alias").get(d);
            if (a != null) out.add(a);
        }
        return out;
    }

    private static Object toDescriptors(KeystoreNamespace ns, Class<?> type, List<String> guestAliases, Object[] args) throws Exception {
        Object arr = Array.newInstance(type, guestAliases.size());
        for (int i = 0; i < guestAliases.size(); i++) {
            Object kd = type.getConstructor().newInstance();
            type.getField("domain").setInt(kd, (Integer) args[0]);
            type.getField("nspace").setLong(kd, ((Number) args[1]).longValue());
            type.getField("alias").set(kd, guestAliases.get(i));
            Array.set(arr, i, kd);
        }
        return arr;
    }

    private static Method findMethod(Object target, String name) {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    // android.os.ServiceSpecificException is @hide/@SystemApi: it is not in the SDK's android.jar
    // (compileSdk 36), so it is matched by class name and its public errorCode read by reflection.
    private static final String SERVICE_SPECIFIC = "android.os.ServiceSpecificException";

    static boolean isServiceSpecific(Throwable t) {
        for (Class<?> c = t.getClass(); c != null; c = c.getSuperclass()) {
            if (SERVICE_SPECIFIC.equals(c.getName())) return true;
        }
        return false;
    }

    /** True only for keystore's KEY_NOT_FOUND; an unreadable code counts as another error (rethrown). */
    static boolean isKeyNotFound(Throwable t) {
        if (!isServiceSpecific(t)) return false;
        try {
            return t.getClass().getField("errorCode").getInt(t) == KeystoreNamespace.KEY_NOT_FOUND;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Calls the real binder and throws what it threw (ServiceSpecificException, RemoteException). */
    private static Object call(Method m, Object target, Object[] args) throws Throwable {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }
}
