package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.text.TextUtils;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRIActivityManagerContentProviderHolder;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderHolderOreo;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.SamsungHealthCompat;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.fake.service.context.providers.VirtualMediaProviderStub;
import top.niunaijun.blackbox.media.BlackBoxMediaContract;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    private static final String PKG_SAMSUNG_HEALTH = "com.sec.android.app.shealth";
    private static final String PKG_SAMSUNG_ACCOUNT = "com.osp.app.signin";
    private static final String AUTH_SAMSUNG_ACCOUNT_MANAGER_PROVIDER = "com.samsung.android.samsungaccount.accountmanagerprovider";

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            
            String methodName = method.getName();
            Slog.w(TAG, "ActivityManager invoke: SecurityException in " + methodName + ", returning safe default", e);
            
            
            // 0.2.5: the fallback always has the method's return type (0.2.4 returned null for
            // getUidProcessState -> int unboxing NPE in GMS, crash loop every ~6 s).
            if ("getUidProcessState".equals(methodName)) {
                return 2; // ActivityManager.PROCESS_STATE_TOP: the copy's own uid is the host's
            }
            Object fallback;
            if (methodName.startsWith("start") || methodName.startsWith("bind")) {
                fallback = false;
            } else if (methodName.startsWith("stop") || methodName.startsWith("unbind")) {
                fallback = true;
            } else {
                fallback = null;
            }
            return top.niunaijun.blackbox.utils.SafeReturn.coerce(method, fallback);
        } catch (Exception e) {
            Slog.e(TAG, "ActivityManager invoke: Unexpected error in " + method.getName(), e);
            return super.invoke(proxy, method, args);
        }
    }

    /**
     * 0.2.6 round 2: answered locally for a copy (HostIdentity.uidProcessState), the real system
     * refuses it without PACKAGE_USAGE_STATS (phone log 0.2.5). Uids of real apps still go to
     * the system; its SecurityException then means "unknown" (NONEXISTENT), never a crash.
     */
    @ProxyMethod("getUidProcessState")
    public static class GetUidProcessState extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid = args != null && args.length > 0 && args[0] instanceof Integer ? (Integer) args[0] : -1;
            int host = BlackBoxCore.getHostUid();
            if (BActivityThread.getAppConfig() != null
                    && top.niunaijun.blackbox.utils.HostIdentity.isOwnSideUid(uid, host,
                    top.niunaijun.blackbox.utils.HostIdentity.RUNTIME_UIDS)) {
                int[][] procs = ourProcesses(who);
                return top.niunaijun.blackbox.utils.HostIdentity.uidProcessState(uid, host,
                        BActivityThread.getBAppId(), android.os.Process.myPid(), procs[0], procs[1],
                        top.niunaijun.blackbox.utils.HostIdentity.ENGINE_PIDS);
            }
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof SecurityException) {
                    return top.niunaijun.blackbox.utils.HostIdentity.PROCESS_STATE_NONEXISTENT;
                }
                throw e.getCause() != null ? e.getCause() : e;
            }
        }

        /** (pids, importances) of the host uid's processes, as the real system reports them to us. */
        @SuppressWarnings("unchecked")
        private static int[][] ourProcesses(Object realAm) {
            try {
                // the REAL IActivityManager (the hooked one lists the engine's virtual processes)
                Object r = realAm.getClass().getMethod("getRunningAppProcesses").invoke(realAm);
                java.util.List<ActivityManager.RunningAppProcessInfo> list =
                        r instanceof java.util.List ? (java.util.List<ActivityManager.RunningAppProcessInfo>) r : null;
                if (list != null) {
                    int[] pids = new int[list.size()];
                    int[] imp = new int[list.size()];
                    for (int i = 0; i < list.size(); i++) {
                        pids[i] = list.get(i).pid;
                        imp[i] = list.get(i).importance;
                    }
                    return new int[][]{pids, imp};
                }
            } catch (Throwable ignored) {
            }
            // at least this process
            ActivityManager.RunningAppProcessInfo me = new ActivityManager.RunningAppProcessInfo();
            try {
                ActivityManager.getMyMemoryState(me);
            } catch (Throwable t) {
                me.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
            }
            return new int[][]{{android.os.Process.myPid()}, {me.importance}};
        }
    }

    /** 0.2.6 round 2: the host's Android user (needs INTERACT_ACROSS_USERS from the real system). */
    @ProxyMethod("getCurrentUserId")
    public static class GetCurrentUserId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BlackBoxCore.getHostUid() / top.niunaijun.blackbox.core.system.user.BUserHandle.PER_USER_RANGE;
        }
    }


    private static final ThreadLocal<Boolean> sSameProcessAcquire = new ThreadLocal<>();

    private static IBinder acquireSameProcessProvider(ProviderInfo providerInfo, String auth) {
        if (Boolean.TRUE.equals(sSameProcessAcquire.get())) {
            return null;
        }
        sSameProcessAcquire.set(Boolean.TRUE);
        try {
            try {
                BActivityThread.installProvider(BlackBoxCore.mainThread(),
                        BActivityThread.getApplication(), providerInfo, null);
            } catch (Throwable t) {
                Throwable cause = t instanceof java.lang.reflect.InvocationTargetException
                        && t.getCause() != null ? t.getCause() : t;
                Slog.w(TAG, "MultiCloneProv same-process install failed auth=" + auth + ": " + cause);
            }
            for (String a : providerInfo.authority.split(";")) {
                try {
                    ContentProviderClient client = BlackBoxCore.getContext().getContentResolver()
                            .acquireContentProviderClient(a);
                    if (client != null) {
                        IInterface provider = black.android.content.BRContentProviderClient
                                .get(client).mContentProvider();
                        if (provider != null) {
                            Slog.d(TAG, "MultiCloneProv same-process auth=" + auth + " binder=ok");
                            return provider.asBinder();
                        }
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "MultiCloneProv same-process acquire failed auth=" + a + ": " + t);
                }
            }
            Slog.w(TAG, "MultiCloneProv same-process auth=" + auth + " binder=null");
            return null;
        } finally {
            sSameProcessAcquire.remove();
        }
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                if ("media".equals(auth)) {
                    // 0.2.6 round 2: the real MediaStore too, for the copy's Downloads (the
                    // phone's real Download folder since 0.2.5); see VirtualMediaProviderStub.
                    IInterface realMedia = null;
                    try {
                        Object realHolder = method.invoke(who, args);
                        if (realHolder != null) {
                            realMedia = BuildCompat.isOreo()
                                    ? BRContentProviderHolderOreo.get(realHolder).provider()
                                    : BRIActivityManagerContentProviderHolder.get(realHolder).provider();
                        }
                    } catch (Throwable t) {
                        Slog.w(TAG, "real MediaStore not available to the copy: " + t);
                    }
                    args[authIndex] = ProxyManifest.getMediaProviderAuthority();
                    content = method.invoke(who, args);
                    if (content != null) {
                        ProviderInfo providerInfo = BlackBoxCore.getPackageManager()
                                .resolveContentProvider(ProxyManifest.getMediaProviderAuthority(), GET_META_DATA);
                        if (providerInfo != null) {
                            providerInfo = new ProviderInfo(providerInfo);
                            providerInfo.authority = BlackBoxMediaContract.PUBLIC_AUTHORITY;
                            Reflector.with(content).field("info").set(providerInfo);
                        }

                        IInterface provider = BuildCompat.isOreo()
                                ? BRContentProviderHolderOreo.get(content).provider()
                                : BRIActivityManagerContentProviderHolder.get(content).provider();
                        if (provider != null) {
                            IInterface wrapped = new VirtualMediaProviderStub().wrapper(provider, BlackBoxCore.getHostPkg(), realMedia);
                            if (BuildCompat.isOreo()) {
                                BRContentProviderHolderOreo.get(content)._set_provider(wrapped);
                            } else {
                                BRIActivityManagerContentProviderHolder.get(content)._set_provider(wrapped);
                            }
                        }
                    }
                    return content;
                }

                ProviderInfo openHostProviderInfo = BlackBoxCore.getPackageManager()
                        .resolveContentProvider((String) auth, GET_META_DATA);
                if (openHostProviderInfo != null
                        && (AppSystemEnv.isOpenPackage(openHostProviderInfo.packageName)
                        || top.niunaijun.blackbox.utils.SystemProviders.isPhoneSystemProvider(openHostProviderInfo))) {
                    // Default Samsung Health behavior should not use the phone's Samsung Account
                    // app/provider. Allow it only when the per-app fallback toggle is enabled.
                    try {
                        String callerPackage = BActivityThread.getAppPackageName();
                        if (PKG_SAMSUNG_HEALTH.equals(callerPackage)
                                && AUTH_SAMSUNG_ACCOUNT_MANAGER_PROVIDER.equals(auth)
                                && PKG_SAMSUNG_ACCOUNT.equals(openHostProviderInfo.packageName)
                                && !SamsungHealthCompat.isHostSamsungAccountFallbackEnabled(BActivityThread.getUserId(), callerPackage)) {
                            Slog.w(TAG, "Blocked open host provider for Samsung Health (fallback disabled): "
                                    + auth + " -> " + openHostProviderInfo.packageName);
                            return null;
                        }
                    } catch (Throwable ignored) {
                    }

                    content = method.invoke(who, args);
                    if (content != null) {
                        ContentProviderDelegate.update(content, (String) auth, userArg(args));
                    }
                    Slog.d(TAG, "Passing through open host provider: " + auth
                            + " -> " + openHostProviderInfo.packageName);
                    return content;
                }

                // 0.2.5 (phone report 0.2.4): when Google Play services / Play Store / GSF are
                // installed in this copy's slot, their providers (e.g. GMS's AppDoctorProvider)
                // are the copy's own and must resolve inside the engine; sending them to the
                // phone's real GMS failed ("Permission Denial: opening provider ... AppDoctor").
                // Only a Google authority with no provider in the slot still goes to the phone.
                boolean googleAuth = ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        || ((String) auth).contains("com.google.android.gsf")
                        || auth.equals("com.google.android.gms.chimera");
                boolean googleInSlot = false;
                if (googleAuth) {
                    try {
                        googleInSlot = BlackBoxCore.getBPackageManager().resolveContentProvider(
                                (String) auth, GET_META_DATA, BActivityThread.getUserId()) != null;
                    } catch (Throwable ignored) {
                    }
                }
                if (!googleInSlot && (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        || ((String) auth).contains("com.google.android.gsf")
                        || auth.equals("com.google.android.gms.chimera")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings"))) {
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, (String) auth, userArg(args));
                    return content;
                } else {
                    

                    ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                            .resolveContentProvider(
                                    (String) auth, GET_META_DATA, BActivityThread.getUserId());
                    if (providerInfo == null) {
                        
                        return null;
                    }

                    
                    IBinder providerBinder = null;
                    int targetCallerUid = -1;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        if (appConfig == null) {
                            // provider's process could not start now (e.g. crash-loop backoff)
                            return null;
                        }
                        if (appConfig.bpid != BActivityThread.getAppPid()) {
                            // 0.2.6 round 2: the provider's process now identifies each caller by
                            // its pid (HostIdentity.resolveHostCaller), i.e. as OUR virtual uid.
                            targetCallerUid = BActivityThread.getBAppId();
                            providerBinder = BlackBoxCore.getBActivityManager()
                                    .acquireContentProviderClient(providerInfo);
                        } else {
                            // Same stub process (e.g. gms.persistent asking for its own
                            // chimera/gservices providers): the binder was left null and
                            // the hook returned null unconditionally -> framework
                            // "Failed to find provider info", Chimera config never
                            // loads, proxies stay impl-less (NullBinder, API 37 soak
                            // DeadObject storm). Install on demand once and acquire
                            // locally; ThreadLocal guard prevents re-entry recursion
                            // through this hook if install/acquire fails.
                            providerBinder = acquireSameProcessProvider(providerInfo, (String) auth);
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null)
                        return null;

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapperForCopy(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName, targetCallerUid));
                }

                return content;
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }

        /** The userId argument of getContentProvider (ActivityThread's ProviderKey), -1 if absent. */
        protected int userArg(Object[] args) {
            int i = getUserIndex();
            return args != null && i < args.length && args[i] instanceof Integer ? (Integer) args[i] : -1;
        }
    }

    @ProxyMethod("isBackgroundRestricted")
    public static class IsBackgroundRestricted extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                if (args != null) {
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof String) {
                            String pkg = (String) args[i];
                            String hostPkg = BlackBoxCore.getHostPkg();
                            String vPkg = BActivityThread.getAppPackageName();
                            if (!TextUtils.isEmpty(pkg)
                                    && !TextUtils.isEmpty(hostPkg)
                                    && Objects.equals(pkg, vPkg)
                                    && !Objects.equals(pkg, hostPkg)) {
                                args[i] = hostPkg;
                            }
                            break;
                        }
                    }
                }
                return method.invoke(who, args);
            } catch (Throwable e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (cause instanceof IllegalArgumentException) {
                    String msg = cause.getMessage();
                    if (msg != null && msg.contains("cannot query restriction state")) {
                        Slog.w(TAG, "UID/package mismatch in isBackgroundRestricted, returning false: " + msg);
                        return false;
                    }
                }
                throw e;
            }
        }
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, BActivityThread.getUserId());
            if (resolveInfo == null) {
                // 0.2.10: a service of a package installed in this copy's slot that the slot cannot
                // resolve is not the phone's app's (CopyServiceRouting): "no such service".
                final int userId = BActivityThread.getUserId();
                String target = top.niunaijun.blackbox.utils.CopyServiceRouting.targetPackage(intent);
                if (top.niunaijun.blackbox.utils.CopyServiceRouting.unresolvedStaysInCopy(target, BlackBoxCore.getHostPkg(),
                        p -> BlackBoxCore.get().isInstalled(p, userId))) {
                    Slog.w(TAG, "startService not in the copy's slot, not sent to the phone: " + intent);
                    return null;
                }
                return method.invoke(who, args);
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            return BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];
                
                                        
                        if (intent != null && intent.getComponent() != null) {
                            String servicePackage = intent.getComponent().getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning false");
                                return false;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning false", e);
                return false;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return false;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];
                
                                        
                        if (componentName != null) {
                            String servicePackage = componentName.getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                                        
                        if (args != null && args.length >= 2) {
                            String targetPackage = (String) args[1];
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                                Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                        targetPackage + " (current: " + currentPackage + "), returning success");
                                return null; 
                            }
                        }
                
                
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null; 
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null; 
            }
        }
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        try {
            Intent intent = (Intent) args[2];
            String resolvedType = (String) args[3];
            IServiceConnection connection = (IServiceConnection) args[4];

            
            if (intent == null) {
                Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
                return method.invoke(who, args);
            }

            // 0.2.6: the phone's AdServices (Privacy Sandbox) checks that the caller's package
            // belongs to the caller's uid. A copy runs as the host uid with its own package, so
            // every call failed ("Caller is not allowed to perform this operation on behalf of
            // the given package", Google Play services in a copy, phone report 0.2.4), and the
            // copy's ad data must not mix with the phone's anyway. A copy sees AdServices as
            // not available (the bind fails), which apps and GMS already handle.
            if (top.niunaijun.blackbox.utils.AdServicesGate.isAdServicesIntent(intent.getAction(),
                    intent.getComponent() == null ? intent.getPackage() : intent.getComponent().getPackageName())
                    && BActivityThread.getAppPackageName() != null) {
                top.niunaijun.blackbox.utils.AdServicesGate.logRefusal(BActivityThread.getAppPackageName(), intent);
                Class<?> rt = method.getReturnType();
                if (rt == boolean.class || rt == Boolean.class) return false;
                if (rt == long.class || rt == Long.class) return 0L;
                return 0;
            }

            

            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, userId);
            if (resolveInfo != null || AppSystemEnv.isOpenPackage(intent.getComponent())) {
                Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
                if (connection != null) {
                    if (intent.getComponent() == null && resolveInfo != null) {
                        intent.setComponent(new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name));
                    }
                    IServiceConnection proxy = ServiceConnectionDelegate.createProxy(connection, intent);
                    args[4] = proxy;

                    WeakReference<?> weakReference = BRLoadedApkServiceDispatcherInnerConnection.get(connection).mDispatcher();
                    if (weakReference != null) {
                        BRLoadedApkServiceDispatcher.get(weakReference.get())._set_mConnection(proxy);
                    }
                }

                
                if (proxyIntent != null && proxyIntent.getComponent() != null &&
                    proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())) {
                    // Our virtual services are represented by ordinary host
                    // proxy services. Android rejects isolated-service instance
                    // names for those stubs, but real provider services (such as
                    // Android WebView's renderer) need the name so the system
                    // can create a separate isolated process for each client.
                    if (args.length > 6
                            && ("bindIsolatedService".equals(method.getName())
                            || "bindServiceInstance".equals(method.getName()))
                            && args[6] instanceof String) {
                        args[6] = null;
                    }
                    int userIdIndex = callingPackageIndex + 1;
                    if (userIdIndex < args.length && args[userIdIndex] instanceof Integer) {
                        int hostUserId = BlackBoxCore.getHostUserId();
                        int requestedUserId = (Integer) args[userIdIndex];
                        if (hostUserId != 0 && (requestedUserId == 0 || requestedUserId == -1)) {
                            Slog.d(TAG, "Remapping proxy service bind user " + requestedUserId
                                    + " to host profile user " + hostUserId);
                            args[userIdIndex] = hostUserId;
                        }
                    } else {
                        Slog.w(TAG, "Could not identify host user argument for " + method.getName());
                    }
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        int flags = MethodParameterUtils.toInt(args[flagsIndex]);
                        flags &= ~Context.BIND_EXTERNAL_SERVICE;
                        args[flagsIndex] = flags;
                    }
                }
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();

                if (proxyIntent != null) {
                    args[2] = proxyIntent;
                    return method.invoke(who, args);
                }
                if (resolveInfo != null) {
                    // 0.2.6 round 3 (CI run 50906854321, API 33: 128 x "Unknown calling package"
                    // = 128 x system AppOps "Bad call made by uid <real GMS>. Package <copy pkg>
                    // does not belong to uid <host>"): the service lives in a copy, but the engine
                    // could not start its process (crash-loop BACKOFF, "Unable to create ...").
                    // Until now the call then went on to the real system with the copy's intent,
                    // i.e. the copy was bound to the PHONE's Google Play services, which refused
                    // the copy's package. The bind now fails like an unavailable service.
                    Slog.w(TAG, "MultiCloneBind REFUSED " + intent + ": the copy's service could not be started");
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class || rt == Boolean.class) return false;
                    if (rt == long.class || rt == Long.class) return 0L;
                    return 0;
                }
            }
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            Throwable failure = cause != null ? cause : e;
            Slog.e(TAG, "BindServiceCommon: Host ActivityManager bind failed", failure);
            throw failure;
        } catch (Exception e) {
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
            return method.invoke(who, args);
        }
    }

    private static int getFlagsIndex(Object[] args) {
        
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }
    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                args[0] = delegate;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningAppProcesses == null) {
                return new ArrayList<>();
            }
            return runningAppProcesses.mAppProcessInfoList;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);

            int hostUserId = BlackBoxCore.getHostUserId();
            if (hostUserId != 0 && args.length > 0 && args[args.length - 1] instanceof Integer) {
                int userId = (int) args[args.length - 1];
                if (userId == 0 || userId == -1) {
                    args[args.length - 1] = hostUserId;
                }
            }

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        Intent shadow = new Intent();
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                        intents[i] = shadow;
                        break;
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getPackageForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getUidForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int hostUserId = BlackBoxCore.getHostUserId();
            if (hostUserId != 0 && args != null && args.length > 0) {
                int lastIndex = args.length - 1;
                if (args[lastIndex] instanceof Integer) {
                    int userId = (int) args[lastIndex];
                    if (userId == 0) {
                        args[lastIndex] = hostUserId;
                    }
                }
            }

            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            Intent proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            if (proxyIntent != null) {
                proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            return method.invoke(who, args);
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    
    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    
    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);

            int hostUserId = BlackBoxCore.getHostUserId();
            int userIdIndex = getUserIdIndex();
            if (hostUserId != 0 && userIdIndex >= 0 && userIdIndex < args.length && args[userIdIndex] instanceof Integer) {
                int userId = (int) args[userIdIndex];
                if (userId == 0 || userId == -1) {
                    args[userIdIndex] = hostUserId;
                }
            }

            int receiverIndex = getReceiverIndex();
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            
            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }

        public int getUserIdIndex() {
            return getPermissionIndex() + 1;
        }
    }

    
    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            int permissionIndex = 4;
            
            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }

            int hostUserId = BlackBoxCore.getHostUserId();
            int userIdIndex = permissionIndex + 1;
            if (hostUserId != 0 && userIdIndex < args.length && args[userIdIndex] instanceof Integer) {
                int userId = (int) args[userIdIndex];
                if (userId == 0 || userId == -1) {
                    args[userIdIndex] = hostUserId;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        /** ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE (API 34 constant, valid as a value earlier). */
        private static final int FGS_TYPE_SPECIAL_USE = 0x40000000;
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            // The service runs in a proxy stub declared with foregroundServiceType="specialUse".
            // Android 14+ (targetSdk >= 34) rejects a foreground service whose type is 0 or not
            // declared in the manifest, so report the stub's type while a notification is shown.
            boolean hasNotification = false;
            for (Object a : args) {
                if (a instanceof android.app.Notification) {
                    hasNotification = true;
                    break;
                }
            }
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = (android.os.Build.VERSION.SDK_INT >= 29 && hasNotification)
                            ? FGS_TYPE_SPECIAL_USE
                            : 0;
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("updateServiceGroup")
    public static class UpdateServiceGroup extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Virtual service bindings are tracked by BlackBox, not the host AMS.
            // Forwarding host-side group updates can fail with
            // "Could not find connection for BinderProxy" on Android 16.
            return null;
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethods({"checkPermission", "checkPermissionForDevice"})
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            // 0.2.6 round 2: a copy's uid (also another copy's, e.g. GMS checking its caller)
            // is asked about as the host uid (HostIdentity.permissionCheckUid).
            // (permission, pid, uid[, deviceId]): the uid is always the third argument
            if (args != null && args.length >= 3 && args[2] instanceof Integer
                    && BActivityThread.getAppConfig() != null) {
                args[2] = top.niunaijun.blackbox.utils.HostIdentity.permissionCheckUid((Integer) args[2],
                        BlackBoxCore.getHostUid(), BActivityThread.getBAppId(),
                        top.niunaijun.blackbox.utils.HostIdentity.RUNTIME_UIDS);
            }
            String permission = (String) args[0];
            if (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            return method.invoke(who, args);
        }
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
                return true;
        }
        return false;
    }

    
    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    /**
     * 0.2.6 round 3 (CI run 50914963812, API 34-37 system AppOps: "Bad call made by uid <host>.
     * Package com.google.android.gms does not belong to uid <host>" from
     * ActivityManagerService.registerUidObserverForUids -> hasUsageStatsPermission): the calling
     * package of a copy reached the real ActivityManager. The host package is named instead.
     */
    @ProxyMethod("registerUidObserverForUids")
    public static class registerUidObserverForUids extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceAllAppPkg(args);
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof SecurityException) return null;
                throw e.getCause() != null ? e.getCause() : e;
            }
        }
    }

    /** 0.2.6 round 3 (CI API 33: same AppOps line from ActivityManagerService.getPackageProcessState). */
    @ProxyMethod("getPackageProcessState")
    public static class getPackageProcessState extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceAllAppPkg(args);
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof SecurityException) {
                    return 20; // ActivityManager.PROCESS_STATE_NONEXISTENT
                }
                throw e.getCause() != null ? e.getCause() : e;
            }
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
