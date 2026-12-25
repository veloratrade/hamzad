package top.niunaijun.blackbox.core.system;

/**
 * 0.2.22: what a process start does with a record already kept for the same copy process.
 * Plain logic, unit tested (StartGateTest). The waiting happens outside mProcessLock
 * (see BProcessManagerService.startProcessLocked).
 */
public final class StartGate {
    private StartGate() {}

    public static final int START_NEW = 0;
    public static final int RETURN_EXISTING = 1;
    /** another thread is starting it right now: wait (without the lock), then look again */
    public static final int WAIT_FOR_STARTING = 2;
    /** the process behind the record is gone: drop it and start a new one */
    public static final int DROP_STALE = 3;

    /** Longest wait for another thread's start; a copy that takes longer is ANR-killed by Android anyway. */
    public static final long WAIT_FOR_STARTING_MS = 25_000L;
    public static final int MAX_ROUNDS = 3;

    /** old signature: a record without a running start (kept for callers/tests) */
    public static int forExisting(boolean exists, boolean attached, boolean alive) {
        return forExisting(exists, false, attached, alive);
    }

    /**
     * @param starting another thread reserved this record and has not committed/rolled back yet.
     *                 Its client may already be attached (bActivityThread set) before the commit,
     *                 so a starting record is never handed out, alive or not.
     */
    public static int forExisting(boolean exists, boolean starting, boolean attached, boolean alive) {
        if (!exists) return START_NEW;
        if (starting) return WAIT_FOR_STARTING;
        if (!attached) return DROP_STALE; // committed but never attached: a leftover, not a start
        return alive ? RETURN_EXISTING : DROP_STALE;
    }

    /**
     * Look at the map (round 0..MAX_ROUNDS); waiting is allowed after rounds 0..MAX_ROUNDS-1 only,
     * so the record is checked once more after the last wait before giving up.
     */
    public static boolean mayWait(int round) {
        return round < MAX_ROUNDS;
    }
}
