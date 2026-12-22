package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcelable;

/** BluetoothRefusal: what a refused IBluetooth call answers in a copy (0.2.12), table-driven. */
public class BluetoothRefusalTest {
    private static final Object EMPTY = new Object();

    @Test
    public void answerTable() {
        Object[][] t = {
                // method, return type, failure, expected (EMPTY = empty list, RETHROW)
                {"getBondedDevices", List.class, new SecurityException("Calling uid: 10210 doesn't match source uid: 10003"), EMPTY},
                {"getBondedDevices", List.class, new SecurityException("Need android.permission.BLUETOOTH_CONNECT"), EMPTY},
                {"getConnectedDevices", List.class, new SecurityException("x"), EMPTY},
                {"getMostRecentlyConnectedDevices", List.class, new SecurityException("x"), EMPTY},
                {"getBondedDevices", Collection.class, new SecurityException("x"), EMPTY},
                {"getBondedDevices", List.class, new IllegalStateException("x"), BluetoothRefusal.RETHROW},
                {"getBondedDevices", List.class, new RuntimeException("x"), BluetoothRefusal.RETHROW},
                {"getBondedDevices", List.class, null, BluetoothRefusal.RETHROW},
                // API 33/34: void getBondedDevices(source, SynchronousResultReceiver)
                {"getBondedDevices", void.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"getName", String.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"getState", int.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"enable", boolean.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"getUuids", Object[].class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"someSet", Set.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"concreteList", ArrayList.class, new SecurityException("x"), EMPTY},
                {"anyObject", Object.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"iterable", Iterable.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {null, List.class, new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"getBondedDevices", null, new SecurityException("x"), BluetoothRefusal.RETHROW},
        };
        for (Object[] r : t) {
            Object got = BluetoothRefusal.answer((String) r[0], (Class<?>) r[1], (Throwable) r[2]);
            String label = r[0] + " " + r[1] + " " + r[2];
            if (r[3] == EMPTY) {
                assertTrue(label, got instanceof List);
                assertTrue(label, ((List<?>) got).isEmpty());
                assertTrue(label, ((Class<?>) r[1]).isInstance(got));
            } else {
                assertSame(label, r[3], got);
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void emptyListsAreFreshAndMutable() {
        List<?> a = (List<?>) BluetoothRefusal.answer("getBondedDevices", List.class, new SecurityException());
        List<?> b = (List<?>) BluetoothRefusal.answer("getBondedDevices", List.class, new SecurityException());
        assertTrue(a != b);
        ((List<Object>) a).add("x");
        assertTrue(b.isEmpty());
    }

    @Test
    public void shapeTable() {
        Object[][] t = {
                {null, false, BluetoothRefusal.Shape.NONE},
                {null, true, BluetoothRefusal.Shape.NONE},
                {new Object(), true, BluetoothRefusal.Shape.BINDER},
                {new Object(), false, BluetoothRefusal.Shape.INTERFACE},
        };
        for (Object[] r : t) assertEquals(r[2], BluetoothRefusal.shapeOf(r[0], (Boolean) r[1]));
    }

    // ---- 0.2.13: onBluetoothServiceUp relay, inner services, SynchronousResultReceiver refusals

    interface FakeBluetooth extends IInterface {
    }

    static class SynchronousResultReceiver {
    }

    static class AttributionSource {
    }

    @Test
    public void relayCodeTable() {
        Object[][] t = {
                {null, 1},
                {0, 1},
                {-3, 1},
                {1, 1},
                {7, 7},
        };
        for (Object[] r : t) assertEquals("" + r[0], (int) (Integer) r[1], BluetoothRefusal.relayCode((Integer) r[0]));
    }

    @Test
    public void upShapeTable() {
        Object[][] t = {
                // onBluetoothServiceUp parameter type -> how the service is wrapped
                {IBinder.class, BluetoothRefusal.Shape.BINDER},        // API 35+
                {FakeBluetooth.class, BluetoothRefusal.Shape.INTERFACE}, // API 33/34 IBluetooth
                {IInterface.class, BluetoothRefusal.Shape.INTERFACE},
                {Object.class, BluetoothRefusal.Shape.NONE},
                {String.class, BluetoothRefusal.Shape.NONE},
                {Parcelable.class, BluetoothRefusal.Shape.NONE},
                {null, BluetoothRefusal.Shape.NONE},
        };
        for (Object[] r : t) assertEquals("" + r[0], r[1], BluetoothRefusal.upShape((Class<?>) r[0]));
    }

    @Test
    public void innerStubTable() {
        Object[][] t = {
                {"getBluetoothGatt", "android.bluetooth.IBluetoothGatt$Stub"},
                {"getBluetoothScan", "android.bluetooth.IBluetoothScan$Stub"},
                {"getBondedDevices", null},
                {"registerAdapter", null},
                {"getBluetoothGattX", null},
                {"", null},
                {null, null},
        };
        for (Object[] r : t) assertEquals("" + r[0], r[1], BluetoothRefusal.innerStub((String) r[0]));
    }

    @Test
    public void deviceListMethodTable() {
        Object[][] t = {
                {"getBondedDevices", true},
                {"getConnectedDevices", true},
                {"getMostRecentlyConnectedDevices", true},
                {"getDevicesMatchingConnectionStates", true},
                {"getActiveDevices", true},
                {"getName", false},
                {"getState", false},
                {"setDevices", false},
                {"connectAllEnabledProfiles", false},
                {"", false},
                {null, false},
        };
        for (Object[] r : t) assertEquals("" + r[0], r[1], BluetoothRefusal.isDeviceListMethod((String) r[0]));
    }

    @Test
    public void receiverIndexTable() {
        Object[][] t = {
                {new Class<?>[]{AttributionSource.class, SynchronousResultReceiver.class}, 1},
                {new Class<?>[]{SynchronousResultReceiver.class}, 0},
                {new Class<?>[]{int.class, AttributionSource.class, SynchronousResultReceiver.class}, 2},
                {new Class<?>[]{AttributionSource.class}, -1},
                {new Class<?>[]{}, -1},
                {new Class<?>[]{null, String.class}, -1},
                {null, -1},
        };
        for (Object[] r : t) assertEquals(java.util.Arrays.toString((Object[]) r[0]), (int) (Integer) r[1],
                BluetoothRefusal.receiverIndex((Class<?>[]) r[0]));
    }

    @Test
    public void receiverAnswerTable() {
        Object[][] t = {
                // method, failure the service sent back -> EMPTY list / RETHROW (propagated to the copy)
                {"getBondedDevices", new SecurityException("Calling uid: 10210 doesn't match source uid: 10003"), EMPTY},
                {"getConnectedDevices", new SecurityException("Need BLUETOOTH_CONNECT"), EMPTY},
                {"getMostRecentlyConnectedDevices", new SecurityException("x"), EMPTY},
                {"getBondedDevices", new IllegalStateException("x"), BluetoothRefusal.RETHROW},
                {"getBondedDevices", new RuntimeException("x"), BluetoothRefusal.RETHROW},
                {"getBondedDevices", null, BluetoothRefusal.RETHROW},
                {"getName", new SecurityException("x"), BluetoothRefusal.RETHROW},
                {"getState", new SecurityException("x"), BluetoothRefusal.RETHROW},
                {null, new SecurityException("x"), BluetoothRefusal.RETHROW},
        };
        for (Object[] r : t) {
            Object got = BluetoothRefusal.receiverAnswer((String) r[0], (Throwable) r[1]);
            String label = r[0] + " " + r[1];
            if (r[2] == EMPTY) {
                assertTrue(label, got instanceof List);
                assertTrue(label, ((List<?>) got).isEmpty());
            } else {
                assertSame(label, r[2], got);
            }
        }
    }
}
