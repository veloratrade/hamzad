package top.niunaijun.blackbox.fake.hook;

import android.text.TextUtils;
import android.util.Log;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.utils.MethodParameterUtils;


public abstract class ClassInvocationStub implements InvocationHandler, IInjectHook {
    public static final String TAG = ClassInvocationStub.class.getSimpleName();

    private final Map<String, MethodHook> mMethodHookMap = new HashMap<>();
    private Object mBase;
    private Object mProxyInvocation;
    private boolean onlyProxy;

    protected abstract Object getWho();

    protected abstract void inject(Object baseInvocation, Object proxyInvocation);

    protected void onBindMethod() {

    }

    protected Object getProxyInvocation() {
        return mProxyInvocation;
    }

    protected Object getBase() {
        return mBase;
    }

    protected void onlyProxy(boolean o) {
        onlyProxy = o;
    }

    @Override
    public void injectHook() {
        mBase = getWho();
        
        if (mBase == null) {
            return;
        }
        // 0.2.5: every result is checked against the method's return type (SafeReturn), so a
        // hook's fallback can never be null for an int/boolean or a Boolean for an object.
        final ClassInvocationStub self = this;
        mProxyInvocation = Proxy.newProxyInstance(mBase.getClass().getClassLoader(), MethodParameterUtils.getAllInterface(mBase.getClass()),
                (proxy, method, args) -> top.niunaijun.blackbox.utils.SafeReturn.coerce(method, self.invoke(proxy, method, args)));
        if (!onlyProxy) {
            inject(mBase, mProxyInvocation);
        }

        onBindMethod();
        Class<?>[] declaredClasses = this.getClass().getDeclaredClasses();
        for (Class<?> declaredClass : declaredClasses) {
            initAnnotation(declaredClass);
        }
        ScanClass scanClass = this.getClass().getAnnotation(ScanClass.class);
        if (scanClass != null) {
            for (Class<?> aClass : scanClass.value()) {
                for (Class<?> declaredClass : aClass.getDeclaredClasses()) {
                    initAnnotation(declaredClass);
                }
            }
        }
    }

    protected void initAnnotation(Class<?> clazz) {
        ProxyMethod proxyMethod = clazz.getAnnotation(ProxyMethod.class);
        if (proxyMethod != null) {
            final String name = proxyMethod.value();
            if (!TextUtils.isEmpty(name)) {
                try {
                    addMethodHook(name, (MethodHook) clazz.newInstance());
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
        }
        ProxyMethods proxyMethods = clazz.getAnnotation(ProxyMethods.class);
        if (proxyMethods != null) {
            String[] value = proxyMethods.value();
            for (String name : value) {
                try {
                    addMethodHook(name, (MethodHook) clazz.newInstance());
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
        }
    }

    protected void addMethodHook(MethodHook methodHook) {
        mMethodHookMap.put(methodHook.getMethodName(), methodHook);
    }

    protected void addMethodHook(String name, MethodHook methodHook) {
        mMethodHookMap.put(name, methodHook);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {











        // 0.2.4: an AttributionSource leaving a copy always names the host package + host uid
        // (HostIdentity), whatever service or provider it goes to and whether a hook exists.
        top.niunaijun.blackbox.utils.HostIdentity.sanitizeAttributionArgs(args);
        top.niunaijun.blackbox.utils.HostIdentity.sanitizeSelfUidArgs(method, args);
        MethodHook methodHook = mMethodHookMap.get(method.getName());
        if (methodHook == null || !methodHook.isEnable()) {
            try {
                return method.invoke(mBase, args);
            } catch (Throwable e) {
                throw e.getCause();
            }
        }

        // 0.2.5: a bug inside a hook (NPE, wrong cast, index, missing framework member on a
        // new Android) must not kill the copy's process: the call then goes to the original
        // service unchanged. Exceptions of the real call (RemoteException, SecurityException,
        // ...) and the ones a hook throws on purpose are passed on as before.
        Object[] original = args == null ? null : args.clone();
        try {
            Object result = methodHook.beforeHook(mBase, method, args);
            if (result != null) {
                return result;
            }
            result = methodHook.hook(mBase, method, args);
            result = methodHook.afterHook(result);
            return result;
        } catch (Throwable t) {
            if (!isHookBug(t)) {
                throw t;
            }
            top.niunaijun.blackbox.utils.Slog.w("ClassInvocationStub", "hook " + methodHook.getClass().getName()
                    + " failed (" + t + "), calling the original " + method.getName());
            try {
                return method.invoke(mBase, original);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
        }
    }

    /** A failure of the hook's own code, not of the service it called. */
    static boolean isHookBug(Throwable t) {
        if (t instanceof java.lang.reflect.InvocationTargetException) return false;
        return t instanceof NullPointerException
                || t instanceof ClassCastException
                || t instanceof IndexOutOfBoundsException
                || t instanceof NoSuchFieldError
                || t instanceof NoSuchMethodError
                || t instanceof AbstractMethodError
                || t instanceof NoClassDefFoundError;
    }
}
