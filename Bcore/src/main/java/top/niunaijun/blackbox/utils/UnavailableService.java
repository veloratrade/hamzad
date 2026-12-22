package top.niunaijun.blackbox.utils;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * 0.2.10: stand-in for a system service the phone does not let a copy look up (SELinux hides it
 * from ordinary apps), so framework code that assumes the service exists sees "unavailable"
 * instead of a null pointer. Every method that declares the failure type (RemoteException for an
 * AIDL interface) throws it, which the framework wrapper turns into its documented "service
 * unavailable" error; anything else returns its type's default. asBinder returns the binder.
 * Pure: no Android classes are needed, so it is tested on the JVM.
 */
public final class UnavailableService implements InvocationHandler {
    private final Object mBinder;
    private final Class<? extends Exception> mFailure;
    private final Supplier<? extends Exception> mFactory;

    public UnavailableService(Object binder, Class<? extends Exception> failure, Supplier<? extends Exception> factory) {
        mBinder = binder;
        mFailure = failure;
        mFactory = factory;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            switch (name) {
                case "equals": return args != null && args.length == 1 && args[0] == proxy;
                case "hashCode": return System.identityHashCode(proxy);
                default: return "UnavailableService";
            }
        }
        if ("asBinder".equals(name) && (args == null || args.length == 0)) return mBinder;
        if (declares(method, mFailure)) throw mFactory.get();
        return SafeDefaults.of(method.getReturnType());
    }

    static boolean declares(Method method, Class<? extends Exception> failure) {
        for (Class<?> t : method.getExceptionTypes()) {
            if (t.isAssignableFrom(failure)) return true;
        }
        return false;
    }

    /** Default value of a return type: 0 / false for primitives, null otherwise. */
    public static final class SafeDefaults {
        private SafeDefaults() {}

        public static Object of(Class<?> t) {
            if (t == null || !t.isPrimitive() || t == void.class) return null;
            if (t == boolean.class) return false;
            if (t == char.class) return (char) 0;
            if (t == byte.class) return (byte) 0;
            if (t == short.class) return (short) 0;
            if (t == int.class) return 0;
            if (t == long.class) return 0L;
            if (t == float.class) return 0f;
            return 0d;
        }
    }
}
