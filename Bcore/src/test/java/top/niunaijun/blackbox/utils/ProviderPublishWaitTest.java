package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ProviderPublishWait against fakes with ActivityThread's (API 31-37) layout. */
public class ProviderPublishWaitTest {
    /** Same field names as android.app.ActivityThread$ProviderKey. */
    static final class ProviderKey {
        final Object mLock = new Object();
        Object mHolder;
    }

    /** Same method as android.app.ActivityThread. */
    static class ActivityThread {
        final ProviderKey key = new ProviderKey();
        String lastAuth;
        int lastUser;

        @SuppressWarnings("unused")
        private ProviderKey getGetProviderKey(String auth, int userId) {
            lastAuth = auth;
            lastUser = userId;
            return key;
        }
    }

    static final class Holder {
        boolean mLocal;
    }

    @Test
    public void needsWaitTable() {
        Object[][] t = {
                // providerNull, local, expected
                {true, false, true},
                {true, true, false},
                {false, false, false},
                {false, true, false},
        };
        for (Object[] r : t) {
            assertEquals(r[0] + "/" + r[1], r[2], ProviderPublishWait.needsWait((Boolean) r[0], (Boolean) r[1]));
        }
    }

    @Test
    public void keyIsLookedUpByAuthAndUser() {
        ActivityThread at = new ActivityThread();
        assertSame(at.key, ProviderPublishWait.providerKey(at, "downloads", 0));
        assertEquals("downloads", at.lastAuth);
        assertEquals(0, at.lastUser);
        assertNull(ProviderPublishWait.providerKey(new Object(), "downloads", 0));
        assertNull(ProviderPublishWait.providerKey(null, "downloads", 0));
        assertNull(ProviderPublishWait.providerKey(at, null, 0));
    }

    @Test
    public void alreadyPublished() {
        ProviderKey k = new ProviderKey();
        Object h = new Object();
        k.mHolder = h;
        assertSame(h, ProviderPublishWait.awaitHolder(k, 0));
        assertSame("mHolder is never cleared", h, k.mHolder);
    }

    @Test
    public void publishedLaterOnAnotherThread() throws Exception {
        ProviderKey k = new ProviderKey();
        Object h = new Object();
        Thread t = new Thread(() -> {
            try { Thread.sleep(100); } catch (InterruptedException ignored) { }
            synchronized (k.mLock) { k.mHolder = h; k.mLock.notifyAll(); }
        });
        t.start();
        assertSame(h, ProviderPublishWait.awaitHolder(k, 5000));
        t.join();
    }

    @Test
    public void timeoutAndUnknownLayout() {
        long start = System.currentTimeMillis();
        assertNull(ProviderPublishWait.awaitHolder(new ProviderKey(), 150));
        assertTrue(System.currentTimeMillis() - start >= 140);
        assertNull(ProviderPublishWait.awaitHolder(new Object(), 10));
        assertNull(ProviderPublishWait.awaitHolder(null, 10));
    }

    @Test
    public void localFlag() {
        Holder h = new Holder();
        assertFalse(ProviderPublishWait.booleanField(h, "mLocal"));
        h.mLocal = true;
        assertTrue(ProviderPublishWait.booleanField(h, "mLocal"));
        assertFalse(ProviderPublishWait.booleanField(new Object(), "mLocal"));
        assertFalse(ProviderPublishWait.booleanField(null, "mLocal"));
    }
}
