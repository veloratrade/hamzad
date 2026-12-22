package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.HostIdentity;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.10: a system service whose calls name the caller with a plain String package next to other
 * packages. The system checks that String against the calling uid (the host's), so the copy's own
 * package is reported as the host's ({@link HostIdentity#ownPackageToHost}); other package
 * arguments are never touched. A missing service (older Android) installs nothing.
 */
abstract class OwnPackageServiceProxy extends BinderInvocationStub {
    private final String mService;
    private final String mStubClass;

    OwnPackageServiceProxy(String service, String stubClass) {
        super(BRServiceManager.get().getService(service));
        mService = service;
        mStubClass = stubClass;
    }

    @Override
    protected Object getWho() {
        try {
            IBinder b = BRServiceManager.get().getService(mService);
            if (b == null) return null;
            Class<?> stub = Class.forName(mStubClass);
            return (IInterface) stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable t) {
            Slog.w(getClass().getSimpleName(), "no " + mService + " service: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(mService);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            HostIdentity.ownPackageToHost(args, BActivityThread.getAppPackageName(), BlackBoxCore.getHostPkg());
        } catch (Throwable t) {
            Slog.w(getClass().getSimpleName(), "caller rewrite failed: " + t);
        }
        return super.invoke(proxy, method, args);
    }
}
