package top.niunaijun.blackbox.utils;

/**
 * Harden (anti-detection): values a copy sees that must look like a normal install on the
 * phone, never like the engine. Engine markers ("BlackBox" user names, a fixed "BlackBox_Wifi"
 * network, the host package in the running-process list) are well-known clone signatures.
 * Pure, so it is unit tested on the JVM.
 */
public final class GuestDisguise {
    /** Name Android gives the primary user (UserManager answers "Owner" when none is set). */
    public static final String PRIMARY_USER_NAME = "Owner";

    private static final String[] ENGINE_UA_TOKENS = {"BlackBoxCore", "BlackBox", "blackbox"};

    private GuestDisguise() {
    }

    /** Device / profile owner name on a phone no organisation manages: none. */
    public static String deviceOwnerName() {
        return null;
    }

    /** [ua] with any engine token removed (a WebView user agent must be the phone's own). */
    public static String cleanUserAgent(String ua) {
        if (ua == null) return null;
        String out = ua;
        for (String token : ENGINE_UA_TOKENS) {
            out = out.replace(" " + token, "").replace(token, "");
        }
        return out.trim();
    }

    /**
     * pkgList of a copy's own entry in getRunningAppProcesses: the real system lists the host
     * package there; a normal install lists only itself.
     */
    public static String[] runningPkgList(String[] real, String hostPkg, String copyPkg) {
        if (copyPkg == null) return real;
        if (real == null || real.length == 0) return new String[]{copyPkg};
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        out.add(copyPkg);
        for (String p : real) {
            if (p == null) continue;
            if (hostPkg != null && (p.equals(hostPkg) || p.startsWith(hostPkg + ":"))) continue;
            out.add(p);
        }
        return out.toArray(new String[0]);
    }

    /** Whether [s] names the engine or the host (must never reach a copy as a value). */
    public static boolean isEngineMarker(String s, String hostPkg) {
        if (s == null) return false;
        String l = s.toLowerCase(java.util.Locale.ROOT);
        return l.contains("blackbox") || l.contains("niunaijun")
                || (hostPkg != null && !hostPkg.isEmpty() && l.contains(hostPkg.toLowerCase(java.util.Locale.ROOT)));
    }
}
