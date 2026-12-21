package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class CanonicalPathsTest {
    private static final List<String> ROOTS = Arrays.asList(
            "/data/user/0/com.velora.multiclone", "/data/data/com.velora.multiclone");
    private static final List<String> CANON = Arrays.asList(
            "/data/data/com.velora.multiclone", "/data/data/com.velora.multiclone");

    @Test
    public void acceptsHostDataDirAlias() {
        assertTrue(CanonicalPaths.matches(
                "/data/user/0/com.velora.multiclone/blackbox/system/uninstall-transactions",
                "/data/data/com.velora.multiclone/blackbox/system/uninstall-transactions",
                ROOTS, CANON));
    }

    @Test
    public void rejectsSymlinkBelowRoot() {
        assertFalse(CanonicalPaths.matches(
                "/data/user/0/com.velora.multiclone/blackbox/data/app/x",
                "/data/data/com.velora.multiclone/evil/x",
                ROOTS, CANON));
        assertFalse(CanonicalPaths.matches(
                "/data/user/0/com.velora.multiclone/blackbox/conf",
                "/sdcard/conf",
                ROOTS, CANON));
    }

    @Test
    public void rejectsPathsOutsideHostRoots() {
        assertFalse(CanonicalPaths.matches("/data/user/0/other/file", "/data/data/other/file", ROOTS, CANON));
        assertFalse(CanonicalPaths.matches("/data/user/0/com.velora.multiclone2/f",
                "/data/data/com.velora.multiclone2/f", ROOTS, CANON));
    }
}
