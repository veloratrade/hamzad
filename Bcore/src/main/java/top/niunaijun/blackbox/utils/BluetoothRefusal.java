package top.niunaijun.blackbox.utils;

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
}
