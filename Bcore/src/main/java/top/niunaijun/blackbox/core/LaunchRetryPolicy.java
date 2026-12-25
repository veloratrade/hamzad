package top.niunaijun.blackbox.core;

/**
 * 0.2.22 (delete-wipe smoke case D): when a copy has no launch activity yet (its phone app was
 * just reinstalled / updated and the engine is still reloading it), the launch reloads the package
 * and asks again after these pauses instead of failing after one 10 ms retry. Bounded: the pauses
 * add up to {@link #totalMillis()} (about 4 s), then the launch fails as before.
 */
public final class LaunchRetryPolicy {
    /** Pause before each further attempt, in ms. */
    private static final long[] DELAYS = {0L, 150L, 300L, 500L, 800L, 1000L, 1250L};

    private LaunchRetryPolicy() {
    }

    /** Number of further attempts after the first one failed. */
    public static int attempts() {
        return DELAYS.length;
    }

    /** Pause before further attempt [index] (0-based). */
    public static long delayBefore(int index) {
        if (index < 0 || index >= DELAYS.length) {
            throw new IndexOutOfBoundsException("attempt " + index);
        }
        return DELAYS[index];
    }

    /** Sum of every pause. */
    public static long totalMillis() {
        long sum = 0L;
        for (long d : DELAYS) sum += d;
        return sum;
    }

    /** Attempts at which the package is reloaded synchronously first (first and middle one). */
    public static boolean reloadBefore(int index) {
        return index == 0 || index == DELAYS.length / 2;
    }
}
