package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.BluetoothRefusal;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.12: Bluetooth in copies ("Calling uid: &lt;host&gt; doesn't match source uid" from
 * IBluetooth.getBondedDevices, Google Play services DckInitIntentOperation, GMS smoke API 35/36).
 *
 * BluetoothAdapter gets its IBluetooth from IBluetoothManager.registerAdapter ("bluetooth_manager"),
 * an IBluetooth on API 33/34 and an IBinder on API 35+. The manager service is replaced in the
 * service cache like other services, and the IBluetooth it hands out is wrapped
 * ({@link BluetoothService}): every call goes through ClassInvocationStub, so each AttributionSource
 * names the host package and uid (HostIdentity), and a refused call that answers with a device list
 * gets an empty list ({@link BluetoothRefusal}). A device without Bluetooth installs nothing.
 *
 * Not covered: an IBluetooth delivered later through IBluetoothManagerCallback.onBluetoothServiceUp
 * (Bluetooth switched on while the copy runs) is not wrapped.
 */
public class IBluetoothManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IBluetoothManagerProxy";
    static final String SERVICE = "bluetooth_manager";
    static final String MANAGER_STUB = "android.bluetooth.IBluetoothManager$Stub";
    static final String BLUETOOTH_STUB = "android.bluetooth.IBluetooth$Stub";

    public IBluetoothManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected Object getWho() {
        return asInterface(MANAGER_STUB, BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    static Object asInterface(String stub, IBinder b) {
        if (b == null) return null;
        try {
            return Class.forName(stub).getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable t) {
            Slog.w(TAG, "no " + stub + ": " + t);
            return null;
        }
    }

    /** IBluetooth registerAdapter(callback) (API 33/34) / IBinder registerAdapter(callback) (35+). */
    @ProxyMethod("registerAdapter")
    public static class RegisterAdapter extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result;
            try {
                result = method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
            return wrap(result);
        }
    }

    static Object wrap(Object result) {
        try {
            switch (BluetoothRefusal.shapeOf(result, result instanceof IBinder)) {
                case BINDER: {
                    BluetoothService s = new BluetoothService((IBinder) result);
                    s.injectHook();
                    return s.ready() ? s : result;
                }
                case INTERFACE: {
                    BluetoothService s = new BluetoothService(((IInterface) result).asBinder());
                    s.injectHook();
                    return s.ready() ? s.proxy() : result;
                }
                default:
                    return result;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "IBluetooth not wrapped: " + t);
            return result;
        }
    }

    /** The copy's IBluetooth: host identity on every call, empty device list on refusal. */
    static class BluetoothService extends BinderInvocationStub {
        private final IBinder mBinder;

        BluetoothService(IBinder binder) {
            super(binder);
            mBinder = binder;
        }

        boolean ready() {
            return getProxyInvocation() != null;
        }

        Object proxy() {
            return getProxyInvocation();
        }

        @Override
        protected Object getWho() {
            return asInterface(BLUETOOTH_STUB, mBinder);
        }

        @Override
        protected void inject(Object baseInvocation, Object proxyInvocation) {
            // Handed out by registerAdapter only; not a ServiceManager entry.
        }

        @Override
        public boolean isBadEnv() {
            return false;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                return super.invoke(proxy, method, args);
            } catch (Throwable t) {
                Object answer = BluetoothRefusal.answer(method.getName(), method.getReturnType(), t);
                if (answer == BluetoothRefusal.RETHROW) throw t;
                Slog.w(TAG, "IBluetooth." + method.getName() + " refused (" + t.getMessage() + "), empty answer");
                return answer;
            }
        }
    }
}
