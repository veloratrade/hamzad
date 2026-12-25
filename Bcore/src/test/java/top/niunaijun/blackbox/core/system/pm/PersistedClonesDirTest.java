package top.niunaijun.blackbox.core.system.pm;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 0.2.22: a deleted copy's quarantined app dir is never read as a copy (no ghost «نیاز به بازیابی»). */
public class PersistedClonesDirTest {
    @Test
    public void packageDirIsRead() {
        assertTrue(PersistedClones.isPackageDir("com.velora.mcsmoke"));
    }

    @Test
    public void uninstallQuarantineDirIsSkipped() {
        assertFalse(PersistedClones.isPackageDir(
                ".blackbox-uninstall-0f8fad5b-d9cb-469f-a165-70867728950e-com.velora.mcsmoke"));
    }

    @Test
    public void emptyOrNullIsSkipped() {
        assertFalse(PersistedClones.isPackageDir(""));
        assertFalse(PersistedClones.isPackageDir(null));
    }
}
