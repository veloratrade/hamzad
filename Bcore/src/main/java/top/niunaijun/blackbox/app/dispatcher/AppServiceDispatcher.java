package top.niunaijun.blackbox.app.dispatcher;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.ServiceRecord;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;
import top.niunaijun.blackbox.utils.ServiceInstanceKey;
import top.niunaijun.blackbox.utils.ServiceUnbindPlan;

import static android.app.Service.START_NOT_STICKY;



public class AppServiceDispatcher {
    public static final String TAG = "AppServiceDispatcher";

    private static final AppServiceDispatcher sServiceDispatcher = new AppServiceDispatcher();

    // One Service object per component per process (Android semantics), see
    // ServiceInstanceKey. Was keyed by Intent.FilterComparison, which created a second
    // object (second onCreate) for every differently-shaped Intent to the same component.
    private final Map<String, ServiceRecord> mService = new ConcurrentHashMap<>();
    // Intents seen per component, for lookups by an Intent without an explicit component.
    private final Map<Intent.FilterComparison, String> mIntentKeys = new ConcurrentHashMap<>();

    public static AppServiceDispatcher get() {
        return sServiceDispatcher;
    }

    private final Handler mHandler = BlackBoxCore.get().getHandler();

    public IBinder onBind(Intent proxyIntent) {
        ProxyServiceRecord serviceRecord = ProxyServiceRecord.create(proxyIntent);
        Intent intent = serviceRecord.mServiceIntent;
        ServiceInfo serviceInfo = serviceRecord.mServiceInfo;

        if (intent == null || serviceInfo == null)
            return null;



        Service service = getOrCreateService(serviceRecord);
        if (service == null)
            return null;
        intent.setExtrasClassLoader(service.getClassLoader());

        ServiceRecord record = recordFor(serviceRecord);
        if (record == null)
            return null;
        record.incrementAndGetBindCount(intent);
        if (record.hasBinder(intent)) {
            if (record.isRebind()) {
                service.onRebind(intent);
                record.setRebind(false);
            }
            return record.getBinder(intent);
        }

        try {
            IBinder iBinder = service.onBind(intent);
            record.addBinder(intent, iBinder);
            return iBinder;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    public int onStartCommand(Intent proxyIntent, int flags, int startId) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return START_NOT_STICKY;
        }


        Service service = getOrCreateService(stubRecord);
        if (service == null)
            return START_NOT_STICKY;
        stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());
        ServiceRecord record = recordFor(stubRecord);
        if (record != null)
            record.setStartId(stubRecord.mStartId);
        try {
            int i = service.onStartCommand(stubRecord.mServiceIntent, flags, stubRecord.mStartId);
            BlackBoxCore.getBActivityManager().onStartCommand(proxyIntent, stubRecord.mUserId);
            return i;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return START_NOT_STICKY;
    }

    public void onDestroy() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onDestroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        mService.clear();
        mIntentKeys.clear();

    }

    public void onConfigurationChanged(Configuration newConfig) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onConfigurationChanged(newConfig);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onLowMemory() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onLowMemory();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onTrimMemory(int level) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onTrimMemory(level);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        
    }

    public boolean onUnbind(Intent proxyIntent) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return false;
        }
        Intent intent = stubRecord.mServiceIntent;

        try {
            UnbindRecord unbindRecord = BlackBoxCore.getBActivityManager().onServiceUnbind(proxyIntent, BlackBoxCore.getUserId());
            if (unbindRecord == null)
                return false;

            // Never create a Service object to unbind it (see ServiceUnbindPlan).
            ServiceRecord record = recordFor(stubRecord);
            Service service = record == null ? null : record.getService();
            if (service == null) {
                ServiceUnbindPlan.Action none = ServiceUnbindPlan.decide(false, unbindRecord.getStartId(), false, true);
                if (none == ServiceUnbindPlan.Action.NO_INSTANCE_REPORT_DESTROY) {
                    BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, BlackBoxCore.getUserId());
                }
                return false;
            }

            stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());

            boolean lastForIntent = record.decreaseConnectionCount(intent);
            // Never destroy the component's single Service object while another Intent is
            // still bound to it.
            ServiceUnbindPlan.Action action = ServiceUnbindPlan.decide(true, unbindRecord.getStartId(),
                    record.hasActiveBindings(), lastForIntent);
            if (action != ServiceUnbindPlan.Action.NOTHING) {
                boolean b = service.onUnbind(intent);
                if (action == ServiceUnbindPlan.Action.UNBIND_AND_DESTROY) {
                    service.onDestroy();
                    BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, BlackBoxCore.getUserId());
                    removeRecord(keyFor(stubRecord));
                }
                record.setRebind(true);

            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return false;
    }

    public IBinder peekService(Intent intent) {
        ServiceRecord record = findRecord(intent);
        if (record == null) {
            return null;
        }
        return record.getBinder(intent);
    }

    public void stopService(Intent intent) {
        if (intent == null)
            return;
        ServiceRecord record = findRecord(intent);
        if (record == null)
            return;
        if (record.getService() != null) {
            // Bound through another Intent: stays alive, like Android (stopService only
            // ends the started state; a bound service is destroyed once it is unbound).
            boolean destroy = record.getStartId() > 0 && !record.hasActiveBindings();
            try {
                if (destroy) {
                    mHandler.post(() -> record.getService().onDestroy());
                    BlackBoxCore.getBActivityManager().onServiceDestroy(intent, BlackBoxCore.getUserId());
                    removeRecord(keyFor(intent));
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    private static String componentKey(ServiceInfo serviceInfo, Intent intent) {
        if (serviceInfo != null) {
            String key = ServiceInstanceKey.of(serviceInfo.packageName, serviceInfo.name, null);
            if (key != null)
                return key;
        }
        ComponentName component = intent == null ? null : intent.getComponent();
        return component == null ? null
                : ServiceInstanceKey.of(component.getPackageName(), component.getClassName(), null);
    }

    private String keyFor(ProxyServiceRecord proxyServiceRecord) {
        String key = componentKey(proxyServiceRecord.mServiceInfo, proxyServiceRecord.mServiceIntent);
        return key != null ? key : keyFor(proxyServiceRecord.mServiceIntent);
    }

    private String keyFor(Intent intent) {
        if (intent == null)
            return null;
        String key = componentKey(null, intent);
        if (key != null)
            return key;
        return mIntentKeys.get(new Intent.FilterComparison(intent));
    }

    private ServiceRecord recordFor(ProxyServiceRecord proxyServiceRecord) {
        String key = keyFor(proxyServiceRecord);
        return key == null ? null : mService.get(key);
    }

    private ServiceRecord findRecord(Intent intent) {
        String key = keyFor(intent);
        return key == null ? null : mService.get(key);
    }

    private void removeRecord(String key) {
        if (key == null)
            return;
        mService.remove(key);
        mIntentKeys.values().removeIf(key::equals);
    }

    private Service getOrCreateService(ProxyServiceRecord proxyServiceRecord) {
        Intent intent = proxyServiceRecord.mServiceIntent;
        ServiceInfo serviceInfo = proxyServiceRecord.mServiceInfo;
        IBinder token = proxyServiceRecord.mToken;

        String key = componentKey(serviceInfo, intent);
        if (key == null)
            key = ServiceInstanceKey.of(null, null, String.valueOf(new Intent.FilterComparison(intent).hashCode()));
        if (intent != null)
            mIntentKeys.put(new Intent.FilterComparison(intent), key);

        ServiceRecord record = mService.get(key);
        if (record != null && record.getService() != null) {
            return record.getService();
        }
        Service service = BlackBoxCore.currentActivityThread().createService(serviceInfo, token, proxyServiceRecord.mUserId);
        if (service == null)
            return null;
        record = new ServiceRecord();
        record.setService(service);
        mService.put(key, record);
        return service;
    }
}
