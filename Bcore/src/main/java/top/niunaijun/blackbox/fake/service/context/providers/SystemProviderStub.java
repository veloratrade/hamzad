package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.Build;
import android.os.IInterface;
import android.os.Bundle;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;


public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private IInterface mBase;
    private String mAppPkg;
    private boolean mSettingsProvider;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        return wrapper(contentProviderProxy, appPkg, false);
    }

    public IInterface wrapper(IInterface contentProviderProxy, String appPkg, boolean settingsProvider) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
        mSettingsProvider = settingsProvider;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }
        
        String methodName = method.getName();
        
        
        
        if ("call".equals(methodName)) {
            // MultiClone 0.2.1: before Android 12 IContentProvider.call takes the calling package as a
            // plain String first argument (callingPkg[, featureId][, authority], method, arg, extras).
            // Inside a copy it holds the cloned app's package, which the system provider checks
            // against the host's uid ("Package <app> does not belong to <host uid>", seen on
            // Android 9 for every Settings read, so every copy crashed at launch). Report the host.
            if (args != null && args.length > 0 && args[0] instanceof String
                    && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                String hostPkg = BlackBoxCore.getHostPkg();
                if (hostPkg != null && !hostPkg.isEmpty()) {
                    args[0] = hostPkg;
                }
            }
            // 0.2.4: host package + host uid, no tag (HostIdentity), never the copy's package.
            top.niunaijun.blackbox.utils.HostIdentity.sanitizeAttributionArgs(args);
            // Spoofed secure reads (android_id + location pair) are answered by the copy.
            // This is the real Settings path; ISettingsProviderProxy never installed
            // (getWho() null), so location_mode used to leak the host's value and
            // contradict ILocationManagerProxy's coherent location-off state.
            String spoofedKey = mSettingsProvider
                    ? top.niunaijun.blackbox.utils.SettingsWrites.spoofedSecureReadKey(args)
                    : null;
            if (spoofedKey != null) {
                Bundle result;
                try {
                    Object providerResult = method.invoke(mBase, args);
                    result = providerResult instanceof Bundle ? (Bundle) providerResult : new Bundle();
                } catch (Exception e) {
                    result = new Bundle();
                }
                boolean fakeOn = false;
                try {
                    // Must agree with ILocationManagerProxy.locationReportedOn():
                    // GMS sees coherent location-ON (mode 3) even when fake-off.
                    fakeOn = top.niunaijun.blackbox.fake.frameworks.BLocationManager
                            .isFakeLocationEnable()
                            || "com.google.android.gms".equals(BActivityThread.getAppPackageName());
                } catch (Throwable ignored) {
                }
                result.putString("value", top.niunaijun.blackbox.utils.SettingsWrites
                        .spoofedSecureValue(spoofedKey, fakeOn,
                                DeviceSpoofManager.getAndroidIdForCurrentUser()));
                return result;
            }
            try {
                return method.invoke(mBase, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = top.niunaijun.blackbox.utils.SettingsWrites.unwrap(e);
                // 0.2.10: a copy cannot write the phone's settings (GMS 26.49 ComponentEnabler
                // wrote Settings.Secure and died, "clean gms30s FAIL"); drop the write.
                if (mSettingsProvider && top.niunaijun.blackbox.utils.SettingsWrites.isWriteCall(args)
                        && top.niunaijun.blackbox.utils.SettingsWrites.isRefusal(cause)) {
                    top.niunaijun.blackbox.utils.Slog.w("SystemProviderStub",
                            "settings write refused for the copy, dropped: " + cause);
                    return new Bundle();
                }
                throw cause;
            }
        }
        
        
        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;
                
                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            }
            // 0.2.4: host package + host uid, no tag (HostIdentity), never the copy's package.
            top.niunaijun.blackbox.utils.HostIdentity.sanitizeAttributionArgs(args);
        }
        try {
            return method.invoke(mBase, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            // the provider's own exception, not the reflective wrapper (which the caller sees as
            // UndeclaredThrowableException and cannot catch)
            throw top.niunaijun.blackbox.utils.SettingsWrites.unwrap(e);
        }
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        return authority.equals("settings") || 
               authority.equals("media") || 
               authority.equals("downloads") || 
               authority.equals("contacts") || 
               authority.equals("call_log") || 
               authority.equals("telephony") || 
               authority.equals("calendar") || 
               authority.equals("browser") || 
               authority.equals("user_dictionary") || 
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }

}
