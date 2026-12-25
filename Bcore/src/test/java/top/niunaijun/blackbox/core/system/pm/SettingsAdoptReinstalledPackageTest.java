package top.niunaijun.blackbox.core.system.pm;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.entity.pm.InstallOption;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class SettingsAdoptReinstalledPackageTest {
    /** BPackage only has hidden-API constructors; make a bare instance for the field wiring. */
    private static BPackage barePackage() throws Exception {
        // sun.misc.Unsafe via reflection: the unit-test compile classpath is android.jar
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        return (BPackage) allocate.invoke(unsafe, BPackage.class);
    }

    @Test
    public void reparsedPackageKeepsTheCopysUserState() throws Exception {
        BPackageSettings kept = new BPackageSettings();
        kept.appId = 10123;
        kept.installOption = new InstallOption();
        BPackageUserState slot1 = new BPackageUserState();
        slot1.installed = true;
        kept.userState.put(1, slot1);
        kept.pkg = barePackage();
        kept.pkg.mExtras = kept;

        // what getPackageLPw hands back on a cold engine: throw-away settings, empty user state
        BPackageSettings throwAway = new BPackageSettings();
        BPackage reparsed = barePackage();
        reparsed.mExtras = throwAway;
        throwAway.pkg = reparsed;
        assertFalse(reparsed.mExtras.readUserState(1).installed);

        Settings.adoptReinstalledPackage(kept, reparsed);

        assertSame(reparsed, kept.pkg);
        assertSame(kept, reparsed.mExtras);
        assertSame(kept.installOption, reparsed.installOption);
        assertTrue("slot 1 must stay installed for the components' resolver",
                reparsed.mExtras.readUserState(1).installed);
    }

    @Test
    public void nullsAreIgnored() throws Exception {
        Settings.adoptReinstalledPackage(null, barePackage());
        BPackageSettings kept = new BPackageSettings();
        Settings.adoptReinstalledPackage(kept, null);
        assertTrue(kept.pkg == null);
    }
}
