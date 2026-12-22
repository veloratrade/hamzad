package top.niunaijun.blackbox.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BindReadinessTest {

    @Test
    public void notBoundIsRefused() {
        // Phone report: bindApplication returned with mBoundApplication still null.
        assertEquals(BindReadiness.NOT_BOUND, BindReadiness.reason(null, null));
        assertEquals(BindReadiness.NOT_BOUND, BindReadiness.reason(null, new Object()));
    }

    @Test
    public void boundWithoutLoadedApkIsRefused() {
        assertEquals(BindReadiness.NO_LOADED_APK, BindReadiness.reason(new Object(), null));
    }

    @Test
    public void boundWithLoadedApkIsReady() {
        assertNull(BindReadiness.reason(new Object(), new Object()));
    }

    @Test
    public void refusalLineIsGreppableAndNotABindLine() {
        String line = BindReadiness.refusalLine("service", "com.google.android.gms",
                "com.google.android.gms.chimera.GmsBoundBrokerService",
                "com.google.android.gms.persistent", BindReadiness.NOT_BOUND);
        assertTrue(line.startsWith("MultiCloneProc COMPONENT_REFUSED kind=service pkg=com.google.android.gms "));
        // .github/gms-smoke.sh counts copy process starts with "MultiCloneProc.*BIND pkg=...".
        assertFalse(line.contains("BIND pkg="));
        assertFalse(line.matches(".*MultiCloneProc.*BIND .*"));
    }
}
