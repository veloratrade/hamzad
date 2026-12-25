package top.niunaijun.blackbox.core.system.pm;

/**
 * 0.2.22 (delete-wipe smoke case D): decides whether a copy's package must be reloaded before it
 * can be launched, after its phone app was uninstalled and installed again, upgraded or
 * downgraded. Pure, so it is unit-tested.
 */
public final class PackageReloadDecision {
    public enum Reason {
        /** Loaded and current: a missing launch activity is not a reload problem. */
        NONE,
        /** package.conf is on disk but the engine has not loaded it (phone app came back). */
        NOT_LOADED,
        /** The phone app now lives at another code path (reinstall, upgrade or downgrade). */
        CODE_PATH_CHANGED,
        /** Loaded, but the package does not point at its settings (user state unreadable). */
        DETACHED
    }

    private PackageReloadDecision() {
    }

    /**
     * @param loaded        the engine has settings with a package for it
     * @param confOnDisk    its package.conf exists
     * @param systemInstall the copy runs from the phone's own app (installBySystem); assumed when
     *                      not loaded
     * @param loadedPath    code path of the loaded package (null when not loaded)
     * @param phonePath     the phone app's current sourceDir, null when the app is not installed
     * @param attached      the loaded package's mExtras is its settings
     */
    public static Reason decide(boolean loaded, boolean confOnDisk, boolean systemInstall,
                                String loadedPath, String phonePath, boolean attached) {
        if (!loaded) {
            if (!confOnDisk) return Reason.NONE;
            // a copy of a phone app can only be loaded while that app is installed
            return (!systemInstall || phonePath != null) ? Reason.NOT_LOADED : Reason.NONE;
        }
        if (systemInstall && phonePath != null && !phonePath.equals(loadedPath)) {
            return Reason.CODE_PATH_CHANGED;
        }
        if (!attached) return Reason.DETACHED;
        return Reason.NONE;
    }
}
