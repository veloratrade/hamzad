package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

/** CopyServiceRouting: unresolved starts of a package in the copy's slot stay in the copy. */
public class CopyServiceRoutingTest {
    private static final String HOST = "com.velora.multiclone";
    private static final Set<String> SLOT = new HashSet<>(Arrays.asList("com.google.android.gms", "com.example.game"));

    @Test
    public void table() {
        Object[][] t = {
                // target, expected
                {"com.google.android.gms", true},
                {"com.example.game", true},
                {"com.android.vending", false},
                {"com.other.app", false},
                {HOST, false},
                {null, false},
                {"", false},
        };
        for (Object[] r : t) {
            assertEquals(String.valueOf(r[0]), r[1], CopyServiceRouting.unresolvedStaysInCopy((String) r[0], HOST, SLOT::contains));
        }
        assertEquals(false, CopyServiceRouting.unresolvedStaysInCopy("com.google.android.gms", HOST, null));
        assertEquals(false, CopyServiceRouting.unresolvedStaysInCopy("com.google.android.gms", HOST, p -> { throw new IllegalStateException(); }));
    }

    @Test
    public void targetPackageTable() {
        String[][] t = {
                {"p.cmp", "p.pkg", "p.cmp"},
                {null, "p.pkg", "p.pkg"},
                {"", "p.pkg", "p.pkg"},
                {"p.cmp", null, "p.cmp"},
                {null, null, null},
        };
        for (String[] r : t) assertEquals(r[0] + "/" + r[1], r[2], CopyServiceRouting.targetPackage(r[0], r[1]));
    }
}
