package top.niunaijun.blackbox.utils;

import android.content.pm.ApplicationInfo;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;

/**
 * 0.2.5 process safety for copies.
 *
 * Crash-loop backoff (engine server side). Phone report 0.2.4 (Samsung, API 37): Google Play
 * services / Play Store processes inside a copy crashed every ~5-6 s and were restarted at once,
 * each start pulling the ~372 KB Google Play services PackageInfo from the engine server; a few
 * minutes later the server stopped answering and the copies list could not be read. A process
 * that dies soon after starting now waits before it may start again: 3 quick deaths in a row
 * allow the next start after 5 s, then 10, 20, 40 ... up to 10 min. A process that ran for
 * [STABLE_MS] resets its count, and the user opening a copy resets that copy's package.
 * The policy itself ([Backoff]) is plain Java and unit tested.
 */
public final class ProcessGuard {
    private ProcessGuard() {}

    public static final long QUICK_DEATH_MS = 30_000;
    public static final long STABLE_MS = 120_000;
    public static final int FREE_QUICK_DEATHS = 3;
    public static final long FIRST_DELAY_MS = 5_000;
    public static final long MAX_DELAY_MS = 10 * 60_000;

    /** Pure policy; times in ms from any monotonic clock. */
    public static final class Backoff {
        private static final class Entry {
            long startedAt = -1;
            int quickDeaths;
            long notBefore;
        }

        private final Map<String, Entry> mEntries = new HashMap<>();

        public synchronized boolean mayStart(String key, long now) {
            Entry e = mEntries.get(key);
            return e == null || now >= e.notBefore;
        }

        public synchronized long waitMs(String key, long now) {
            Entry e = mEntries.get(key);
            return e == null ? 0 : Math.max(0, e.notBefore - now);
        }

        public synchronized void started(String key, long now) {
            Entry e = mEntries.get(key);
            if (e == null) {
                e = new Entry();
                mEntries.put(key, e);
            }
            e.startedAt = now;
        }

        /** Returns the delay now imposed before the next start (0 = none). */
        public synchronized long died(String key, long now) {
            Entry e = mEntries.get(key);
            if (e == null || e.startedAt < 0) return 0;
            long lived = now - e.startedAt;
            e.startedAt = -1;
            if (lived >= STABLE_MS) {
                e.quickDeaths = 0;
                e.notBefore = 0;
                return 0;
            }
            if (lived > QUICK_DEATH_MS) return 0;
            e.quickDeaths++;
            if (e.quickDeaths < FREE_QUICK_DEATHS) return 0;
            int over = Math.min(e.quickDeaths - FREE_QUICK_DEATHS, 16);
            long delay = Math.min(MAX_DELAY_MS, FIRST_DELAY_MS << over);
            e.notBefore = now + delay;
            return delay;
        }

        public synchronized void reset(String keyPrefix) {
            for (Map.Entry<String, Entry> en : mEntries.entrySet()) {
                if (en.getKey().startsWith(keyPrefix)) {
                    en.getValue().quickDeaths = 0;
                    en.getValue().notBefore = 0;
                }
            }
        }

        public synchronized int quickDeaths(String key) {
            Entry e = mEntries.get(key);
            return e == null ? 0 : e.quickDeaths;
        }
    }

    public static final Backoff BACKOFF = new Backoff();

    public static String key(int userId, String packageName, String processName) {
        return userId + "/" + packageName + "/" + processName;
    }

    public static long now() {
        return SystemClock.elapsedRealtime();
    }

    /** True when the two packages of one copy share a Linux process by design (same uid). */
    public static boolean sharesProcess(String pkgA, String pkgB) {
        if (pkgA == null || pkgB == null) return false;
        if (pkgA.equals(pkgB)) return true;
        try {
            int user = top.niunaijun.blackbox.app.BActivityThread.getUserId();
            ApplicationInfo a = top.niunaijun.blackbox.BlackBoxCore.getBPackageManager().getApplicationInfo(pkgA, 0, user);
            ApplicationInfo b = top.niunaijun.blackbox.BlackBoxCore.getBPackageManager().getApplicationInfo(pkgB, 0, user);
            return a != null && b != null && a.uid == b.uid;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 0.2.6 round 3 (CI run 50914963812, API 33-37: Play Store's ":background" process of a copy
     * died with "ClassCastException: Cannot cast thp to ayrg" in
     * finsky.setup.p2p.CachedPackageContentProvider / finsky.securityhub.SecurityHubContentProvider):
     * a process installed, besides its own providers, every provider of the package's MAIN
     * process ("providerInfo.processName equals the package name"). Play Store's main-process
     * providers then ran in ":background", where the app's per-process component is a different
     * class. Android installs a provider only in the process it declares (or, multiprocess, in
     * the client's process). Pure.
     */
    public static boolean providerBelongsHere(String processName, String providerProcess, boolean multiprocess) {
        if (multiprocess) return true;
        if (processName == null || providerProcess == null) return false;
        return processName.equals(providerProcess);
    }
}
