package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.SafeReturn;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.6 round 2: a system service whose calls from a copy need a permission the real Google
 * Play services / Play Store hold on a phone (privileged) but the host does not, or name the
 * copy's package to the real system. Such a call is answered here, inside the copy, instead of
 * reaching the real system (where it would throw SecurityException / "does not belong to").
 * Subclasses say which calls are answered locally ([localAnswer]); every other call goes to the
 * real service, and a SecurityException from it becomes the return type's default.
 * The interface is found by name (no compile-time dependency on hidden AIDL classes).
 */
public abstract class LocalAnswerServiceProxy extends BinderInvocationStub {
    /** Marker: [localAnswer] has no answer, the call goes to the real service. */
    protected static final Object PASS = new Object();

    private final String mName;
    private final String mStub;

    protected LocalAnswerServiceProxy(String serviceName, String stubClass) {
        super(BRServiceManager.get().getService(serviceName));
        mName = serviceName;
        mStub = stubClass;
    }

    @Override
    protected Object getWho() {
        try {
            IBinder b = BRServiceManager.get().getService(mName);
            if (b == null) return null;
            return Class.forName(mStub).getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(mName);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    protected abstract Object localAnswer(Method method, Object[] args);

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Object local;
        try {
            local = localAnswer(method, args);
        } catch (Throwable t) {
            local = PASS;
        }
        if (local != PASS) return local;
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, mName + "." + method.getName() + " refused by the system, default answer: " + e.getMessage());
            return SafeReturn.defaultOf(method.getReturnType());
        }
    }

    private static final String TAG = "LocalAnswerService";
}
