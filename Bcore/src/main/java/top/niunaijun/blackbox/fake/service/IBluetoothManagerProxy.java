package top.niunaijun.blackbox.fake.service;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Map;
import java.util.WeakHashMap;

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
 * 0.2.13: the copy's IBluetoothManagerCallback is registered through a relay
 * ({@link CallbackRelay}), so an IBluetooth delivered later by onBluetoothServiceUp (Bluetooth
 * switched on, or the Bluetooth process restarted, while the copy runs) is wrapped the same way.
 * IBluetoothGatt / IBluetoothScan handed out by getBluetoothGatt / getBluetoothScan are wrapped too.
 * On API 33/34 a device-list call answers through a SynchronousResultReceiver: a refusal sent
 * back that way gives the copy an empty list as well ({@link BluetoothService#viaReceiver}).
 */
public class IBluetoothManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IBluetoothManagerProxy";
    static final String SERVICE = "bluetooth_manager";
    static final String MANAGER_STUB = "android.bluetooth.IBluetoothManager$Stub";
    static final String BLUETOOTH_STUB = "android.bluetooth.IBluetooth$Stub";
    static final String CALLBACK_STUB = "android.bluetooth.IBluetoothManagerCallback$Stub";
    static final String CALLBACK_DESCRIPTOR = "android.bluetooth.IBluetoothManagerCallback";
    /** The copy's callback binder -> the callback interface registered in its place. */
    private static final Map<IBinder, Object> sRelays = new WeakHashMap<>();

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
            if (args != null && args.length > 0) {
                Object relay = relayFor(args[0]);
                if (relay != null) args[0] = relay;
            }
            return wrap(call(who, method, args), BLUETOOTH_STUB);
        }
    }

    /** unregisterAdapter(callback): the system knows the relay, not the copy's own callback. */
    @ProxyMethod("unregisterAdapter")
    public static class UnregisterAdapter extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length > 0 && args[0] instanceof IInterface) {
                synchronized (sRelays) {
                    Object relay = sRelays.remove(((IInterface) args[0]).asBinder());
                    if (relay != null) args[0] = relay;
                }
            }
            return call(who, method, args);
        }
    }

    /** IBluetoothGatt getBluetoothGatt() (API 33 on the manager). */
    @ProxyMethod("getBluetoothGatt")
    public static class GetBluetoothGatt extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return wrap(call(who, method, args), BluetoothRefusal.innerStub(method.getName()));
        }
    }

    static Object call(Object who, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }

    /** The callback interface to register instead of the copy's [callback], or null (keep it). */
    static Object relayFor(Object callback) {
        if (!(callback instanceof IInterface)) return null;
        try {
            IBinder own = ((IInterface) callback).asBinder();
            if (own == null) return null;
            synchronized (sRelays) {
                Object known = sRelays.get(own);
                if (known != null) return known;
                Object relay = asInterface(CALLBACK_STUB, new CallbackRelay(callback, own, upCode()));
                if (relay != null) sRelays.put(own, relay);
                return relay;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "callback not relayed: " + t);
            return null;
        }
    }

    static int upCode() {
        Integer code = null;
        try {
            Field f = Class.forName(CALLBACK_STUB).getDeclaredField("TRANSACTION_onBluetoothServiceUp");
            f.setAccessible(true);
            code = f.getInt(null);
        } catch (Throwable ignored) {
        }
        return BluetoothRefusal.relayCode(code);
    }

    /**
     * Stands in for the copy's IBluetoothManagerCallback at the Bluetooth manager. Every call is
     * passed to the copy's callback unchanged, except onBluetoothServiceUp: its IBluetooth is
     * wrapped first (host identity, empty list on refusal).
     */
    static final class CallbackRelay extends Binder {
        private final Object mCallback;
        private final IBinder mTarget;
        private final int mUpCode;

        CallbackRelay(Object callback, IBinder target, int upCode) {
            mCallback = callback;
            mTarget = target;
            mUpCode = upCode;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == mUpCode) {
                try {
                    data.enforceInterface(CALLBACK_DESCRIPTOR);
                    if (deliverUp(data.readStrongBinder())) return true;
                } catch (Throwable t) {
                    Slog.w(TAG, "onBluetoothServiceUp not wrapped: " + t);
                }
            }
            return mTarget.transact(code, data, reply, flags);
        }

        private boolean deliverUp(IBinder service) {
            if (service == null) return false;
            Method up = null;
            for (Class<?> c = mCallback.getClass(); c != null && up == null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if ("onBluetoothServiceUp".equals(m.getName()) && m.getParameterTypes().length == 1) {
                        up = m;
                        break;
                    }
                }
            }
            if (up == null) return false;
            Class<?> type = up.getParameterTypes()[0];
            Object arg;
            switch (BluetoothRefusal.upShape(type)) {
                case BINDER:
                    arg = wrap(service, BLUETOOTH_STUB);
                    break;
                case INTERFACE:
                    arg = wrap(asInterface(BLUETOOTH_STUB, service), BLUETOOTH_STUB);
                    break;
                default:
                    return false;
            }
            if (!type.isInstance(arg)) return false;
            try {
                up.setAccessible(true);
                up.invoke(mCallback, arg);
            } catch (InvocationTargetException e) {
                Slog.w(TAG, "onBluetoothServiceUp: " + e.getCause());
            } catch (Throwable t) {
                return false;
            }
            return true;
        }
    }

    static Object wrap(Object result, String stub) {
        if (stub == null) return result;
        try {
            switch (BluetoothRefusal.shapeOf(result, result instanceof IBinder)) {
                case BINDER: {
                    BluetoothService s = new BluetoothService((IBinder) result, stub);
                    s.injectHook();
                    return s.ready() ? s : result;
                }
                case INTERFACE: {
                    BluetoothService s = new BluetoothService(((IInterface) result).asBinder(), stub);
                    s.injectHook();
                    return s.ready() ? s.proxy() : result;
                }
                default:
                    return result;
            }
        } catch (Throwable t) {
            Slog.w(TAG, stub + " not wrapped: " + t);
            return result;
        }
    }

    /** The copy's IBluetooth (or IBluetoothGatt / IBluetoothScan): host identity on every call, empty device list on refusal. */
    static class BluetoothService extends BinderInvocationStub {
        private final IBinder mBinder;
        private final String mStub;

        BluetoothService(IBinder binder, String stub) {
            super(binder);
            mBinder = binder;
            mStub = stub;
        }

        boolean ready() {
            return getProxyInvocation() != null;
        }

        Object proxy() {
            return getProxyInvocation();
        }

        @Override
        protected Object getWho() {
            return asInterface(mStub, mBinder);
        }

        @Override
        protected void inject(Object baseInvocation, Object proxyInvocation) {
            // Handed out by the Bluetooth manager / IBluetooth only; not a ServiceManager entry.
        }

        @Override
        public boolean isBadEnv() {
            return false;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result;
            try {
                ReceiverPlan plan = ReceiverPlan.of(method, args);
                result = super.invoke(proxy, method, plan == null ? args : plan.callArgs);
                if (plan != null) plan.deliver(method.getName());
            } catch (Throwable t) {
                Object answer = BluetoothRefusal.answer(method.getName(), method.getReturnType(), t);
                if (answer == BluetoothRefusal.RETHROW) throw t;
                Slog.w(TAG, mStub + "." + method.getName() + " refused (" + t.getMessage() + "), empty answer");
                return answer;
            }
            return wrap(result, BluetoothRefusal.innerStub(method.getName()));
        }
    }

    /**
     * API 33/34: void getBondedDevices(source, SynchronousResultReceiver) and the like answer
     * through the receiver, so a refusal never reaches {@link BluetoothService#invoke} as an
     * exception. The call gets a receiver of our own; its answer is handed to the copy's receiver,
     * with an empty list in place of a refusal. Used only when every member it needs was found
     * beforehand, so the copy's receiver is always answered when ours is.
     */
    static final class ReceiverPlan {
        final Object[] callArgs;
        private final Object mOwn;
        private final Object mCopy;
        private final Method mAwait;
        private final Method mGetValue;
        private final Method mSend;
        private final Method mPropagate;

        private ReceiverPlan(Object[] callArgs, Object own, Object copy, Method await, Method getValue, Method send, Method propagate) {
            this.callArgs = callArgs;
            mOwn = own;
            mCopy = copy;
            mAwait = await;
            mGetValue = getValue;
            mSend = send;
            mPropagate = propagate;
        }

        static ReceiverPlan of(Method method, Object[] args) {
            if (args == null || method.getReturnType() != void.class) return null;
            if (!BluetoothRefusal.isDeviceListMethod(method.getName())) return null;
            Class<?>[] types = method.getParameterTypes();
            int i = BluetoothRefusal.receiverIndex(types);
            if (i < 0 || i >= args.length || args[i] == null) return null;
            try {
                Class<?> type = types[i];
                Method await = type.getMethod("awaitResultNoInterrupt", Duration.class);
                Method getValue = await.getReturnType().getMethod("getValue", Object.class);
                Method send = args[i].getClass().getMethod("send", Object.class);
                Method propagate = args[i].getClass().getMethod("propagateException", RuntimeException.class);
                for (Method m : new Method[]{await, getValue, send, propagate}) m.setAccessible(true);
                Object own = newReceiver(type);
                if (own == null) return null;
                Object[] copy = args.clone();
                copy[i] = own;
                return new ReceiverPlan(copy, own, args[i], await, getValue, send, propagate);
            } catch (Throwable t) {
                return null;
            }
        }

        private static Object newReceiver(Class<?> type) {
            try {
                java.lang.reflect.Constructor<?> c = type.getDeclaredConstructor();
                c.setAccessible(true);
                return c.newInstance();
            } catch (Throwable ignored) {
            }
            try {
                Method get = type.getMethod("get");
                get.setAccessible(true);
                Object r = get.invoke(null);
                return type.isInstance(r) ? r : null;
            } catch (Throwable t) {
                return null;
            }
        }

        /** Waits for our receiver's answer and hands it to the copy's receiver. */
        void deliver(String name) {
            Object result;
            try {
                result = mAwait.invoke(mOwn, Duration.ofSeconds(5));
            } catch (Throwable t) {
                // No answer in time: the copy's receiver times out as it would have.
                Slog.w(TAG, "IBluetooth." + name + ": no answer (" + t + ")");
                return;
            }
            try {
                Object answer;
                try {
                    answer = mGetValue.invoke(result, (Object) null);
                } catch (InvocationTargetException e) {
                    Throwable failure = e.getCause();
                    answer = BluetoothRefusal.receiverAnswer(name, failure);
                    if (answer == BluetoothRefusal.RETHROW) {
                        mPropagate.invoke(mCopy, failure instanceof RuntimeException
                                ? failure : new RuntimeException(failure));
                        return;
                    }
                    Slog.w(TAG, "IBluetooth." + name + " refused (" + failure.getMessage() + "), empty list");
                }
                mSend.invoke(mCopy, answer);
            } catch (Throwable t) {
                Slog.w(TAG, "IBluetooth." + name + " answer not delivered: " + t);
            }
        }
    }
}
