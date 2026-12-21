package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 0.2.6 round 3: a provider is installed only in the process it declares (or multiprocess). */
public class ProviderProcessTest {
    @Test
    public void mainProcessProviderNotInBackgroundProcess() {
        // Play Store: CachedPackageContentProvider (main process) must not be created in :background
        assertFalse(ProcessGuard.providerBelongsHere("com.android.vending:background", "com.android.vending", false));
        assertTrue(ProcessGuard.providerBelongsHere("com.android.vending", "com.android.vending", false));
        assertTrue(ProcessGuard.providerBelongsHere("com.android.vending:background", "com.android.vending:background", false));
    }

    @Test
    public void multiprocessProviderEverywhere() {
        assertTrue(ProcessGuard.providerBelongsHere("com.android.vending:background", "com.android.vending", true));
    }

    @Test
    public void unknownNames() {
        assertFalse(ProcessGuard.providerBelongsHere(null, "a", false));
        assertFalse(ProcessGuard.providerBelongsHere("a", null, false));
    }
}
