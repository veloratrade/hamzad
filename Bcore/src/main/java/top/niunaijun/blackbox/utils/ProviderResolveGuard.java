package top.niunaijun.blackbox.utils;

/**
 * 0.2.18: recursion guard of the copy's {@code IPackageManager.resolveContentProvider} hook.
 *
 * <p>Xiaomi report: a copy would not open; its log ended in a StackOverflowError inside
 * {@code IPackageManagerProxy$ResolveContentProvider.hook}. When the engine had no provider for
 * an authority, the hook asked {@code BlackBoxCore.getPackageManager()} (a PackageManager of
 * Hamzad's own context). Inside a copy process that PackageManager talks to the same hooked
 * IPackageManager, so the call came straight back into the hook, again and again.
 *
 * <p>The hook now asks the real binder ({@code method.invoke(who, args)}) instead, and this guard
 * makes a second, nested entry on the same thread go straight to the real binder: whatever else
 * on the phone sends the call back into the hook, the nesting stops at one level.
 *
 * <p>Pure logic (no Android types) so it is covered by a plain JVM table test.
 */
public final class ProviderResolveGuard {

    /** What the hook does for one call. */
    public enum Route {
        /** Outermost call: the engine's providers first, then the real binder. */
        ENGINE_THEN_REAL,
        /** Nested call on the same thread: only the real binder, no engine lookup. */
        REAL_ONLY
    }

    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private ProviderResolveGuard() {
    }

    /** The route for a call that finds {@code depth} calls of the hook already running on its thread. */
    public static Route route(int depth) {
        return depth > 0 ? Route.REAL_ONLY : Route.ENGINE_THEN_REAL;
    }

    /** Marks a call of the hook as running on this thread; returns how many were running before it. */
    public static int enter() {
        int[] d = DEPTH.get();
        return d[0]++;
    }

    /** Ends the call started by {@link #enter()}; never goes below zero. */
    public static void exit() {
        int[] d = DEPTH.get();
        if (d[0] > 0) d[0]--;
    }

    /** Calls of the hook running on this thread now (tests and logs). */
    public static int depth() {
        return DEPTH.get()[0];
    }

    /**
     * The arguments of a real {@code resolveContentProvider} call for {@code authority}: a copy of
     * {@code args} with the first argument (the authority) replaced. The caller's array is left as
     * it is. Used for the copy's "media" authority, which is answered by Hamzad's own media provider.
     */
    public static Object[] withAuthority(Object[] args, String authority) {
        if (args == null || args.length == 0) return new Object[]{authority};
        Object[] copy = args.clone();
        copy[0] = authority;
        return copy;
    }
}
