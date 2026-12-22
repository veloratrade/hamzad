package top.niunaijun.blackbox.fake.service;

import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

import java.lang.reflect.Proxy;
import java.util.Map;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.IInjectHook;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.UnavailableService;

/**
 * 0.2.10 (GMS smoke API 35, Google Play services of a fresh copy died 4 s after start):
 * "NullPointerException: IStatsManagerService.removeConfiguration(long, String) on a null object
 * reference at android.app.StatsManager.removeConfig" from com.google.android.gms.westworld.InitOperation.
 * On the phone Play services is a privileged app allowed to look up "statsmanager"; inside a copy
 * it runs as the host (an ordinary app), the lookup returns null and StatsManager calls through
 * the null. When (and only when) the lookup returns null, the copy gets a stand-in whose every call
 * throws RemoteException, which StatsManager reports as StatsUnavailableException; Play services
 * handles that.
 */
public class UnavailableStatsService implements IInjectHook {
    public static final String TAG = "UnavailableStatsService";
    static final String SERVICE = "statsmanager";
    static final String INTERFACE = "android.os.IStatsManagerService";

    @Override
    public void injectHook() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            Map<String, IBinder> cache = BRServiceManager.get().sCache();
            if (cache == null || cache.get(SERVICE) != null) return;
            if (BRServiceManager.get().getService(SERVICE) != null) return;
            Class<?> itf = Class.forName(INTERFACE);
            Binder binder = new Binder();
            IInterface stand = (IInterface) Proxy.newProxyInstance(itf.getClassLoader(), new Class<?>[]{itf},
                    new UnavailableService(binder, RemoteException.class,
                            () -> new RemoteException("statsmanager is not available to a copy")));
            binder.attachInterface(stand, INTERFACE);
            cache.put(SERVICE, binder);
            Slog.d(TAG, "statsmanager not visible to the copy; stand-in installed");
        } catch (Throwable t) {
            Slog.w(TAG, "no stand-in for statsmanager: " + t);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
