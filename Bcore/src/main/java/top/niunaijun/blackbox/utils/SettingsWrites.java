package top.niunaijun.blackbox.utils;

/**
 * 0.2.10: writes to the phone's Settings provider from inside a copy.
 *
 * Google Play services 26.49 (GMS smoke API 34, "clean gms30s FAIL") writes Settings.Secure from
 * com.google.android.gms.backup.transport.component.ComponentEnabler. On the phone GMS is a
 * privileged app and the write is allowed; inside a copy the call goes out with the host's
 * identity, the Settings provider refuses it (WRITE_SECURE_SETTINGS), and because
 * SystemProviderStub rethrew java.lang.reflect.InvocationTargetException (a checked exception that
 * IContentProvider.call does not declare) GMS died with UndeclaredThrowableException at
 * Settings$NameValueCache.putStringForUser, so no GMS process of a fresh copy stayed alive.
 *
 * A refused Settings write inside a copy is dropped (empty Bundle, as a successful put returns),
 * reads are never touched. Pure, JVM-tested.
 */
public final class SettingsWrites {
    private SettingsWrites() {}

    /** The Settings provider call() method names that change a value (PUT_/DELETE_/RESET_ + table). */
    public static boolean isWriteMethod(String method) {
        if (method == null) return false;
        return method.startsWith("PUT_") || method.startsWith("DELETE_") || method.startsWith("RESET_")
                || method.startsWith("SET_ALL_") || method.startsWith("DELETE_CONFIG")
                || method.startsWith("PUT_CONFIG");
    }

    /** True when the String arguments of a Settings provider call() name a write method. */
    public static boolean isWriteCall(Object[] args) {
        if (args == null) return false;
        for (Object a : args) {
            if (a instanceof String && isWriteMethod((String) a)) return true;
        }
        return false;
    }

    /**
     * Secure keys whose read inside a copy is answered by the copy, not the host:
     * android_id (per-copy identity) and the location pair. The location keys must agree
     * with ILocationManagerProxy: fake-off reports isLocationEnabled=false and only the
     * passive provider enabled, so location_mode must read 0 and no providers allowed;
     * forwarding the host's location_mode=3 left an impossible state newer GMS
     * checkState-crashes on (highpool IllegalStateException crashloop, API 36/37).
     * Returns the matched key, or null when this call is not a spoofed secure read.
     */
    public static String spoofedSecureReadKey(Object[] args) {
        if (args == null) return null;
        boolean secureRead = false;
        String key = null;
        for (Object a : args) {
            if (!(a instanceof String)) continue;
            String v = (String) a;
            if ("GET_secure".equals(v)) secureRead = true;
            else if ("android_id".equalsIgnoreCase(v)
                    || "location_mode".equalsIgnoreCase(v)
                    || "location_providers_allowed".equalsIgnoreCase(v)) key = v.toLowerCase();
        }
        return secureRead ? key : null;
    }

    /** The value a spoofed secure read returns inside a copy. */
    public static String spoofedSecureValue(String key, boolean fakeLocationOn, String androidId) {
        if (key == null) return null;
        switch (key) {
            case "android_id":
                return androidId;
            case "location_mode":
                return fakeLocationOn ? "3" : "0";
            case "location_providers_allowed":
                return fakeLocationOn ? "gps,network" : "";
            default:
                return null;
        }
    }

    /** A refusal the copy cannot fix (permission), as opposed to a dead provider. */
    public static boolean isRefusal(Throwable t) {
        for (int i = 0; t != null && i < 6; i++, t = t.getCause()) {
            if (t instanceof SecurityException || t instanceof IllegalArgumentException) return true;
            if (t instanceof UnsupportedOperationException) return true;
        }
        return false;
    }

    /** The exception to throw out of a java.lang.reflect.Proxy handler: never the reflective wrapper. */
    public static Throwable unwrap(Throwable t) {
        while ((t instanceof java.lang.reflect.InvocationTargetException
                || t instanceof java.lang.reflect.UndeclaredThrowableException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }
}
