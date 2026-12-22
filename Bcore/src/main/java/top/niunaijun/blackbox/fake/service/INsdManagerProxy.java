package top.niunaijun.blackbox.fake.service;

/**
 * 0.2.10 (GMS smoke API 37, "com.google.android.gms does not belong to uid <host>"): NsdManager's
 * constructor calls INsdManager.connect(..., context.getOpPackageName()) with the copy's package.
 * The copy's own package is reported as the host's.
 */
public class INsdManagerProxy extends OwnPackageServiceProxy {
    public INsdManagerProxy() {
        super("servicediscovery", "android.net.nsd.INsdManager$Stub");
    }
}
