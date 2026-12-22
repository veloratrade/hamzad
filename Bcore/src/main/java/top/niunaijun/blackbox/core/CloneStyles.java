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
 * Presentation metadata of copies (clone switching, phase 1): the accent color of each copy and
 * whether it is pinned («سنجاق», with its pin sequence number), keyed by
 * "&lt;package&gt;@&lt;user&gt;" (as {@link CloneLabels}). One small JSON file in the engine's system dir
 * (blackbox/system/clone-styles.json), separate from every copy's data: it is only ever read and
 * rewritten as a whole and never touches or removes anything else. Every engine process runs as
 * the host's Linux user and can read it: the host UI (cards, shortcuts) and the copy itself (its
 * badged icon in recents). No color = the copy has none yet (callers fall back to gold). The
 * name of a copy stays in {@link CloneLabels}.
 */
public final class CloneStyles {
    private static final String TAG = "CloneStyles";
    private static final String FILE = "clone-styles.json";
    private static final String COLORS = "colors";
    private static final String PINS = "pins";

    private CloneStyles() {
    }

    private static File file() {
        return new File(BEnvironment.getSystemDir(), FILE);
    }

    public static String key(String packageName, int userId) {
        return packageName + "@" + userId;
    }

    private static final class State {
        final Map<String, Integer> colors = new HashMap<>();
        final Map<String, Long> pins = new HashMap<>();
    }

    private static State read() {
        State st = new State();
        try {
            File f = file();
            if (!f.isFile()) return st;
            JSONObject root = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            JSONObject colors = root.optJSONObject(COLORS);
            if (colors != null) {
                Iterator<String> keys = colors.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (colors.opt(k) instanceof Number) st.colors.put(k, colors.optInt(k));
                }
            }
            JSONObject pins = root.optJSONObject(PINS);
            if (pins != null) {
                Iterator<String> keys = pins.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (pins.opt(k) instanceof Number) st.pins.put(k, pins.optLong(k));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read: " + t);
        }
        return st;
    }

    /** Every stored color (key to ARGB). Never throws; unreadable = empty. */
    public static synchronized Map<String, Integer> all() {
        return read().colors;
    }

    /** Pinned copies (key to pin sequence; lower = pinned earlier). Never throws. */
    public static synchronized Map<String, Long> pins() {
        return read().pins;
    }

    /** The copy's accent color, or null when none was stored yet. Never throws. */
    public static Integer color(String packageName, int userId) {
        if (packageName == null) return null;
        return all().get(key(packageName, userId));
    }

    /** Stores [colors] (key to ARGB) over the existing ones. Atomic: a crash leaves old or new. */
    public static synchronized boolean putAll(Map<String, Integer> colors) {
        if (colors == null || colors.isEmpty()) return true;
        State st = read();
        st.colors.putAll(colors);
        return write(st);
    }

    /** Pins the copy with sequence [seq], or unpins it when [seq] is null. */
    public static synchronized boolean setPin(String packageName, int userId, Long seq) {
        State st = read();
        String k = key(packageName, userId);
        if (seq == null) {
            if (st.pins.remove(k) == null) return true;
        } else {
            st.pins.put(k, seq);
        }
        return write(st);
    }

    /**
     * A new copy in a slot that an earlier copy of the same app used starts fresh: no color yet
     * and not pinned (as with {@link CloneLabels#clear}). Only this file's entries are dropped.
     */
    public static synchronized boolean reset(String packageName, int userId) {
        State st = read();
        String k = key(packageName, userId);
        boolean changed = st.colors.remove(k) != null;
        changed |= st.pins.remove(k) != null;
        return !changed || write(st);
    }

    private static boolean write(State st) {
        try {
            File f = file();
            File d = f.getParentFile();
            if (d != null && !d.isDirectory() && !d.mkdirs() && !d.isDirectory()) return false;
            JSONObject c = new JSONObject();
            for (Map.Entry<String, Integer> e : st.colors.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) c.put(e.getKey(), (int) e.getValue());
            }
            JSONObject p = new JSONObject();
            for (Map.Entry<String, Long> e : st.pins.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) p.put(e.getKey(), (long) e.getValue());
            }
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put(COLORS, c);
            root.put(PINS, p);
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
