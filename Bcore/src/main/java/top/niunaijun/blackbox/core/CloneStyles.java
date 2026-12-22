package top.niunaijun.blackbox.core;

import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Presentation metadata of copies (clone switching, phase 1): the accent color of each copy,
 * keyed by "&lt;package&gt;@&lt;user&gt;" (as {@link CloneLabels}). One small JSON file in the engine's
 * system dir (blackbox/system/clone-styles.json), separate from every copy's data: it is only
 * ever read and rewritten as a whole and never touches or removes anything else. Every engine
 * process runs as the host's Linux user and can read it: the host UI (cards, shortcuts) and the
 * copy itself (its badged icon in recents). No entry = the copy has no color yet (callers fall
 * back to gold). The name of a copy stays in {@link CloneLabels}.
 */
public final class CloneStyles {
    private static final String TAG = "CloneStyles";
    private static final String FILE = "clone-styles.json";
    private static final String COLORS = "colors";

    private CloneStyles() {
    }

    private static File file() {
        return new File(BEnvironment.getSystemDir(), FILE);
    }

    public static String key(String packageName, int userId) {
        return packageName + "@" + userId;
    }

    /** Every stored color (key to ARGB). Never throws; unreadable = empty. */
    public static synchronized Map<String, Integer> all() {
        Map<String, Integer> out = new HashMap<>();
        try {
            File f = file();
            if (!f.isFile()) return out;
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JSONObject colors = new JSONObject(s).optJSONObject(COLORS);
            if (colors == null) return out;
            Iterator<String> keys = colors.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (colors.opt(k) instanceof Number) out.put(k, colors.optInt(k));
            }
        } catch (Throwable t) {
            Log.w(TAG, "read: " + t);
        }
        return out;
    }

    /** The copy's accent color, or null when none was stored yet. Never throws. */
    public static Integer color(String packageName, int userId) {
        if (packageName == null) return null;
        return all().get(key(packageName, userId));
    }

    /** Stores [colors] (key to ARGB) over the existing ones. Atomic: a crash leaves old or new. */
    public static synchronized boolean putAll(Map<String, Integer> colors) {
        if (colors == null || colors.isEmpty()) return true;
        Map<String, Integer> merged = all();
        merged.putAll(colors);
        return write(merged);
    }

    /**
     * A new copy in a slot that an earlier copy of the same app used starts with a fresh color
     * (as with {@link CloneLabels#clear}). Only this file's entry is dropped.
     */
    public static synchronized boolean reset(String packageName, int userId) {
        Map<String, Integer> m = all();
        if (m.remove(key(packageName, userId)) == null) return true;
        return write(m);
    }

    private static boolean write(Map<String, Integer> colors) {
        try {
            File f = file();
            File d = f.getParentFile();
            if (d != null && !d.isDirectory() && !d.mkdirs() && !d.isDirectory()) return false;
            JSONObject c = new JSONObject();
            for (Map.Entry<String, Integer> e : colors.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) c.put(e.getKey(), (int) e.getValue());
            }
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put(COLORS, c);
            File tmp = new File(d, FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return false;
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "write: " + t);
            return false;
        }
    }
}
