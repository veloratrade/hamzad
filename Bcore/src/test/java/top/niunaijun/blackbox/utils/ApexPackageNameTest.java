package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ApexPackageName: a copy's APK-in-APEX package (GMS on Android 17) carries its APEX name. */
public class ApexPackageNameTest {
    private static final String GMS_37 =
            "/apex/com.google.android.gmssystem/priv-app/PrebuiltGmsCoreVic@CE2A.260420.051.A2/PrebuiltGmsCoreVic.apk";

    @Test
    public void onlyApexCodePathsWithoutANameNeedIt() {
        assertTrue(ApexPackageName.needsFill(GMS_37, null));
        assertTrue(ApexPackageName.needsFill(GMS_37, ""));
        assertFalse(ApexPackageName.needsFill(GMS_37, "com.google.android.gms.apex"));
        assertFalse(ApexPackageName.needsFill("/product/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk", null));
        assertFalse(ApexPackageName.needsFill("/data/app/~~x/com.example-y/base.apk", null));
        assertFalse(ApexPackageName.needsFill(null, null));
    }

    @Test
    public void pathFallback() {
        assertEquals("com.google.android.gmssystem", ApexPackageName.fromPath(GMS_37));
        assertEquals("com.android.foo", ApexPackageName.fromPath("/apex/com.android.foo@351000000/app/Foo/Foo.apk"));
        assertNull(ApexPackageName.fromPath("/system/app/Foo.apk"));
        assertNull(ApexPackageName.fromPath("/apex/"));
        assertNull(ApexPackageName.fromPath(null));
    }

    /** Stand-in with the platform's accessor/mutator shape (android.jar stubs return defaults). */
    public static class FakeInfo {
        private String mApexPackageName;
        public String getApexPackageName() { return mApexPackageName; }
        public void setApexPackageName(String s) { mApexPackageName = s; }
    }

    /** Stand-in for a platform with only the hidden field. */
    public static class FieldOnlyInfo {
        private String mApexPackageName;
    }

    @Test
    public void reflectionSetAndGet() {
        FakeInfo info = new FakeInfo();
        assertNull(ApexPackageName.get(info));
        assertTrue(ApexPackageName.set(info, "com.google.android.gms.apex"));
        assertEquals("com.google.android.gms.apex", ApexPackageName.get(info));
        FieldOnlyInfo f = new FieldOnlyInfo();
        assertTrue(ApexPackageName.set(f, "x"));
        assertFalse(ApexPackageName.set(new Object(), "x"));
        assertFalse(ApexPackageName.set(null, "x"));
        assertNull(ApexPackageName.get(null));
    }

    @Test
    public void fillPrefersTheSystemName() {
        FakeInfo real = new FakeInfo();
        real.setApexPackageName("com.google.android.gms.apex");
        FakeInfo copy = new FakeInfo();
        assertEquals("com.google.android.gms.apex", ApexPackageName.fill(copy, GMS_37, real));
        assertEquals("com.google.android.gms.apex", copy.getApexPackageName());
        // already set: untouched
        assertNull(ApexPackageName.fill(copy, GMS_37, new FakeInfo()));
        // system does not tell: path fallback, never null for an /apex/ code path
        FakeInfo copy2 = new FakeInfo();
        assertEquals("com.google.android.gmssystem", ApexPackageName.fill(copy2, GMS_37, null));
        // not in an APEX: nothing
        FakeInfo copy3 = new FakeInfo();
        assertNull(ApexPackageName.fill(copy3, "/product/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk", real));
        assertNull(copy3.getApexPackageName());
    }
}
