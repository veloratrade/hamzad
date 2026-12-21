package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * HostIdentity: what a copy reports to the real system (0.2.4, "Package com.android.vending
 * does not belong to 10490"). The fakes mirror the real layouts by class name and field names:
 * API 31-36 android.content.AttributionSource holds a final AttributionSourceState
 * (mAttributionSourceState) whose public fields are uid / packageName / attributionTag / next[];
 * a later layout may rename the field or keep the values directly in the AttributionSource.
 */
public class HostIdentityTest {
    private static final String HOST = "com.velora.multiclone";
    private static final int HOST_UID = 10490;
    private static final Set<String> COPY_PKGS = new HashSet<>(Arrays.asList(
            "com.android.vending", "com.google.android.gms", "com.example.app"));
    private static final HostIdentity.VirtualPackages VIRTUAL = COPY_PKGS::contains;

    /** Same simple name as android.content.AttributionSourceState. */
    static class AttributionSourceState {
        public int pid = 1234;
        public int uid;
        public String packageName;
        public String attributionTag;
        public int deviceId = 0;
        public AttributionSourceState[] next = new AttributionSourceState[0];

        AttributionSourceState(int uid, String pkg, String tag) {
            this.uid = uid;
            this.packageName = pkg;
            this.attributionTag = tag;
        }
    }

    /** API 31-36 layout. */
    static class AttributionSource {
        private final AttributionSourceState mAttributionSourceState;

        AttributionSource(AttributionSourceState s) {
            mAttributionSourceState = s;
        }
    }

    /** A later layout: the state field renamed (found by its type, not its name). */
    static class Api37 {
        static class AttributionSource {
            private final AttributionSourceState mState;
            private final int mFlags = 7;

            AttributionSource(AttributionSourceState s) {
                mState = s;
            }
        }
    }

    /** A layout without a state object: the values are direct fields. */
    static class Flat {
        static class AttributionSource {
            private int mUid;
            private String mPackageName;
            private String mAttributionTag;

            AttributionSource(int uid, String pkg, String tag) {
                mUid = uid;
                mPackageName = pkg;
                mAttributionTag = tag;
            }
        }
    }

    @Test
    public void api31StateGetsHostPackageUidAndNoTag() {
        AttributionSourceState s = new AttributionSourceState(10001, "com.android.vending", "vendingTag");
        AttributionSource src = new AttributionSource(s);
        assertTrue(HostIdentity.isAttributionObject(src));
        assertEquals(1, HostIdentity.rewriteAttribution(src, HOST, HOST_UID));
        assertEquals(HOST, s.packageName);
        assertEquals(HOST_UID, s.uid);
        assertNull(s.attributionTag);
        assertEquals("pid is not identity", 1234, s.pid);
    }

    @Test
    public void wholeNextChainIsRewritten() {
        AttributionSourceState inner = new AttributionSourceState(10002, "com.google.android.gms", "t2");
        AttributionSourceState mid = new AttributionSourceState(10003, "com.example.app", "t1");
        mid.next = new AttributionSourceState[]{inner};
        AttributionSourceState top = new AttributionSourceState(10001, "com.android.vending", null);
        top.next = new AttributionSourceState[]{mid};
        assertEquals(3, HostIdentity.rewriteAttribution(new AttributionSource(top), HOST, HOST_UID));
        for (AttributionSourceState s : new AttributionSourceState[]{top, mid, inner}) {
            assertEquals(HOST, s.packageName);
            assertEquals(HOST_UID, s.uid);
            assertNull(s.attributionTag);
        }
    }

    @Test
    public void cyclicChainTerminates() {
        AttributionSourceState a = new AttributionSourceState(1, "com.example.app", null);
        a.next = new AttributionSourceState[]{a};
        assertEquals(1, HostIdentity.rewriteAttribution(a, HOST, HOST_UID));
        assertEquals(HOST, a.packageName);
    }

    @Test
    public void renamedStateFieldIsFoundByType() {
        AttributionSourceState s = new AttributionSourceState(10001, "com.google.android.gms", "x");
        Api37.AttributionSource src = new Api37.AttributionSource(s);
        assertTrue(HostIdentity.isAttributionObject(src));
        assertEquals(1, HostIdentity.rewriteAttribution(src, HOST, HOST_UID));
        assertEquals(HOST, s.packageName);
        assertEquals(HOST_UID, s.uid);
        assertNull(s.attributionTag);
    }

    @Test
    public void flatLayoutFallsBackToDirectFields() throws Exception {
        Flat.AttributionSource src = new Flat.AttributionSource(10001, "com.android.vending", "t");
        assertEquals(1, HostIdentity.rewriteAttribution(src, HOST, HOST_UID));
        java.lang.reflect.Field p = Flat.AttributionSource.class.getDeclaredField("mPackageName");
        java.lang.reflect.Field u = Flat.AttributionSource.class.getDeclaredField("mUid");
        java.lang.reflect.Field t = Flat.AttributionSource.class.getDeclaredField("mAttributionTag");
        p.setAccessible(true);
        u.setAccessible(true);
        t.setAccessible(true);
        assertEquals(HOST, p.get(src));
        assertEquals(HOST_UID, u.getInt(src));
        assertNull(t.get(src));
    }

    @Test
    public void nonAttributionObjectsAreIgnored() {
        assertFalse(HostIdentity.isAttributionObject("com.android.vending"));
        assertFalse(HostIdentity.isAttributionObject(null));
        assertEquals(0, HostIdentity.rewriteAttribution(null, HOST, HOST_UID));
    }

    // ---- IConnectivityManager: (..., String callingPackageName, String callingAttributionTag)

    @Test
    public void listenForNetworkCallingPackageAndTag() {
        // listenForNetwork(NetworkCapabilities, Messenger, IBinder, int, String, String)
        Class<?>[] types = {Object.class, Object.class, Object.class, int.class, String.class, String.class};
        Object[] args = {null, null, null, 0, "com.google.android.gms", "gmsTag"};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertEquals(HOST, args[4]);
        assertNull(args[5]);
    }

    @Test
    public void requestNetworkKeepsNonPackageArgs() {
        // requestNetwork(int asUid, NetworkCapabilities, int, Messenger, int, IBinder, int, int, String, String)
        Class<?>[] types = {int.class, Object.class, int.class, Object.class, int.class, Object.class,
                int.class, int.class, String.class, String.class};
        Object[] args = {-1, null, 3, null, 0, null, 0, 0, "com.android.vending", null};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertEquals(-1, args[0]);
        assertEquals(HOST, args[8]);
        assertNull(args[9]);
    }

    @Test
    public void pendingRequestForNetwork() {
        Class<?>[] types = {Object.class, Object.class, String.class, String.class};
        Object[] args = {null, null, "com.example.app", "featureX"};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertArrayEquals(new Object[]{null, null, HOST, null}, args);
    }

    @Test
    public void hostAndUnknownPackagesAreLeftAlone() {
        Class<?>[] types = {String.class, String.class, String.class};
        Object[] args = {HOST, "com.other.realapp", "not a package"};
        assertEquals(0, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertArrayEquals(new Object[]{HOST, "com.other.realapp", "not a package"}, args);
    }

    @Test
    public void tagIsOnlyClearedWhenTheNextParameterIsAString() {
        Class<?>[] types = {String.class, int.class};
        Object[] args = {"com.example.app", 5};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertEquals(HOST, args[0]);
        assertEquals(5, args[1]);
    }

    // ---- IContentProvider caller

    @Test
    public void providerFromApi31TouchesNoStrings() {
        // call(AttributionSource, String authority, String method, String arg, Bundle)
        Class<?>[] types = {Object.class, String.class, String.class, String.class, Object.class};
        Object[] args = {null, "com.google.android.gsf.gservices", "get", "com.android.vending", null};
        for (int sdk : new int[]{31, 33, 34, 35, 36, 37}) {
            assertFalse(HostIdentity.rewriteLegacyProviderCaller(types, args, sdk, HOST));
        }
        assertEquals("com.google.android.gsf.gservices", args[1]);
        assertEquals("com.android.vending", args[3]);
    }

    @Test
    public void providerApi30CallingPkgAndFeatureId() {
        // query(String callingPkg, String featureId, Uri, String[], Bundle, ICancellationSignal)
        Class<?>[] types = {String.class, String.class, Object.class, String[].class, Object.class, Object.class};
        Object[] args = {"com.android.vending", "tag", null, null, null, null};
        assertTrue(HostIdentity.rewriteLegacyProviderCaller(types, args, 30, HOST));
        assertEquals(HOST, args[0]);
        assertNull(args[1]);
    }

    @Test
    public void providerApi29KeepsAuthority() {
        // call(String callingPkg, String authority, String method, String arg, Bundle)
        Class<?>[] types = {String.class, String.class, String.class, String.class, Object.class};
        Object[] args = {"com.example.app", "settings", "GET_global", "x", null};
        assertTrue(HostIdentity.rewriteLegacyProviderCaller(types, args, 29, HOST));
        assertEquals(HOST, args[0]);
        assertEquals("settings", args[1]);
    }

    @Test
    public void providerWithoutCallerStringIsUntouched() {
        Class<?>[] types = {Object.class, String.class};
        Object[] args = {null, "r"};
        assertFalse(HostIdentity.rewriteLegacyProviderCaller(types, args, 28, HOST));
        assertSame("r", args[1]);
    }

    @Test
    public void packageShape() {
        assertTrue(HostIdentity.looksLikePackage("com.android.vending"));
        assertFalse(HostIdentity.looksLikePackage("r"));
        assertFalse(HostIdentity.looksLikePackage("content://x.y"));
        assertFalse(HostIdentity.looksLikePackage("a b.c"));
    }

    @Test
    public void copyProviderUidIsTargetsCallingUid() {
        // the receiving stub process reports its callingBUid (an app uid) to AttributionSource
        assertEquals(10093, HostIdentity.copyProviderSourceUid(10093, 10490));
        // no usable callingBUid there: its hook falls back to the host uid
        assertEquals(10490, HostIdentity.copyProviderSourceUid(-1, 10490));
        assertEquals(10490, HostIdentity.copyProviderSourceUid(0, 10490));
        assertEquals(10490, HostIdentity.copyProviderSourceUid(20000, 10490));
    }

    @Test
    public void realSystemPackageFallback() {
        HostIdentity.VirtualPackages none = p -> false;
        // a system package of the phone that no copy carries: ask the real package manager
        assertTrue(RealPackageFallback.mayAskReal("com.samsung.android.kgclient", HOST, none));
        // never the host itself, Google packages (slot logic), virtual packages or junk
        assertFalse(RealPackageFallback.mayAskReal(HOST, HOST, none));
        assertFalse(RealPackageFallback.mayAskReal("com.google.android.gms", HOST, none));
        assertFalse(RealPackageFallback.mayAskReal("com.android.vending", HOST, none));
        assertFalse(RealPackageFallback.mayAskReal("com.example.cloned", HOST, p -> p.equals("com.example.cloned")));
        assertFalse(RealPackageFallback.mayAskReal("x", HOST, none));
        assertFalse(RealPackageFallback.mayAskReal(null, HOST, none));
        // only system apps of the phone are shown, user apps stay hidden from copies
        assertTrue(RealPackageFallback.isSystemApp(1));          // FLAG_SYSTEM
        assertTrue(RealPackageFallback.isSystemApp(1 << 7));     // FLAG_UPDATED_SYSTEM_APP
        assertFalse(RealPackageFallback.isSystemApp(0));
    }

    @Test
    public void adServicesBindsAreRecognised() {
        assertTrue(AdServicesGate.isAdServicesIntent("android.adservices.AD_SERVICES_COMMON_SERVICE", null));
        assertTrue(AdServicesGate.isAdServicesIntent(null, "com.google.android.adservices.api"));
        assertTrue(AdServicesGate.isAdServicesIntent(null, "com.google.android.ext.adservices.api"));
        assertFalse(AdServicesGate.isAdServicesIntent("com.google.android.gms.measurement.START", "com.google.android.gms"));
        assertFalse(AdServicesGate.isAdServicesIntent(null, null));
    }
}
