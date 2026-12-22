package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** HostIdentity.ownPackageToHost (ISliceManager / INsdManager calls of a copy), table-driven. */
public class OwnPackageToHostTest {
    private static final String HOST = "com.velora.multiclone";
    private static final String GMS = "com.google.android.gms";

    private static final Object[][] CASES = {
            // name, args in, own, host, args out, changed
            {"slice grant: caller replaced, target kept",
                    new Object[]{GMS, "android", "content://x"}, GMS, HOST,
                    new Object[]{HOST, "android", "content://x"}, 1},
            {"target equal to another app untouched",
                    new Object[]{GMS, "com.google.android.apps.nbu.files", null}, GMS, HOST,
                    new Object[]{HOST, "com.google.android.apps.nbu.files", null}, 1},
            {"own package twice",
                    new Object[]{GMS, GMS}, GMS, HOST, new Object[]{HOST, HOST}, 2},
            {"no own package",
                    new Object[]{"android", 3, null}, GMS, HOST, new Object[]{"android", 3, null}, 0},
            {"prefix is not the package",
                    new Object[]{GMS + ".persistent"}, GMS, HOST, new Object[]{GMS + ".persistent"}, 0},
            {"own == host: nothing",
                    new Object[]{HOST}, HOST, HOST, new Object[]{HOST}, 0},
            {"no own package known",
                    new Object[]{GMS}, null, HOST, new Object[]{GMS}, 0},
            {"no host known",
                    new Object[]{GMS}, GMS, null, new Object[]{GMS}, 0},
            {"null args", null, GMS, HOST, null, 0},
    };

    @Test
    public void table() {
        for (Object[] c : CASES) {
            Object[] args = c[1] == null ? null : ((Object[]) c[1]).clone();
            int n = HostIdentity.ownPackageToHost(args, (String) c[2], (String) c[3]);
            assertEquals((String) c[0], (int) (Integer) c[5], n);
            assertArrayEquals((String) c[0], (Object[]) c[4], args);
        }
    }
}
