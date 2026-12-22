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
            case "getKeyEntry":
                return wrapEntry(ns, getKeyEntry(ns, base, method, args));
            case "deleteKey":
                deleteKey(ns, base, method, args);
                return null;
            case "listEntries":
                if (args.length >= 2 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    return toDescriptors(ns, method.getReturnType().getComponentType(),
                            ns.visible(aliases((Object[]) call(method, base, args)), hidden()), args);
                }
                break;
            case "listEntriesBatched":
                if (args.length >= 3 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    Method list = findMethod(base, "listEntries");
                    if (list != null) {
                        List<String> all = ns.visible(aliases((Object[]) call(list, base, new Object[]{args[0], args[1]})), hidden());
                        return toDescriptors(ns, method.getReturnType().getComponentType(),
                                KeystoreNamespace.after(all, (String) args[2]), args);
                    }
                }
                break;
            case "getNumberOfEntries":
                if (args.length >= 2 && args[0] instanceof Integer && (Integer) args[0] == KeystoreNamespace.DOMAIN_APP) {
                    Method list = findMethod(base, "listEntries");
                    if (list != null) {
                        return ns.visible(aliases((Object[]) call(list, base, new Object[]{args[0], args[1]})), hidden()).size();
                    }
                }
                break;
            case "updateSubcomponent":
            case "grant":
            case "ungrant":
                if (args.length > 0) {
                    Object[] a = args.clone();
                    a[0] = existing(ns, base, a[0]);
                    return call(method, base, a);
                }
                break;
            case "getSecurityLevel":
                return wrapSecurityLevel(ns, call(method, base, args));
            default:
                break;
        }
        return NOT_HANDLED;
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
            f.set(response, wrapSecurityLevel(ns, f.get(response)));
            Field m = response.getClass().getField("metadata");
            fixMetadata(ns, m.get(response));
        } catch (Throwable t) {
            Slog.w(TAG, "entry not wrapped: " + t);
        }
        return response;
    }

    private Object wrapSecurityLevel(KeystoreNamespace ns, Object level) {
        if (level == null || Proxy.isProxyClass(level.getClass())) return level;
        try {
            Class<?>[] ifaces = MethodParameterUtils.getAllInterface(level.getClass());
            final Object real = level;
            return Proxy.newProxyInstance(level.getClass().getClassLoader(), ifaces, (p, m, a0) -> {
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
                }
                return r;
            });
        } catch (Throwable t) {
            Slog.w(TAG, "security level not wrapped: " + t);
            return level;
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
