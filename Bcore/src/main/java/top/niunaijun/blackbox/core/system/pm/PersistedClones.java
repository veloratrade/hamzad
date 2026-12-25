package top.niunaijun.blackbox.core.system.pm;

import android.os.Parcel;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.BzFileUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.5: the copies the engine has saved on disk, read WITHOUT the engine server.
 *
 * The main screen asked only the engine server (":black") for its list. When that server was
 * busy or gone (phone, 0.2.4: Google Play services crash-looping in copies, "engine server not
 * answering"), the copies vanished from the screen and could not be opened. The server itself
 * loads its packages from these files (app/<package>/package.conf, one parcel of
 * BPackageSettings with an installed flag per virtual user), so they are the source of truth
 * the list falls back to. Read-only; never writes or deletes anything.
 */
public final class PersistedClones {
    private PersistedClones() {}

    /** package name -> virtual users (slots) it is installed in. Never throws. */
    public static Map<String, TreeSet<Integer>> read() {
        Map<String, TreeSet<Integer>> out = new TreeMap<>();
        File root;
        try {
            root = BEnvironment.getAppRootDir();
        } catch (Throwable t) {
            Slog.w("PersistedClones", "no engine dir: " + t);
            return out;
        }
        File[] dirs = root == null ? null : root.listFiles();
        if (dirs == null) return out;
        for (File dir : dirs) {
            if (!dir.isDirectory() || !isPackageDir(dir.getName())) continue;
            File conf = new File(dir, "package.conf");
            if (!conf.isFile()) continue;
            Parcel parcel = Parcel.obtain();
            try {
                byte[] bytes = BzFileUtils.toByteArray(conf);
                if (bytes == null || bytes.length == 0) continue;
                parcel.unmarshall(bytes, 0, bytes.length);
                parcel.setDataPosition(0);
                BPackageSettings settings = new BPackageSettings(parcel);
                String pkg = settings.pkg != null ? settings.pkg.packageName : dir.getName();
                // 0.2.22: only data/app/<package>; never a quarantined copy of a deleted one.
                if (!dir.getName().equals(pkg)) continue;
                TreeSet<Integer> users = new TreeSet<>();
                for (Map.Entry<Integer, BPackageUserState> e : settings.userState.entrySet()) {
                    if (e.getValue() != null && e.getValue().installed) users.add(e.getKey());
                }
                if (!users.isEmpty()) out.put(pkg, users);
            } catch (Throwable t) {
                Slog.w("PersistedClones", "unreadable " + conf + ": " + t);
            } finally {
                parcel.recycle();
            }
        }
        return out;
    }

    /**
     * 0.2.22: a deleted copy's app dir is renamed to ".blackbox-uninstall-<id>-<package>" in the
     * same folder until its cleanup finishes (deferred when it fails or Hamzad is killed). Its
     * package.conf still lists the deleted slot, so it must never be read as a live copy.
     */
    static boolean isPackageDir(String name) {
        return name != null && !name.isEmpty() && !name.startsWith(".");
    }

    /** [packageName, slot] pairs, sorted. */
    public static List<Object[]> pairs() {
        List<Object[]> list = new ArrayList<>();
        for (Map.Entry<String, TreeSet<Integer>> e : read().entrySet()) {
            for (Integer u : e.getValue()) list.add(new Object[]{e.getKey(), u});
        }
        return Collections.unmodifiableList(list);
    }
}
