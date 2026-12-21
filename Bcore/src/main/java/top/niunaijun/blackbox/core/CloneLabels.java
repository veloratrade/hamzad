package top.niunaijun.blackbox.core;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Names the user gave copies («تغییر نام»), one small UTF-8 file per copy in the engine's own
 * system dir (blackbox/system/clone-names/&lt;package&gt;@&lt;user&gt;), so a name lives with the copy's
 * data: it survives app restarts and upgrades and is removed with the copy. Every engine
 * process runs as the host's Linux user and can read it: the host UI (list, shortcuts), the
 * engine server (notification sub-text) and the copy itself (recents label).
 * Callers store names already normalized (CloneNaming.normalize); no file = default name.
 */
public final class CloneLabels {
    private static final String TAG = "CloneLabels";

    private CloneLabels() {
    }

    private static File dir() {
        return new File(BEnvironment.getSystemDir(), "clone-names");
    }

    private static File file(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty() || packageName.contains("/")
                || packageName.contains("..") || userId < 0) {
            return null;
        }
        return new File(dir(), packageName + "@" + userId);
    }

    /** The copy's custom name, or null for the default one. Never throws. */
    public static String get(String packageName, int userId) {
        try {
            File f = file(packageName, userId);
            if (f == null || !f.isFile()) return null;
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            Log.w(TAG, "read " + packageName + "@" + userId + ": " + t);
            return null;
        }
    }

    /** Stores [name] (null/empty = back to the default). Atomic: a crash leaves old or new. */
    public static boolean set(String packageName, int userId, String name) {
        File f = file(packageName, userId);
        if (f == null) return false;
        if (name == null || name.trim().isEmpty()) {
            return !f.exists() || f.delete();
        }
        try {
            File d = dir();
            if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) return false;
            File tmp = new File(d, f.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(name.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return false;
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "write " + packageName + "@" + userId + ": " + t);
            return false;
        }
    }

    public static void clear(String packageName, int userId) {
        set(packageName, userId, null);
        setMuted(packageName, userId, false);
    }

    private static File mutedFile(String packageName, int userId) {
        File f = file(packageName, userId);
        return f == null ? null : new File(f.getParentFile(), f.getName() + ".muted");
    }

    /** «اعلان‌ها» off for this copy: the engine server drops its notifications. Never throws. */
    public static boolean isMuted(String packageName, int userId) {
        try {
            File f = mutedFile(packageName, userId);
            return f != null && f.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean setMuted(String packageName, int userId, boolean muted) {
        try {
            File f = mutedFile(packageName, userId);
            if (f == null) return false;
            if (!muted) return !f.exists() || f.delete();
            File d = f.getParentFile();
            if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) return false;
            return f.exists() || f.createNewFile();
        } catch (Throwable t) {
            Log.w(TAG, "mute " + packageName + "@" + userId + ": " + t);
            return false;
        }
    }
}
