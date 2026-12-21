package top.niunaijun.blackbox.utils;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * "Is this path free of symlinks?" checks for the engine's own storage.
 *
 * MultiClone 0.2.1: the engine rejected any path whose canonical form differed from its absolute
 * form. The host's own data directory is reached through an alias (ApplicationInfo.dataDir is
 * /data/user/0/&lt;pkg&gt;, which can canonicalize to /data/data/&lt;pkg&gt;. On the CI emulators this
 * happened for every targetSdk 34 build (Android 9 to 16) and for any build on Android 9, never for
 * targetSdk 28 on Android 14+, which is why 0.1.x worked and 0.2.0 did not). Every check then failed, the
 * engine's system services refused to start ("Unsafe uninstall journal directory"), no copies
 * were listed and adding one failed with "User info has not loaded".
 *
 * Here a difference is accepted only inside the alias prefix of a trusted host root; any symlink
 * below that root is still rejected, which is what the checks are for.
 */
public final class CanonicalPaths {
    private static final String TAG = "CanonicalPaths";
    private static volatile List<String> sRoots;
    private static volatile boolean sLogged;

    private CanonicalPaths() {
    }

    /** True when [file] has no symlink below a trusted host root (or no symlink at all). */
    public static boolean isCanonical(File file) throws IOException {
        File absolute = file.getAbsoluteFile();
        String abs = normalize(absolute.getPath());
        String canon = absolute.getCanonicalPath();
        if (abs.equals(canon)) {
            return true;
        }
        List<String> roots = roots();
        List<String> canonicalRoots = new ArrayList<>(roots.size());
        for (String root : roots) {
            canonicalRoots.add(new File(root).getCanonicalPath());
        }
        boolean ok = matches(abs, canon, roots, canonicalRoots);
        if (!sLogged) {
            sLogged = true;
            Log.w(TAG, "path alias: " + abs + " -> " + canon + " accepted=" + ok + " roots=" + roots
                    + " canonicalRoots=" + canonicalRoots);
        }
        return ok;
    }

    /**
     * Pure check: [abs] lies under roots[i] and [canon] equals canonicalRoots[i] + the same
     * relative path. The longest matching root wins.
     */
    static boolean matches(String abs, String canon, List<String> roots, List<String> canonicalRoots) {
        int best = -1;
        for (int i = 0; i < roots.size(); i++) {
            String root = normalize(roots.get(i));
            if ((abs.equals(root) || abs.startsWith(root + "/"))
                    && (best < 0 || root.length() > normalize(roots.get(best)).length())) {
                best = i;
            }
        }
        if (best < 0) {
            return false;
        }
        String root = normalize(roots.get(best));
        String rest = abs.substring(root.length());
        return canon.equals(normalize(canonicalRoots.get(best)) + rest);
    }

    private static List<String> roots() {
        List<String> roots = sRoots;
        if (roots != null) {
            return roots;
        }
        roots = new ArrayList<>();
        try {
            Context context = BlackBoxCore.getContext();
            String pkg = context.getPackageName();
            add(roots, context.getApplicationInfo().dataDir);
            add(roots, context.getFilesDir().getParent());
            add(roots, "/data/user/0/" + pkg);
            add(roots, "/data/data/" + pkg);
            File external = context.getExternalFilesDir(null);
            if (external != null) {
                add(roots, external.getParent());
            }
        } catch (Throwable error) {
            Log.w(TAG, "could not read host roots", error);
        }
        sRoots = roots;
        return roots;
    }

    private static void add(List<String> roots, String path) {
        if (path != null && !path.isEmpty()) {
            String normalized = normalize(new File(path).getAbsolutePath());
            if (!roots.contains(normalized)) {
                roots.add(normalized);
            }
        }
    }

    static String normalize(String path) {
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }
}
