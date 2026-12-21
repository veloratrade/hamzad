package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 0.2.5 regressions from the phone reports of 0.2.4 (Samsung SM-A266B, API 37):
 * - getUidProcessState answered with null -> "Expected to unbox a 'int' primitive type" (GMS)
 * - getNetworkInfoForUid / getUidProcessState asked with the copy's virtual uid -> SecurityException
 * - copies' Google processes restarted every ~6 s with no pause
 * - a bug inside a hook must fall back to the original call
 */
public class SafeReturnAndGuardTest {

    interface Am {
        int getUidProcessState(int uid, String pkg);
        boolean isUidForeground(int uid);
        Object getContentProvider();
        android.content.ComponentName startService();
        void setSomething();
        long getLong();
    }

    private static java.lang.reflect.Method m(String name) {
        for (java.lang.reflect.Method x : Am.class.getMethods()) if (x.getName().equals(name)) return x;
        throw new AssertionError(name);
    }

    @Test public void nullForPrimitiveBecomesDefault() {
        assertEquals(0, SafeReturn.coerce(m("getUidProcessState"), null));
        assertEquals(Boolean.FALSE, SafeReturn.coerce(m("isUidForeground"), null));
        assertEquals(0L, SafeReturn.coerce(m("getLong"), null));
    }

    @Test public void wrongTypeBecomesDefault() {
        // 0.2.4 returned Boolean false for startService (ComponentName): ClassCastException
        assertNull(SafeReturn.coerce(m("startService"), Boolean.FALSE));
        assertEquals(Boolean.FALSE, SafeReturn.coerce(m("isUidForeground"), "x"));
        assertEquals(7L, SafeReturn.coerce(m("getLong"), 7));
    }

    @Test public void rightValuesUntouched() {
        assertEquals(5, SafeReturn.coerce(m("getUidProcessState"), 5));
        assertEquals(Boolean.TRUE, SafeReturn.coerce(m("isUidForeground"), true));
        Object o = new Object();
        assertSame(o, SafeReturn.coerce(m("getContentProvider"), o));
        assertNull(SafeReturn.coerce(m("setSomething"), "ignored"));
    }

    @Test public void proxyWithCoerceNeverThrowsUnboxing() {
        Am am = (Am) java.lang.reflect.Proxy.newProxyInstance(Am.class.getClassLoader(), new Class[]{Am.class},
                (p, method, args) -> SafeReturn.coerce(method, null));
        assertEquals(0, am.getUidProcessState(10093, "com.google.android.gms"));
        assertFalse(am.isUidForeground(1));
    }

    @Test public void selfUidArgsGoToHost() {
        Object[] a = {10093, "com.google.android.gms"};
        assertEquals(1, HostIdentity.rewriteSelfUidArgs("getUidProcessState", a, new int[]{10093, 93, -1}, 10490));
        assertEquals(10490, a[0]);
        Object[] b = {10093};
        assertEquals(1, HostIdentity.rewriteSelfUidArgs("getNetworkInfoForUid", new Object[]{null, 10093, false}, new int[]{10093}, 10490));
        // another app's uid, system uids and unrelated methods stay
        assertEquals(0, HostIdentity.rewriteSelfUidArgs("getUidProcessState", new Object[]{10200}, new int[]{10093}, 10490));
        assertEquals(0, HostIdentity.rewriteSelfUidArgs("getUidProcessState", new Object[]{1000}, new int[]{1000}, 10490));
        assertEquals(0, HostIdentity.rewriteSelfUidArgs("checkPermission", b, new int[]{10093}, 10490));
        assertEquals(10093, b[0]);
    }

    @Test public void backoffAfterQuickDeaths() {
        ProcessGuard.Backoff g = new ProcessGuard.Backoff();
        String k = ProcessGuard.key(0, "com.google.android.gms", "com.google.android.gms.persistent");
        long t = 1_000_000;
        for (int i = 0; i < ProcessGuard.FREE_QUICK_DEATHS - 1; i++) {
            assertTrue(g.mayStart(k, t));
            g.started(k, t); t += 6_000;
            assertEquals(0, g.died(k, t));
        }
        g.started(k, t); t += 6_000;
        assertEquals(ProcessGuard.FIRST_DELAY_MS, g.died(k, t));
        assertFalse(g.mayStart(k, t + 1));
        assertTrue(g.mayStart(k, t + ProcessGuard.FIRST_DELAY_MS));
        t += ProcessGuard.FIRST_DELAY_MS;
        g.started(k, t); t += 1_000;
        assertEquals(2 * ProcessGuard.FIRST_DELAY_MS, g.died(k, t));
        for (int i = 0; i < 30; i++) { g.started(k, t); t += 1000; g.died(k, t); }
        assertEquals(ProcessGuard.MAX_DELAY_MS, g.waitMs(k, t));
        // the user opening the copy lifts it
        g.reset("0/com.google.android.gms/");
        assertTrue(g.mayStart(k, t));
    }

    @Test public void stableRunResetsBackoff() {
        ProcessGuard.Backoff g = new ProcessGuard.Backoff();
        String k = "0/a/a";
        long t = 0;
        for (int i = 0; i < 5; i++) { g.started(k, t); t += 1000; g.died(k, t); }
        assertTrue(g.quickDeaths(k) >= 3);
        t += ProcessGuard.MAX_DELAY_MS;
        g.started(k, t); t += ProcessGuard.STABLE_MS;
        assertEquals(0, g.died(k, t));
        assertEquals(0, g.quickDeaths(k));
        assertTrue(g.mayStart(k, t));
    }

    @Test public void hookBugsFallBack() {
        assertTrue(top.niunaijun.blackbox.fake.hook.ClassInvocationStubAccess.isHookBug(new NullPointerException()));
        assertTrue(top.niunaijun.blackbox.fake.hook.ClassInvocationStubAccess.isHookBug(new ClassCastException()));
        assertFalse(top.niunaijun.blackbox.fake.hook.ClassInvocationStubAccess.isHookBug(new SecurityException()));
        assertFalse(top.niunaijun.blackbox.fake.hook.ClassInvocationStubAccess.isHookBug(
                new java.lang.reflect.InvocationTargetException(new NullPointerException())));
    }
}
