package top.niunaijun.blackbox.app;

/**
 * fix/service-bind-npe: may a copy's Service / JobService be created in this stub process?
 *
 * bindApplication() can return without binding the process: handleBindApplication leaves
 * mBoundApplication null when the engine server answers no PackageInfo for the copy (it was
 * restarting: "restart:black(pids=[])" in the phone report of Samsung SM-A266B, API 37) or when
 * no package context can be made. Builds up to 0.2.4 then died with "Unable to bind to service
 * ProxyService$P2" (NPE on AppBindData.info); 0.2.5 guarded createService, createJobService still
 * dereferenced it. The copy's component is now refused (null) in both. Plain Java, unit tested.
 */
public final class BindReadiness {
    private BindReadiness() {}

    public static final String NOT_BOUND = "process not bound (bindApplication returned without binding)";
    public static final String NO_LOADED_APK = "process bound without a LoadedApk";

    /** Why a component of the copy cannot be created now, or null when it can. */
    public static String reason(Object boundApplication, Object loadedApk) {
        if (boundApplication == null) return NOT_BOUND;
        if (loadedApk == null) return NO_LOADED_APK;
        return null;
    }

    /** One greppable log line for a refused component (never contains " BIND pkg=", see gms-smoke.sh). */
    public static String refusalLine(String kind, String packageName, String className,
                                     String processName, String reason) {
        return "MultiCloneProc COMPONENT_REFUSED kind=" + kind + " pkg=" + packageName
                + " name=" + className + " process=" + processName + ": " + reason;
    }
}
