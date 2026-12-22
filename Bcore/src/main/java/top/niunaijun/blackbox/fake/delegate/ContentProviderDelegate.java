package top.niunaijun.blackbox.fake.delegate;

import android.net.Uri;
import android.os.Build;
import android.os.IInterface;
import android.text.TextUtils;
import android.util.ArrayMap;

import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Set;

import black.android.app.BRActivityThread;
import black.android.app.BRActivityThreadProviderClientRecordP;
import black.android.app.BRIActivityManagerContentProviderHolder;
import black.android.content.BRContentProviderHolderOreo;
import black.android.providers.BRSettingsContentProviderHolder;
import black.android.providers.BRSettingsGlobal;
import black.android.providers.BRSettingsNameValueCache;
import black.android.providers.BRSettingsNameValueCacheOreo;
import black.android.providers.BRSettingsSecure;
import black.android.providers.BRSettingsSystem;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.fake.service.context.providers.SystemProviderStub;
import top.niunaijun.blackbox.fake.service.context.providers.VirtualMediaProviderStub;
import top.niunaijun.blackbox.utils.ProviderPublishWait;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class ContentProviderDelegate {
    public static final String TAG = "ContentProviderDelegate";
    private static Set<String> sInjected = new HashSet<>();

    private static String resolveCallerPackage() {
        try {
            String appPackageName = BActivityThread.getAppPackageName();
            if (!TextUtils.isEmpty(appPackageName)) {
                return appPackageName;
            }
        } catch (Throwable ignored) {
        }
        return BlackBoxCore.getHostPkg();
    }

    private static String resolveProviderCallerPackage(String auth) {
        if ("settings".equals(auth)) {
            return BlackBoxCore.getHostPkg();
        }
        return resolveCallerPackage();
    }

    private static IInterface wrapProvider(IInterface provider, String auth) {
        String callerPackage = resolveProviderCallerPackage(auth);
        switch (auth) {
            case "media":
                return new VirtualMediaProviderStub().wrapper(provider, callerPackage);
            case "telephony":
                return new SystemProviderStub().wrapper(provider, callerPackage);
            case "settings":
                return new SystemProviderStub().wrapper(provider, callerPackage, true);
            default:
                return new ContentProviderStub().wrapper(provider, callerPackage);
        }
    }

    public static void update(Object holder, String auth) {
        update(holder, auth, -1);
    }

    /**
     * userId: the user the copy asked the provider for (ActivityThread's ProviderKey), -1 when
     * unknown. 0.2.10: an empty holder (provider process still starting, Android 12+) is not
     * wrapped as such; the provider published later is (ProviderPublishWait).
     */
    public static void update(Object holder, String auth, int userId) {
        if (holder == null) return;
        IInterface iInterface;
        if (BuildCompat.isOreo()) {
            iInterface = BRContentProviderHolderOreo.get(holder).provider();
        } else {
            iInterface = BRIActivityManagerContentProviderHolder.get(holder).provider();
        }

        if (iInterface == null) {
            if (BuildCompat.isS() && userId >= 0
                    && ProviderPublishWait.needsWait(true, ProviderPublishWait.booleanField(holder, "mLocal"))) {
                Object key = ProviderPublishWait.providerKey(BlackBoxCore.mainThread(), auth, userId);
                Object published = ProviderPublishWait.awaitHolder(key, ProviderPublishWait.TIMEOUT_MS);
                if (published != null && published != holder) {
                    update(published, auth, -1);
                    Slog.d(TAG, "wrapped provider published later: " + auth);
                } else {
                    Slog.w(TAG, "provider not published in time, left to the system: " + auth);
                }
            }
            return;
        }
        if (iInterface instanceof Proxy)
            return;
        IInterface bContentProvider = wrapProvider(iInterface, auth);
        if (BuildCompat.isOreo()) {
            BRContentProviderHolderOreo.get(holder)._set_provider(bContentProvider);
        } else {
            BRIActivityManagerContentProviderHolder.get(holder)._set_provider(bContentProvider);
        }
    }

    public static void init() {
        clearSettingProvider();

        BlackBoxCore.getContext().getContentResolver().call(Uri.parse("content://settings"), "", null, null);
        Object activityThread = BlackBoxCore.mainThread();
        ArrayMap<Object, Object> map = (ArrayMap<Object, Object>) BRActivityThread.get(activityThread).mProviderMap();

        for (Object value : map.values()) {
            String[] mNames = BRActivityThreadProviderClientRecordP.get(value).mNames();
            if (mNames == null || mNames.length <= 0) {
                continue;
            }
            String providerName = mNames[0];
            if (!sInjected.contains(providerName)) {
                sInjected.add(providerName);
                final IInterface iInterface = BRActivityThreadProviderClientRecordP.get(value).mProvider();
                BRActivityThreadProviderClientRecordP.get(value)._set_mProvider(
                        wrapProvider(iInterface, providerName));
                BRActivityThreadProviderClientRecordP.get(value)._set_mNames(new String[]{providerName});
            }
        }
    }

    public static void clearSettingProvider() {
        Object cache;
        cache = BRSettingsSystem.get().sNameValueCache();
        if (cache != null) {
            clearContentProvider(cache);
        }
        cache = BRSettingsSecure.get().sNameValueCache();
        if (cache != null) {
            clearContentProvider(cache);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && BRSettingsGlobal.getRealClass() != null) {
            cache = BRSettingsGlobal.get().sNameValueCache();
            if (cache != null) {
                clearContentProvider(cache);
            }
        }
    }

    private static void clearContentProvider(Object cache) {
        if (BuildCompat.isOreo()) {
            Object holder = BRSettingsNameValueCacheOreo.get(cache).mProviderHolder();
            if (holder != null) {
                BRSettingsContentProviderHolder.get(holder)._set_mContentProvider(null);
            }
        } else {
            BRSettingsNameValueCache.get(cache)._set_mContentProvider(null);
        }
    }
}
