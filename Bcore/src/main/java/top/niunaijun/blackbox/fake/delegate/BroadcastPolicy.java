package top.niunaijun.blackbox.fake.delegate;

import java.util.HashMap;
import java.util.Map;

/**
 * 0.2.17: how a copy process takes system broadcasts delivered to receivers the app inside it
 * registered at run time (Context.registerReceiver). Pure logic, table-tested.
 *
 * Phone report 0.2.15 (Galaxy A26, Android 17, 16:05:50-59): four copy processes were ended at
 * once with "bg anr: Broadcast of Intent { act=SCREEN_OFF ... cmp=.../gms.scheduler.
 * DeviceStateReceiver }". Android sends SCREEN_ON / SCREEN_OFF as an ORDERED broadcast with a
 * result receiver, so it waits for each registered receiver to finish, one after the other; a copy
 * whose main thread is busy (Google Play services starting) does not answer within the timeout and
 * Android ends it. Nobody uses the result of these broadcasts, so a copy tells Android "done" at
 * once ({@link #ackEarly}) and runs the app's receiver right after, as a normal (unordered)
 * delivery. Copies of Google Play services also get bursts of Wi-Fi / network broadcasts (several
 * per second); those are merged ({@link Coalescer}): the first goes through, later ones within the
 * window are held and only the newest is delivered when the window ends.
 */
public final class BroadcastPolicy {
    private BroadcastPolicy() {
    }

    public static final String GMS = "com.google.android.gms";

    /** State broadcasts whose ordered result nobody reads. */
    static final String[] ACK_EARLY = {
            "android.intent.action.SCREEN_ON",
            "android.intent.action.SCREEN_OFF",
            "android.intent.action.USER_PRESENT",
            "android.intent.action.TIME_TICK",
            "android.intent.action.TIME_SET",
            "android.intent.action.DATE_CHANGED",
            "android.intent.action.TIMEZONE_CHANGED",
            "android.intent.action.BATTERY_CHANGED",
            "android.intent.action.BATTERY_LOW",
            "android.intent.action.BATTERY_OKAY",
            "android.intent.action.ACTION_POWER_CONNECTED",
            "android.intent.action.ACTION_POWER_DISCONNECTED",
            "android.intent.action.CONFIGURATION_CHANGED",
            "android.intent.action.CLOSE_SYSTEM_DIALOGS",
            "android.intent.action.DREAMING_STARTED",
            "android.intent.action.DREAMING_STOPPED",
            "android.intent.action.AIRPLANE_MODE",
            "android.os.action.POWER_SAVE_MODE_CHANGED",
            "android.os.action.DEVICE_IDLE_MODE_CHANGED",
            "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED",
            "android.os.UpdateLock.UPDATE_LOCK_CHANGED",
            "android.net.conn.CONNECTIVITY_CHANGE",
            "android.net.wifi.STATE_CHANGE",
            "android.net.wifi.WIFI_STATE_CHANGED",
            "android.net.wifi.SCAN_RESULTS",
            "android.net.wifi.RSSI_CHANGED",
    };

    /**
     * Android 14+ (one broadcast queue per process) sends these UNORDERED but with a result
     * receiver (PowerManager's Notifier: broadcastIntent(..., mGoToSleepBroadcastDone, ...,
     * ordered=false)), so it still waits for every run-time receiver to report it finished
     * (BroadcastRecord.isAssumedDelivered: !ordered && resultTo == null). A copy's receiver sits
     * behind {@link InnerReceiverDelegate}, which is not LoadedApk's InnerReceiver, so the
     * framework in the copy never reports it: every SCREEN_ON/OFF ended in a timeout ("bg anr")
     * and Android killed the copy (0.2.15 phone, Android 17; emulator API 34-37, run 51340567666).
     */
    static final String[] RESULT_TO_UNORDERED_34 = {
            "android.intent.action.SCREEN_ON",
            "android.intent.action.SCREEN_OFF",
            // 0.2.22 reports #16/#18/#19: Android also waits for these state broadcasts;
            // main thread idle in nativePollOnce still ANR'd because finish was never sent.
            "android.os.action.DEVICE_IDLE_MODE_CHANGED",
            "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED",
            "android.intent.action.DATE_CHANGED",
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
    };

    /** Bursty state broadcasts merged for copies of Google Play services. */
    static final String[] COALESCE_FOR_GMS = {
            "android.net.conn.CONNECTIVITY_CHANGE",
            "android.net.wifi.STATE_CHANGE",
            "android.net.wifi.WIFI_STATE_CHANGED",
            "android.net.wifi.SCAN_RESULTS",
            "android.net.wifi.RSSI_CHANGED",
            "android.intent.action.BATTERY_CHANGED",
    };

    public static final long COALESCE_WINDOW_MS = 3000;

    private static boolean in(String[] set, String action) {
        if (action == null) return false;
        for (String s : set) if (s.equals(action)) return true;
        return false;
    }

    /** Tell Android the ordered broadcast is done before the app's receiver runs. */
    public static boolean ackEarly(String action, boolean ordered) {
        return ordered && in(ACK_EARLY, action);
    }

    /**
     * The copy must report this broadcast finished itself, before the app's receiver runs:
     * ordered state broadcasts ({@link #ackEarly}) on every version, and on Android 14+ the
     * unordered ones Android still waits for ({@link #RESULT_TO_UNORDERED_34}).
     */
    public static boolean finishFirst(int sdk, String action, boolean ordered) {
        if (ackEarly(action, ordered)) return true;
        return sdk >= 34 && !ordered && in(RESULT_TO_UNORDERED_34, action);
    }

    /**
     * Merge bursts of this broadcast in this copy process. Never the sticky value handed over when
     * a receiver registers (the app needs the current state then).
     */
    public static boolean coalesce(String appPackage, String action, boolean sticky) {
        return !sticky && GMS.equals(appPackage) && in(COALESCE_FOR_GMS, action);
    }

    /** What to do with one broadcast offered to {@link Coalescer#offer}. */
    public enum Decision {
        /** deliver it now (and a window starts) */
        DELIVER_NOW,
        /** hold it; the caller schedules {@link Coalescer#flush} after the returned delay */
        HOLD_AND_SCHEDULE,
        /** hold it instead of the one already held (a flush is already scheduled) */
        REPLACE_HELD
    }

    /** Per key (receiver + action) trailing-edge merge. Not thread safe; callers synchronize. */
    public static final class Coalescer {
        private final long windowMs;
        private final Map<String, long[]> state = new HashMap<>(); // key -> {windowEnd, held(0/1)}

        public Coalescer(long windowMs) {
            this.windowMs = windowMs;
        }

        public Decision offer(String key, long now) {
            long[] s = state.get(key);
            if (s == null || now >= s[0]) {
                if (s != null && s[1] == 1) {
                    // a held one whose flush did not run yet: the new one replaces it
                    return Decision.REPLACE_HELD;
                }
                state.put(key, new long[]{now + windowMs, 0});
                return Decision.DELIVER_NOW;
            }
            if (s[1] == 1) return Decision.REPLACE_HELD;
            s[1] = 1;
            return Decision.HOLD_AND_SCHEDULE;
        }

        /** Delay until the window of {@code key} ends (for scheduling the flush). */
        public long delay(String key, long now) {
            long[] s = state.get(key);
            return s == null ? 0 : Math.max(0, s[0] - now);
        }

        /** The window ended: true = deliver the held broadcast now (a new window starts). */
        public boolean flush(String key, long now) {
            long[] s = state.get(key);
            if (s == null || s[1] == 0) return false;
            s[0] = now + windowMs;
            s[1] = 0;
            return true;
        }

        /** Keys whose window ended with nothing held are dropped (keeps the map small). */
        public void prune(long now) {
            state.entrySet().removeIf(e -> e.getValue()[1] == 0 && now >= e.getValue()[0]);
        }

        int size() {
            return state.size();
        }
    }
}
