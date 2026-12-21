package top.niunaijun.blackbox.core.system.pm;

/**
 * Derives split names ("config.arm64_v8a") from split APK paths
 * (".../split_config.arm64_v8a.apk"), the way the platform names installed splits.
 */
public final class SplitNames {
    private SplitNames() {
    }

    public static String[] fromPaths(String[] splitPaths) {
        if (splitPaths == null) {
            return null;
        }
        String[] out = new String[splitPaths.length];
        for (int i = 0; i < splitPaths.length; i++) {
            out[i] = fromPath(splitPaths[i]);
        }
        return out;
    }

    public static String fromPath(String path) {
        if (path == null) {
            return "";
        }
        String name = path;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            name = name.substring(0, name.length() - 4);
        }
        if (name.startsWith("split_")) {
            name = name.substring("split_".length());
        }
        return name;
    }
}
