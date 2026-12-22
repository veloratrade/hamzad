package top.niunaijun.blackbox.utils;

import android.os.IBinder;
import android.os.IInterface;

import java.util.ArrayList;
import java.util.Collection;

/**
 * 0.2.12 (GMS smoke API 35/36, Google Play services in a copy died in DckInitIntentOperation):
 * "SecurityException: Calling uid: &lt;host&gt; doesn't match source uid: &lt;gms&gt;" from
 * IBluetooth.getBondedDevices. The IBluetooth binder reaches the copy through
 * IBluetoothManager.registerAdapter, which the engine did not intercept, so its AttributionSource
 * left the copy unchanged. IBluetoothManagerProxy now wraps that binder so every IBluetooth call
 * carries the host identity like other services; if the system still refuses a call that answers
 * with a list of devices, the copy gets an empty list (no bonded / connected devices) instead of
 * an uncaught SecurityException. Everything else is passed on unchanged. Pure, unit-tested.
 *
 * 0.2.13: the same for an IBluetooth that arrives later through
 * IBluetoothManagerCallback.onBluetoothServiceUp ({@link #upShape}, {@link #relayCode}), for the
 * IBluetoothGatt / IBluetoothScan the manager or IBluetooth hands out ({@link #innerStub}; API 33
 * smoke: "Calling uid: &lt;host&gt; doesn't match source uid" in IBluetoothGatt), and for a
 * refusal that API 33/34 report through a SynchronousResultReceiver instead of an exception
 * ({@link #receiverIndex}, {@link #receiverAnswer}).
 */
public final class BluetoothRefusal {
    /** Marker: the original exception is thrown to the caller. */
    public static final Object RETHROW = new Object();

    private BluetoothRefusal() {
    }

    /**
     * What a refused IBluetooth call answers. [returnType] is the AIDL method's return type,
     * [failure] what the real call threw (already unwrapped from InvocationTargetException).
     */
    public static Object answer(String method, Class<?> returnType, Throwable failure) {
        if (!(failure instanceof SecurityException)) return RETHROW;
        if (returnType == null || method == null) return RETHROW;
        if (Collection.class.isAssignableFrom(returnType) && returnType.isAssignableFrom(ArrayList.class)) {
            return new ArrayList<>();
        }
        return RETHROW;
    }

    /** What IBluetoothManager.registerAdapter's result is: an IBinder (API 35+) or an IBluetooth (33/34). */
    public enum Shape { NONE, BINDER, INTERFACE }

    /** [result] is the real registerAdapter result; [isBinder] tells whether it is an IBinder. */
    public static Shape shapeOf(Object result, boolean isBinder) {
        if (result == null) return Shape.NONE;
        return isBinder ? Shape.BINDER : Shape.INTERFACE;
    }

    /** IBinder.FIRST_CALL_TRANSACTION: onBluetoothServiceUp is the first method of IBluetoothManagerCallback on API 33-37. */
    public static final int FIRST_CALL = 1;

    /**
     * The transaction code of IBluetoothManagerCallback.onBluetoothServiceUp: the value read from
     * the framework's Stub when there is one, else the first call.
     */
    public static int relayCode(Integer reflected) {
        return reflected != null && reflected > 0 ? reflected : FIRST_CALL;
    }

    /**
     * How onBluetoothServiceUp takes its service, from its parameter type: an IBinder (API 35+),
     * an IBluetooth interface (33/34), or something not known (NONE: the call is passed on unchanged).
     */
    public static Shape upShape(Class<?> paramType) {
        if (paramType == null) return Shape.NONE;
        if (paramType == IBinder.class) return Shape.BINDER;
        if (IInterface.class.isAssignableFrom(paramType)) return Shape.INTERFACE;
        return Shape.NONE;
    }

    /** The Stub of the Bluetooth service a call hands out that also needs the host identity, or null. */
    public static String innerStub(String method) {
        if ("getBluetoothGatt".equals(method)) return "android.bluetooth.IBluetoothGatt$Stub";
        if ("getBluetoothScan".equals(method)) return "android.bluetooth.IBluetoothScan$Stub";
        return null;
    }

    /** A call that answers with a list of devices (bonded, connected, matching states...). */
    public static boolean isDeviceListMethod(String method) {
        return method != null && method.startsWith("get") && method.contains("Devices");
    }

    /** Index of the SynchronousResultReceiver parameter (API 33/34 IBluetooth answers through it), or -1. */
    public static int receiverIndex(Class<?>[] types) {
        if (types == null) return -1;
        for (int i = types.length - 1; i >= 0; i--) {
            if (types[i] != null && "SynchronousResultReceiver".equals(types[i].getSimpleName())) return i;
        }
        return -1;
    }

    /**
     * What a call answered through a SynchronousResultReceiver gives the copy when the service sent
     * back [failure]: an empty list for a refused device list, otherwise RETHROW (the failure is
     * passed on to the copy's receiver unchanged).
     */
    public static Object receiverAnswer(String method, Throwable failure) {
        if (!(failure instanceof SecurityException)) return RETHROW;
        return isDeviceListMethod(method) ? new ArrayList<>() : RETHROW;
    }
}
