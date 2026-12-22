package top.niunaijun.blackbox.utils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 0.2.10 (emulator smoke API 33-35, DownloadManager http download in a copy fails with
 * failed_reason_1000): since Android 12 the system answers getContentProvider for a provider
 * whose process is not running yet with a holder WITHOUT a provider, and hands the provider over
 * later on a binder thread (IApplicationThread.notifyContentProviderPublishStatus, which stores it
 * in ActivityThread's ProviderKey.mHolder and wakes acquireProvider). The engine wrapped only the
 * first (empty) holder, so the copy talked to a cold-started phone provider (the DownloadProvider)
 * unwrapped: the copy's own package went out as notificationpackage, DownloadProvider dropped it
 * (not owned by the host uid) and DownloadThread failed on the null package (NPE in
 * NetworkSecurityPolicy, http only). When the holder is empty, the engine now waits for the
 * published holder itself (acquireProvider waits for the same one) and wraps it before
 * acquireProvider reads it.
 *
 * Layout (API 31-37 ActivityThread): ProviderKey getGetProviderKey(String auth, int userId);
 * ProviderKey { Object mLock; ContentProviderHolder mHolder; }.
 */
public final class ProviderPublishWait {
    /** ContentResolver.CONTENT_PROVIDER_READY_TIMEOUT_MILLIS (acquireProvider's own wait). */
    public static final long TIMEOUT_MS = 20_000L;

    private ProviderPublishWait() {}

    /** Holder has no provider and is not served in our own process: the provider comes later. */
    public static boolean needsWait(boolean providerNull, boolean local) {
        return providerNull && !local;
    }

    /** ActivityThread's ProviderKey for (auth, userId), or null on an unknown layout. */
    public static Object providerKey(Object activityThread, String auth, int userId) {
        if (activityThread == null || auth == null) return null;
        for (Class<?> c = activityThread.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod("getGetProviderKey", String.class, int.class);
                m.setAccessible(true);
                return m.invoke(activityThread, auth, userId);
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * Waits (at most timeoutMs) until key.mHolder is set and returns it; null on timeout,
     * interruption or an unknown layout. Never clears mHolder (acquireProvider does).
     */
    public static Object awaitHolder(Object key, long timeoutMs) {
        if (key == null) return null;
        try {
            Field lockF = field(key.getClass(), "mLock");
            Field holderF = field(key.getClass(), "mHolder");
            if (lockF == null || holderF == null) return null;
            Object lock = lockF.get(key);
            if (lock == null) return null;
            long end = System.currentTimeMillis() + Math.max(0, timeoutMs);
            synchronized (lock) {
                Object h = holderF.get(key);
                while (h == null) {
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) return null;
                    lock.wait(left);
                    h = holderF.get(key);
                }
                return h;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Boolean field of the holder (mLocal), false when absent. */
    public static boolean booleanField(Object o, String name) {
        if (o == null) return false;
        try {
            Field f = field(o.getClass(), name);
            return f != null && f.getBoolean(o);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Field field(Class<?> c, String name) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }
}
