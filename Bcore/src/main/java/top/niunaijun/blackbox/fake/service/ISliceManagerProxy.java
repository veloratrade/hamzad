package top.niunaijun.blackbox.fake.service;

/**
 * 0.2.10 (GMS smoke API 35/37, "clean gms30s FAIL" doesNotBelong=2): Google Play services in a
 * copy (NearbySharing) calls ISliceManager.grantSlicePermission(pkg = its own package, toPkg, uri);
 * the system checks pkg against the host uid and refuses with "Package com.google.android.gms does
 * not belong to <host uid>". The copy's own package is reported as the host's; toPkg is untouched.
 */
public class ISliceManagerProxy extends OwnPackageServiceProxy {
    public ISliceManagerProxy() {
        super("slice", "android.app.slice.ISliceManager$Stub");
    }
}
