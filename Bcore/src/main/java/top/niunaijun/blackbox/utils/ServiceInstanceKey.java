package top.niunaijun.blackbox.utils;

/**
 * One Service object per component per process, like Android (ActiveServices keeps one
 * ServiceRecord per ComponentName; onBind runs once per distinct Intent filter).
 *
 * The copy's dispatcher used to key Service objects by the whole Intent
 * (Intent.FilterComparison), so a bind with an action and a start with only the component
 * created two objects of the same Service class and ran onCreate twice in one process.
 * GMS 25.08+ GoogleLocationManagerChimeraService.onCreate starts itself with a
 * component-only Intent while clients bind it with ...GoogleLocationManagerService.START;
 * the second onCreate starts a second fused-location engine against the process-wide
 * stationary throttler, whose start() is checkState(!started) -> highpool
 * IllegalStateException in gms.persistent, crash loop, LocationServices API_UNAVAILABLE
 * (GMS smoke API 36, runs 51853932083 / 51859567322).
 */
public final class ServiceInstanceKey {
    private ServiceInstanceKey() {
    }

    /**
     * Key of the Service object for a component, or {@code fallback} when the component is
     * unknown (no ServiceInfo and no explicit component on the Intent).
     */
    public static String of(String packageName, String className, String fallback) {
        if (packageName == null || packageName.isEmpty() || className == null || className.isEmpty()) {
            return fallback == null ? null : "intent:" + fallback;
        }
        String cls = className.startsWith(".") ? packageName + className : className;
        return "cmp:" + packageName + "/" + cls;
    }
}
