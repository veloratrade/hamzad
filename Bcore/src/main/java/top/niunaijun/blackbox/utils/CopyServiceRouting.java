package top.niunaijun.blackbox.utils;

import android.content.ComponentName;
import android.content.Intent;

/**
 * 0.2.10 (GMS smoke API 33 soak, Play services of a copy died: "Not allowed to start service
 * Intent { cmp=com.google.android.gms/.dtdi.lifecycle.LifecycleService } without permission not
 * exported from uid <phone's GMS>"): a startService the engine cannot resolve in the copy's slot
 * was sent to the phone. When it names a package that is installed IN the slot (the copy's own
 * app, or Play services of the slot), the phone's app of that name is the wrong target (it is a
 * different, real app; for its non-exported services the phone throws). Such a start is answered
 * like a service that does not exist (null), which ContextImpl.startService returns without
 * throwing. Starts of other apps' services still go to the phone. Pure.
 */
public final class CopyServiceRouting {
    private CopyServiceRouting() {}

    public interface InSlot {
        boolean has(String packageName);
    }

    /** The package an intent explicitly targets (component first, then setPackage), or null. */
    public static String targetPackage(String componentPackage, String intentPackage) {
        if (componentPackage != null && !componentPackage.isEmpty()) return componentPackage;
        return intentPackage;
    }

    public static String targetPackage(Intent intent) {
        if (intent == null) return null;
        ComponentName c = intent.getComponent();
        return targetPackage(c == null ? null : c.getPackageName(), intent.getPackage());
    }

    /** True: answer "no such service" instead of sending the start to the phone. */
    public static boolean unresolvedStaysInCopy(String targetPkg, String hostPkg, InSlot slot) {
        if (targetPkg == null || targetPkg.isEmpty() || targetPkg.equals(hostPkg) || slot == null) return false;
        try {
            return slot.has(targetPkg);
        } catch (Throwable t) {
            return false;
        }
    }
}
