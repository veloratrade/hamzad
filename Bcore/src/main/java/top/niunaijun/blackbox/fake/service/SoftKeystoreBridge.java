package top.niunaijun.blackbox.fake.service;

import android.os.Binder;
import android.os.IBinder;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.core.softks.Km;
import top.niunaijun.blackbox.core.softks.SoftCrypto;
import top.niunaijun.blackbox.core.softks.SoftKey;

/**
 * Turns the software keystore's plain objects into the keystore2 parcelables the framework's
 * AndroidKeyStore provider reads (KeyMetadata, KeyEntryResponse, CreateOperationResponse,
 * KeyParameter / KeyParameterValue) and back, by reflection: these classes are @hide.
 * Errors leave as android.os.ServiceSpecificException with keystore's / KeyMint's code, exactly
 * like the real service's, so the provider maps them to the usual exceptions.
 */
final class SoftKeystoreBridge {
    private SoftKeystoreBridge() {}

    static final String P = "android.system.keystore2.";
    static final String KM = "android.hardware.security.keymint.";

    private static final String[] VALUE_NAMES = {
            "invalid", "algorithm", "blockMode", "paddingMode", "digest", "ecCurve", "origin", "keyPurpose",
            "hardwareAuthenticatorType", "securityLevel", "boolValue", "integer", "longInteger", "dateTime", "blob",
    };

    private static Class<?> cls(String name) throws ClassNotFoundException {
        return Class.forName(name);
    }

    // ------------------------------------------------------------------ errors

    private static volatile Constructor<?> sSse;

    /** A ServiceSpecificException(code, message) to throw back to the copy. */
    static RuntimeException error(int code, String message) {
        try {
            Constructor<?> c = sSse;
            if (c == null) {
                c = cls("android.os.ServiceSpecificException").getConstructor(int.class, String.class);
                sSse = c;
            }
            return (RuntimeException) c.newInstance(code, message);
        } catch (Throwable t) {
            return new IllegalStateException("keystore error " + code + ": " + message);
        }
    }

    static RuntimeException error(Km.Error e) {
        return error(e.code, e.getMessage());
    }

    // ------------------------------------------------------------------ parameters

    static List<Km.Param> params(Object array) throws Exception {
        List<Km.Param> out = new ArrayList<>();
        if (array == null) return out;
        int n = Array.getLength(array);
        for (int i = 0; i < n; i++) {
            Object kp = Array.get(array, i);
            if (kp == null) continue;
            out.add(param(kp));
        }
        return out;
    }

    static Km.Param param(Object kp) throws Exception {
        int tag = kp.getClass().getField("tag").getInt(kp);
        Object v = kp.getClass().getField("value").get(kp);
        if (v == null) return new Km.Param(tag, Km.K_INVALID, 0, null);
        int kind = (Integer) v.getClass().getMethod("getTag").invoke(v);
        if (kind < 0 || kind > Km.K_MAX) return new Km.Param(tag, kind, 0, null);
        String n = VALUE_NAMES[kind];
        Object x = v.getClass().getMethod("get" + Character.toUpperCase(n.charAt(0)) + n.substring(1)).invoke(v);
        if (x instanceof byte[]) return new Km.Param(tag, kind, 0, (byte[]) x);
        if (x instanceof Boolean) return new Km.Param(tag, kind, ((Boolean) x) ? 1 : 0, null);
        return new Km.Param(tag, kind, ((Number) x).longValue(), null);
    }

    static Object toKeyParameter(Km.Param p) throws Exception {
        Class<?> vc = cls(KM + "KeyParameterValue");
        int kind = p.kind < 0 || p.kind > Km.K_MAX ? Km.K_INVALID : p.kind;
        String n = VALUE_NAMES[kind];
        Object v;
        switch (kind) {
            case Km.K_BOOL:
                v = vc.getMethod(n, boolean.class).invoke(null, p.num != 0);
                break;
            case Km.K_LONG:
            case Km.K_DATE:
                v = vc.getMethod(n, long.class).invoke(null, p.num);
                break;
            case Km.K_BLOB:
                v = vc.getMethod(n, byte[].class).invoke(null, (Object) (p.blob == null ? new byte[0] : p.blob));
                break;
            default:
                v = vc.getMethod(n, int.class).invoke(null, (int) p.num);
                break;
        }
        Class<?> kc = cls(KM + "KeyParameter");
        Object kp = kc.getConstructor().newInstance();
        kc.getField("tag").setInt(kp, p.tag);
        kc.getField("value").set(kp, v);
        return kp;
    }

    static Object keyParameterArray(List<Km.Param> params) throws Exception {
        Class<?> kc = cls(KM + "KeyParameter");
        Object arr = Array.newInstance(kc, params.size());
        for (int i = 0; i < params.size(); i++) Array.set(arr, i, toKeyParameter(params.get(i)));
        return arr;
    }

    // ------------------------------------------------------------------ keys

    static Object keyIdDescriptor(Class<?> kdClass, long keyId) throws Exception {
        Object kd = kdClass.getConstructor().newInstance();
        kdClass.getField("domain").setInt(kd, Km.DOMAIN_KEY_ID);
        kdClass.getField("nspace").setLong(kd, keyId);
        kdClass.getField("alias").set(kd, null);
        kdClass.getField("blob").set(kd, null);
        return kd;
    }

    static Object metadata(SoftKey k, Class<?> kdClass) throws Exception {
        Class<?> mc = cls(P + "KeyMetadata");
        Class<?> ac = cls(P + "Authorization");
        Object m = mc.getConstructor().newInstance();
        mc.getField("key").set(m, keyIdDescriptor(kdClass, k.keyId));
        mc.getField("keySecurityLevel").setInt(m, k.securityLevel);
        Object auths = Array.newInstance(ac, k.authorizations.size());
        for (int i = 0; i < k.authorizations.size(); i++) {
            Km.Param p = k.authorizations.get(i);
            Object a = ac.getConstructor().newInstance();
            // like keystore2: creation time is enforced by keystore itself, the rest by the "hardware"
            ac.getField("securityLevel").setInt(a, p.tag == Km.TAG_CREATION_DATETIME ? Km.SL_KEYSTORE : k.securityLevel);
            ac.getField("keyParameter").set(a, toKeyParameter(p));
            Array.set(auths, i, a);
        }
        mc.getField("authorizations").set(m, auths);
        mc.getField("certificate").set(m, k.certificate);
        mc.getField("certificateChain").set(m, k.certificateChain);
        mc.getField("modificationTimeMs").setLong(m, k.modifiedAt);
        return m;
    }

    static Object entryResponse(SoftKey k, Class<?> kdClass, Object securityLevel) throws Exception {
        Class<?> rc = cls(P + "KeyEntryResponse");
        Object r = rc.getConstructor().newInstance();
        rc.getField("iSecurityLevel").set(r, securityLevel);
        rc.getField("metadata").set(r, metadata(k, kdClass));
        return r;
    }

    // ------------------------------------------------------------------ operations

    static Object createOperationResponse(final SoftCrypto.Op op) throws Exception {
        final Class<?> oi = cls(P + "IKeystoreOperation");
        final IBinder binder = new Binder();
        Object iop = Proxy.newProxyInstance(oi.getClassLoader(), new Class<?>[]{oi}, (proxy, m, a) -> {
            String name = m.getName();
            try {
                synchronized (op) {
                    switch (name) {
                        case "updateAad":
                            op.updateAad((byte[]) a[0]);
                            return null;
                        case "update":
                            return op.update((byte[]) a[0]);
                        case "finish":
                            return op.finish((byte[]) a[0], a.length > 1 ? (byte[]) a[1] : null);
                        case "abort":
                            op.abort();
                            return null;
                        default:
                            break;
                    }
                }
            } catch (Km.Error e) {
                throw error(e);
            }
            switch (name) {
                case "asBinder":
                    return binder;
                case "getInterfaceVersion":
                    return 1;
                case "getInterfaceHash":
                    return "";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == a[0];
                case "toString":
                    return "HamzadSoftKeystoreOperation";
                default:
                    throw error(Km.RC_SYSTEM_ERROR, "unsupported " + name);
            }
        });
        Class<?> rc = cls(P + "CreateOperationResponse");
        Object r = rc.getConstructor().newInstance();
        rc.getField("iOperation").set(r, iop);
        rc.getField("operationChallenge").set(r, null);
        if (!op.outParams.isEmpty()) {
            Class<?> pc = cls(P + "KeyParameters");
            Object ps = pc.getConstructor().newInstance();
            pc.getField("keyParameter").set(ps, keyParameterArray(op.outParams));
            rc.getField("parameters").set(r, ps);
        } else {
            rc.getField("parameters").set(r, null);
        }
        rc.getField("upgradedBlob").set(r, null);
        return r;
    }

    static Method findMethod(Object target, String name) {
        for (Method m : target.getClass().getMethods()) if (m.getName().equals(name)) return m;
        return null;
    }
}
