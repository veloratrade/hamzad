package top.niunaijun.blackbox.fake.delegate;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import top.niunaijun.blackbox.fake.delegate.BroadcastPolicy.Coalescer;
import top.niunaijun.blackbox.fake.delegate.BroadcastPolicy.Decision;

public class BroadcastPolicyTest {

    @Test
    public void ackEarlyTable() {
        // action, ordered -> ack early
        Object[][] rows = {
                {"android.intent.action.SCREEN_OFF", true, true},   // 0.2.15 phone: bg ANR storm
                {"android.intent.action.SCREEN_ON", true, true},
                {"android.intent.action.SCREEN_OFF", false, false}, // unordered: Android does not wait
                {"android.net.wifi.STATE_CHANGE", true, true},
                {"android.intent.action.TIME_TICK", true, true},
                {"com.example.MY_ORDERED", true, false},            // app's own ordered broadcast: result may matter
                {"android.provider.Telephony.SMS_RECEIVED", true, false},
                {"android.intent.action.NEW_OUTGOING_CALL", true, false},
                {"android.os.action.DEVICE_IDLE_MODE_CHANGED", true, true},
                {"android.intent.action.DATE_CHANGED", true, true},
                {null, true, false},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[2], BroadcastPolicy.ackEarly((String) r[0], (Boolean) r[1]));
        }
    }

    @Test
    public void finishFirstTable() {
        // sdk, action, ordered -> the copy reports "finished" itself before the receiver runs
        Object[][] rows = {
                {34, "android.intent.action.SCREEN_OFF", false, true},  // modern queue: unordered + resultTo
                {37, "android.intent.action.SCREEN_ON", false, true},   // Android 17 (owner's A26)
                {33, "android.intent.action.SCREEN_OFF", false, false}, // legacy queue sends it ordered
                {33, "android.intent.action.SCREEN_OFF", true, true},   // ... and then ackEarly applies
                {34, "android.intent.action.SCREEN_OFF", true, true},
                {34, "android.net.wifi.STATE_CHANGE", false, false},    // assumed delivered: never finish
                {34, "android.intent.action.TIME_TICK", false, false},
                {34, "com.example.MINE", false, false},
                {34, "com.example.MINE", true, false},                  // app's ordered: framework finishes it
                {37, "android.os.action.DEVICE_IDLE_MODE_CHANGED", false, true},
                {37, "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED", false, true},
                {37, "android.intent.action.DATE_CHANGED", false, true},
                {36, null, false, false},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[3],
                    BroadcastPolicy.finishFirst((Integer) r[0], (String) r[1], (Boolean) r[2]));
        }
    }

    @Test
    public void coalesceTable() {
        // app package, action, sticky -> coalesce
        Object[][] rows = {
                {"com.google.android.gms", "android.net.wifi.STATE_CHANGE", false, true},
                {"com.google.android.gms", "android.net.conn.CONNECTIVITY_CHANGE", false, true},
                {"com.google.android.gms", "android.net.wifi.STATE_CHANGE", true, false},   // sticky on register
                {"com.google.android.gms", "android.intent.action.SCREEN_OFF", false, false},
                {"com.whatsapp", "android.net.wifi.STATE_CHANGE", false, false},           // user apps: untouched
                {null, "android.net.wifi.STATE_CHANGE", false, false},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[3],
                    BroadcastPolicy.coalesce((String) r[0], (String) r[1], (Boolean) r[2]));
        }
    }

    @Test
    public void coalescerTimeline() {
        Coalescer c = new Coalescer(3000);
        // time, op (o=offer, f=flush), expected
        Object[][] rows = {
                {0L, "o", Decision.DELIVER_NOW},
                {100L, "o", Decision.HOLD_AND_SCHEDULE},
                {200L, "o", Decision.REPLACE_HELD},
                {900L, "o", Decision.REPLACE_HELD},
                {3000L, "f", true},                 // newest held one delivered, new window to 6000
                {3500L, "o", Decision.HOLD_AND_SCHEDULE},
                {6000L, "f", true},                 // window to 9000
                {9000L, "f", false},                // nothing held
                {9001L, "o", Decision.DELIVER_NOW}, // quiet: straight through
        };
        for (Object[] r : rows) {
            long t = (Long) r[0];
            Object got = "o".equals(r[1]) ? c.offer("k", t) : (Object) c.flush("k", t);
            assertEquals(java.util.Arrays.toString(r), r[2], got);
        }
    }

    @Test
    public void coalescerKeysIndependentAndDelay() {
        Coalescer c = new Coalescer(3000);
        assertEquals(Decision.DELIVER_NOW, c.offer("a", 0));
        assertEquals(Decision.DELIVER_NOW, c.offer("b", 10));
        assertEquals(Decision.HOLD_AND_SCHEDULE, c.offer("a", 1000));
        assertEquals(2000L, c.delay("a", 1000));
        assertEquals(0L, c.delay("zz", 1000));
        // a held item past its window (flush late) is replaced, never delivered twice
        assertEquals(Decision.REPLACE_HELD, c.offer("a", 3500));
        assertEquals(true, c.flush("a", 3600));
        c.prune(100000);
        assertEquals(0, c.size());
    }
}
