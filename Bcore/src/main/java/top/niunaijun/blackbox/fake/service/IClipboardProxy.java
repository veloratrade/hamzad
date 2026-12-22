package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.ClipboardCalls;
import top.niunaijun.blackbox.utils.HostIdentity;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.9: clipboard calls from a copy name the host package.
 *
 * ClipboardManager sends the context's package (the copy's, e.g. com.hark.android) and the
 * system checks it against the calling uid (the host's): owner's phone, API 37,
 * "SecurityException: Package com.hark.android does not belong to 10490" from
 * IClipboard.getPrimaryClipDescription, called by Compose while an accessibility service read
 * the screen; the copy crashed. Every call now carries the host package and no attribution tag
 * (HostIdentity, as for IConnectivityManager). If the system still refuses a read-only query,
 * the copy gets "no clip" instead of a crash.
 */
public class IClipboardProxy extends BinderInvocationStub {
    public static final String TAG = "ClipboardProxy";

    public IClipboardProxy() {
        super(BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE);
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.content.IClipboard$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable t) {
            Slog.w(TAG, "clipboard not available: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        if (BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE) != null) {
            replaceSystemService(Context.CLIPBOARD_SERVICE);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        HostIdentity.sanitizeCallingPackageCall(method, args);
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            if (!ClipboardCalls.isReadQuery(method.getName())) throw e;
            Slog.w(TAG, method.getName() + " refused in a copy, answering no clip: " + e.getMessage());
            return ClipboardCalls.emptyAnswer(method.getReturnType());
        }
    }
}
