package top.niunaijun.blackbox.utils;

import java.lang.reflect.Method;

/**
 * 0.2.5: a hooked binder method must never hand its caller a value of the wrong type.
 *
 * Phone report 0.2.4 (Samsung, API 37): IActivityManagerProxy answered a SecurityException in
 * getUidProcessState with a "safe default" of null; the method returns int, so
 * java.lang.reflect.Proxy threw "Expected to unbox a 'int' primitive type but was returned null"
 * in Google Play services (GoogleLocationChimeraService) -> FATAL in highpool, every ~6 s. The
 * same fallbacks also returned Boolean false for start/bind methods whose return type is an
 * object (ComponentName) -> ClassCastException.
 *
 * Every proxy built by ClassInvocationStub passes its result through [coerce]: a value that fits
 * the declared return type is returned unchanged; anything else becomes that type's default
 * (0 / false / null). Only wrong-typed values are touched.
 */
public final class SafeReturn {
    private SafeReturn() {}

    public static Object coerce(Class<?> type, Object value) {
        if (type == null || type == void.class || type == Void.class) return null;
        if (type.isPrimitive()) {
            Class<?> box = box(type);
            if (value != null && box.isInstance(value)) return value;
            if (value instanceof Number && type != boolean.class && type != char.class) {
                Number n = (Number) value;
                if (type == int.class) return n.intValue();
                if (type == long.class) return n.longValue();
                if (type == short.class) return n.shortValue();
                if (type == byte.class) return n.byteValue();
                if (type == float.class) return n.floatValue();
                if (type == double.class) return n.doubleValue();
            }
            return defaultOf(type);
        }
        if (value == null || type.isInstance(value)) return value;
        return null;
    }

    public static Object coerce(Method method, Object value) {
        return method == null ? value : coerce(method.getReturnType(), value);
    }

    public static Object defaultOf(Class<?> type) {
        if (type == boolean.class) return Boolean.FALSE;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return (char) 0;
        return null;
    }

    private static Class<?> box(Class<?> p) {
        if (p == boolean.class) return Boolean.class;
        if (p == int.class) return Integer.class;
        if (p == long.class) return Long.class;
        if (p == short.class) return Short.class;
        if (p == byte.class) return Byte.class;
        if (p == float.class) return Float.class;
        if (p == double.class) return Double.class;
        if (p == char.class) return Character.class;
        return p;
    }
}
