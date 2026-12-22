package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;

import org.junit.Test;

/** UnavailableService (stand-in for statsmanager in a copy), table-driven over method shapes. */
public class UnavailableServiceTest {
    static class Unavailable extends Exception {
        Unavailable(String m) { super(m); }
    }

    interface FakeStats {
        Object asBinder();
        void removeConfiguration(long key, String pkg) throws Unavailable;
        long[] getRegisteredExperimentIds() throws Unavailable;
        boolean noThrowBoolean();
        int noThrowInt();
        String noThrowString();
        void throwsException() throws Exception;
    }

    private final Object binder = new Object();
    private final FakeStats svc = (FakeStats) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{FakeStats.class},
            new UnavailableService(binder, Unavailable.class, () -> new Unavailable("not available")));

    @Test
    public void asBinderIsTheBinder() {
        assertSame(binder, svc.asBinder());
    }

    @Test
    public void declaredFailureIsThrown() {
        Runnable[] calls = {
                () -> { try { svc.removeConfiguration(1L, "x"); fail(); } catch (Unavailable e) { assertEquals("not available", e.getMessage()); } },
                () -> { try { svc.getRegisteredExperimentIds(); fail(); } catch (Unavailable e) { /* ok */ } },
                () -> { try { svc.throwsException(); fail(); } catch (Unavailable e) { /* ok */ } catch (Exception e) { fail("wrong type " + e); } },
        };
        for (Runnable r : calls) r.run();
    }

    @Test
    public void undeclaredReturnsDefaults() {
        assertEquals(false, svc.noThrowBoolean());
        assertEquals(0, svc.noThrowInt());
        assertNull(svc.noThrowString());
    }

    @Test
    public void objectMethods() {
        assertTrue(svc.equals(svc));
        assertEquals(System.identityHashCode(svc), svc.hashCode());
        assertEquals("UnavailableService", svc.toString());
    }

    @Test
    public void defaultsTable() {
        Object[][] t = {
                {boolean.class, false}, {int.class, 0}, {long.class, 0L}, {float.class, 0f},
                {double.class, 0d}, {byte.class, (byte) 0}, {short.class, (short) 0}, {char.class, (char) 0},
                {void.class, null}, {String.class, null}, {Integer.class, null},
        };
        for (Object[] r : t) assertEquals(String.valueOf(r[0]), r[1], UnavailableService.SafeDefaults.of((Class<?>) r[0]));
    }
}
