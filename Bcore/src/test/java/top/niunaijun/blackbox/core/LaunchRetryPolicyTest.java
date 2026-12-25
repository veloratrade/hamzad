package top.niunaijun.blackbox.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LaunchRetryPolicyTest {
    @Test
    public void waitIsBoundedBetweenThreeAndFiveSeconds() {
        long total = LaunchRetryPolicy.totalMillis();
        assertTrue("total " + total, total >= 3_000L && total <= 5_000L);
        long sum = 0;
        for (int i = 0; i < LaunchRetryPolicy.attempts(); i++) sum += LaunchRetryPolicy.delayBefore(i);
        assertEquals(total, sum);
    }

    @Test
    public void firstRetryReloadsAtOnceThenBacksOff() {
        assertEquals(0L, LaunchRetryPolicy.delayBefore(0));
        assertTrue(LaunchRetryPolicy.reloadBefore(0));
        for (int i = 1; i < LaunchRetryPolicy.attempts(); i++) {
            assertTrue(LaunchRetryPolicy.delayBefore(i) >= LaunchRetryPolicy.delayBefore(i - 1));
        }
        // the old behaviour (one retry ~10 ms later) is gone: more than one further attempt
        assertTrue(LaunchRetryPolicy.attempts() >= 3);
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void noAttemptPastTheBound() {
        LaunchRetryPolicy.delayBefore(LaunchRetryPolicy.attempts());
    }
}
