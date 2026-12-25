package top.niunaijun.blackbox.core.system.pm;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static top.niunaijun.blackbox.core.system.pm.PackageReloadDecision.Reason.CODE_PATH_CHANGED;
import static top.niunaijun.blackbox.core.system.pm.PackageReloadDecision.Reason.DETACHED;
import static top.niunaijun.blackbox.core.system.pm.PackageReloadDecision.Reason.NONE;
import static top.niunaijun.blackbox.core.system.pm.PackageReloadDecision.Reason.NOT_LOADED;

public class PackageReloadDecisionTest {
    private static final String OLD = "/data/app/~~a==/com.velora.mcsmoke-1/base.apk";
    private static final String NEW = "/data/app/~~b==/com.velora.mcsmoke-2/base.apk";

    @Test
    public void reinstalledPhoneAppAtNewPathIsReloaded() {
        // uninstall + install, upgrade (other versionCode) and downgrade all land at a new path
        assertEquals(CODE_PATH_CHANGED, PackageReloadDecision.decide(true, true, true, OLD, NEW, true));
        assertEquals(CODE_PATH_CHANGED, PackageReloadDecision.decide(true, true, true, OLD, NEW, false));
    }

    @Test
    public void currentPackageNeedsNothing() {
        assertEquals(NONE, PackageReloadDecision.decide(true, true, true, NEW, NEW, true));
    }

    @Test
    public void phoneAppGoneLeavesTheLoadedCopyAlone() {
        assertEquals(NONE, PackageReloadDecision.decide(true, true, true, OLD, null, true));
    }

    @Test
    public void packageNotPointingAtItsSettingsIsReattached() {
        // case D before the fix: cold engine reinstall branch left pkg.mExtras on throw-away settings
        assertEquals(DETACHED, PackageReloadDecision.decide(true, true, true, NEW, NEW, false));
    }

    @Test
    public void onDiskButNotLoadedIsLoadedOnceThePhoneAppIsBack() {
        assertEquals(NOT_LOADED, PackageReloadDecision.decide(false, true, true, null, NEW, false));
        assertEquals(NONE, PackageReloadDecision.decide(false, true, true, null, null, false));
        assertEquals(NONE, PackageReloadDecision.decide(false, false, true, null, NEW, false));
    }

    @Test
    public void storageCopyDoesNotDependOnThePhoneApp() {
        assertEquals(NOT_LOADED, PackageReloadDecision.decide(false, true, false, null, null, false));
        assertEquals(NONE, PackageReloadDecision.decide(true, true, false, "/x/base.apk", NEW, true));
    }
}
