package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 0.2.18 Xiaomi report: a copy would not open, StackOverflowError in
 * IPackageManagerProxy$ResolveContentProvider.hook (the hook asked a PackageManager that came
 * back into the same hook). Table tests of the recursion guard.
 */
public class ProviderResolveGuardTest {

    @After
    public void reset() {
        while (ProviderResolveGuard.depth() > 0) ProviderResolveGuard.exit();
    }

    @Test
    public void routeByDepth() {
        Object[][] table = {
                // depth already running on the thread -> route
                {0, ProviderResolveGuard.Route.ENGINE_THEN_REAL},
                {1, ProviderResolveGuard.Route.REAL_ONLY},
                {2, ProviderResolveGuard.Route.REAL_ONLY},
                {1000, ProviderResolveGuard.Route.REAL_ONLY},
        };
        for (Object[] row : table) {
            assertEquals("depth " + row[0], row[1], ProviderResolveGuard.route((Integer) row[0]));
        }
    }

    @Test
    public void enterExitSequences() {
        // ops: '+' enter (expects the returned depth-before), '-' exit; then the depth after
        Object[][] table = {
                {"+", new int[]{0}, 1},
                {"+-", new int[]{0}, 0},
                {"++--", new int[]{0, 1}, 0},
                {"++-", new int[]{0, 1}, 1},
                {"-", new int[]{}, 0},          // exit without enter never goes below zero
                {"--+", new int[]{0}, 1},
                {"+-+-+", new int[]{0, 0, 0}, 1},
        };
        for (Object[] row : table) {
            reset();
            String ops = (String) row[0];
            List<Integer> got = new ArrayList<>();
            for (char c : ops.toCharArray()) {
                if (c == '+') got.add(ProviderResolveGuard.enter());
                else ProviderResolveGuard.exit();
            }
            int[] want = (int[]) row[1];
            int[] g = new int[got.size()];
            for (int i = 0; i < g.length; i++) g[i] = got.get(i);
            assertArrayEquals(ops, want, g);
            assertEquals(ops + " depth after", row[2], ProviderResolveGuard.depth());
        }
    }

    /**
     * The 0.2.17 shape: the hook, when the engine has no provider, asks something that calls the
     * hook again. With the guard the nested call goes to the "real binder" and the chain ends.
     */
    @Test
    public void reentrantHookStopsAtOneLevel() {
        Object[][] table = {
                // engine knows the authority?, real binder answer, expected result, hook entries, real calls
                {true, "real", "engine", 1, 0},
                {false, "real", "real", 2, 1},
                {false, null, null, 2, 1},
        };
        for (Object[] row : table) {
            final boolean engineHas = (Boolean) row[0];
            final String realAnswer = (String) row[1];
            AtomicInteger entries = new AtomicInteger();
            AtomicInteger realCalls = new AtomicInteger();
            Function<String, String>[] hook = new Function[1];
            hook[0] = authority -> {
                entries.incrementAndGet();
                if (entries.get() > 50) throw new StackOverflowError("no guard");
                int depth = ProviderResolveGuard.enter();
                try {
                    if (ProviderResolveGuard.route(depth) == ProviderResolveGuard.Route.REAL_ONLY) {
                        realCalls.incrementAndGet();
                        return realAnswer;
                    }
                    if (engineHas) return "engine";
                    // the 0.2.17 detour: a PackageManager that comes back into the hook
                    return hook[0].apply(authority);
                } finally {
                    ProviderResolveGuard.exit();
                }
            };
            String got = hook[0].apply("com.example.not.in.copy");
            assertEquals("result " + java.util.Arrays.toString(row), row[2], got);
            assertEquals("entries " + java.util.Arrays.toString(row), row[3], entries.get());
            assertEquals("real calls " + java.util.Arrays.toString(row), row[4], realCalls.get());
            assertEquals("depth back to 0", 0, ProviderResolveGuard.depth());
        }
    }

    @Test
    public void depthIsPerThread() throws Exception {
        ProviderResolveGuard.enter();
        int[] other = new int[2];
        Thread t = new Thread(() -> {
            other[0] = ProviderResolveGuard.enter();
            other[1] = ProviderResolveGuard.route(other[0]) == ProviderResolveGuard.Route.ENGINE_THEN_REAL ? 1 : 0;
            ProviderResolveGuard.exit();
        });
        t.start();
        t.join();
        assertEquals("another thread starts at depth 0", 0, other[0]);
        assertEquals("another thread goes through the engine", 1, other[1]);
        assertEquals(1, ProviderResolveGuard.depth());
    }

    @Test
    public void withAuthorityCopiesArgs() {
        Object[][] table = {
                // args, authority, expected
                {new Object[]{"media", 0L, 0}, "h.blackbox.MediaProvider", new Object[]{"h.blackbox.MediaProvider", 0L, 0}},
                {new Object[]{"media", 128}, "x", new Object[]{"x", 128}},
                {new Object[]{}, "x", new Object[]{"x"}},
                {null, "x", new Object[]{"x"}},
        };
        for (Object[] row : table) {
            Object[] args = (Object[]) row[0];
            Object[] before = args == null ? null : args.clone();
            Object[] got = ProviderResolveGuard.withAuthority(args, (String) row[1]);
            assertArrayEquals((Object[]) row[2], got);
            if (args != null) {
                assertArrayEquals("caller's args untouched", before, args);
                assertNotSame(args, got);
            }
        }
    }
}
