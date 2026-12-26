package top.niunaijun.blackbox.fake.frameworks;

import android.os.IBinder;
import android.os.Looper;
import android.os.IInterface;
import android.util.Log;

import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Reflector;


public abstract class BlackManager<Service extends IInterface> {
    public static final String TAG = "BlackManager";

    private Service mService;
    private final AtomicBoolean mServiceCreationFailed = new AtomicBoolean(false);
    private long mLastRetryTime = 0;
    private long mLastServiceCreationTime = 0;
    private static final long RETRY_TIMEOUT_MS = 2000; 
    private static final long MIN_SERVICE_CREATION_INTERVAL_MS = 50; 
    
    
    private static final AtomicInteger globalServiceFailureCount = new AtomicInteger(0);
    private static final long GLOBAL_FAILURE_RESET_INTERVAL_MS = 30000;
    private static long lastGlobalFailureReset = 0;
    // 0.2.22 circuit breaker: when the :black engine is dying/dead, every manager used to
    // retry binder creation independently, piling synchronous Binder traffic onto a dead
    // server (ANR reports). After CIRCUIT_FAILURE_THRESHOLD failures inside the reset
    // window, getService() fails fast (null) for CIRCUIT_OPEN_MS; callers already handle
    // a null service. A successful creation closes the circuit.
    private static final int CIRCUIT_FAILURE_THRESHOLD = 5;
    private static final long CIRCUIT_OPEN_MS = 5000;
    private static volatile long circuitOpenUntil = 0;

    private static boolean circuitOpen() {
        return System.currentTimeMillis() < circuitOpenUntil;
    }

    private static void noteGlobalFailure() {
        long now = System.currentTimeMillis();
        synchronized (BlackManager.class) {
            if (now - lastGlobalFailureReset > GLOBAL_FAILURE_RESET_INTERVAL_MS) {
                lastGlobalFailureReset = now;
                globalServiceFailureCount.set(0);
            }
            if (globalServiceFailureCount.incrementAndGet() >= CIRCUIT_FAILURE_THRESHOLD) {
                circuitOpenUntil = now + CIRCUIT_OPEN_MS;
                globalServiceFailureCount.set(0);
                lastGlobalFailureReset = now;
                Log.w(TAG, "engine service circuit open for " + CIRCUIT_OPEN_MS + "ms (fail-fast)");
            }
        }
    }

    private static void noteGlobalSuccess() {
        globalServiceFailureCount.set(0);
        circuitOpenUntil = 0;
    }

    // MultiClone: every manager registers itself so the main process can drop all cached
    // server binders at once when the engine server stops answering (see clearAllServiceCaches).
    private static final Set<BlackManager<?>> sAllManagers =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    protected BlackManager() {
        sAllManagers.add(this);
    }

    /** Drops every manager's cached server binder and failure back-off (MultiClone recovery). */
    public static void clearAllServiceCaches() {
        List<BlackManager<?>> all;
        synchronized (sAllManagers) {
            all = new ArrayList<>(sAllManagers);
        }
        for (BlackManager<?> m : all) {
            m.clearServiceCache();
        }
    }

    protected abstract String getServiceName();

    public Service getService() {
        if (mService == null && circuitOpen()) {
            return null; // fail fast while the engine is down; recovery rebinds separately
        }

        if (mServiceCreationFailed.get()) {
            long currentTime = System.currentTimeMillis();
            if (currentTime - mLastRetryTime < RETRY_TIMEOUT_MS) {
                Log.d(TAG, "Skipping service creation for " + getServiceName() + " due to recent failure");
                return null;
            }
            
            mServiceCreationFailed.set(false);
        }

        if (mService != null && mService.asBinder().isBinderAlive()
                && (Looper.myLooper() == Looper.getMainLooper() || mService.asBinder().pingBinder())) {
            // 0.2.22: pingBinder() is a synchronous Binder round-trip; on a copy's main
            // thread it ANR'd when the engine was busy/dead (#7/#8). Death recipient +
            // isBinderAlive are enough on the main thread; real call failure clears cache.
            return mService;
        }

        
        long currentTime = System.currentTimeMillis();
        if (currentTime - mLastServiceCreationTime < MIN_SERVICE_CREATION_INTERVAL_MS) {
            Log.d(TAG, "Rate limiting service creation for " + getServiceName());
            return mService; 
        }

        try {
            IBinder binder = BlackBoxCore.get().getService(getServiceName());
            if (binder == null) {
                Log.w(TAG, "Failed to get binder for service: " + getServiceName());
                markServiceCreationFailed();
                return null;
            }
            
            
            if (!binder.isBinderAlive()) {
                Log.w(TAG, "Binder is not alive for service: " + getServiceName());
                markServiceCreationFailed();
                return null;
            }
            
            String stubClassName = getTClass().getName() + "$Stub";
            Log.d(TAG, "Creating service for: " + stubClassName);
            
            mService = Reflector.on(stubClassName).method("asInterface", IBinder.class)
                    .call(binder);
            
            if (mService != null) {
                
                try {
                    if (!mService.asBinder().isBinderAlive()) {
                        Log.w(TAG, "Service binder is not alive after creation: " + getServiceName());
                        mService = null;
                        markServiceCreationFailed();
                        return null;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error checking service binder health: " + getServiceName(), e);
                    mService = null;
                    markServiceCreationFailed();
                    return null;
                }
                
                final Service serviceRef = mService; 
                try {
                    serviceRef.asBinder().linkToDeath(new IBinder.DeathRecipient() {
                        @Override
                        public void binderDied() {
                            try {
                                if (serviceRef != null && serviceRef.asBinder() != null) {
                                    serviceRef.asBinder().unlinkToDeath(this, 0);
                                }
                            } catch (Exception e) {
                                Log.w(TAG, "Error unlinking death recipient for " + getServiceName(), e);
                            }
                            mService = null;
                            Log.w(TAG, "Service died: " + getServiceName());
                        }
                    }, 0);
                } catch (Exception e) {
                    Log.w(TAG, "Error linking death recipient for " + getServiceName(), e);
                    
                }
                
                Log.d(TAG, "Successfully created service: " + getServiceName());
                mServiceCreationFailed.set(false);
                mLastServiceCreationTime = currentTime;
                noteGlobalSuccess();
            } else {
                Log.w(TAG, "Failed to create service instance for: " + getServiceName());
                markServiceCreationFailed();
            }
            
            return mService;
        } catch (Throwable e) {
            Log.e(TAG, "Error creating service for " + getServiceName(), e);
            markServiceCreationFailed();
            return null;
        }
    }

    private void markServiceCreationFailed() {
        mServiceCreationFailed.set(true);
        mLastRetryTime = System.currentTimeMillis();
        noteGlobalFailure();
    }
    
    
    public void clearServiceCache() {
        mService = null;
        mServiceCreationFailed.set(false);
        mLastRetryTime = 0;
        mLastServiceCreationTime = 0;
        Log.d(TAG, "Cleared service cache for " + getServiceName());
    }
    
    
    public boolean isServiceHealthy() {
        if (mService == null) {
            return false;
        }
        try {
            return mService.asBinder().isBinderAlive()
                    && (Looper.myLooper() == Looper.getMainLooper() || mService.asBinder().pingBinder());
        } catch (Exception e) {
            Log.w(TAG, "Service health check failed for " + getServiceName(), e);
            return false;
        }
    }

    private Class<Service> getTClass() {
        return (Class<Service>) ((ParameterizedType) getClass().getGenericSuperclass()).getActualTypeArguments()[0];
    }
}
