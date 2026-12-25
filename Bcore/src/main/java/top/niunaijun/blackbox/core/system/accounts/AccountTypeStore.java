package top.niunaijun.blackbox.core.system.accounts;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 0.2.22: remembers which AccountManager account types each cloned package authenticates, written
 * when the package is cloned (and whenever its authenticators are read). Deleting a copy whose
 * phone app is uninstalled used to leave its accounts behind: the authenticator cache is read from
 * the phone app, so with the app gone the copy "owned" no types. With this record the delete (and
 * the trash) still find and purge them. One small text file per package, one type per line.
 */
public final class AccountTypeStore {
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*");
    private final File mDir;

    public AccountTypeStore(File dir) {
        mDir = dir;
    }

    static boolean isPackageName(String packageName) {
        return packageName != null && packageName.length() <= 255 && PACKAGE.matcher(packageName).matches();
    }

    private File fileOf(String packageName) {
        return new File(mDir, packageName + ".types");
    }

    /** Remembered types of [packageName]; empty when none or unreadable. */
    public synchronized Set<String> read(String packageName) {
        Set<String> out = new TreeSet<>();
        if (!isPackageName(packageName)) return out;
        File f = fileOf(packageName);
        if (!f.isFile()) return out;
        try {
            for (String line : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                String t = line.trim();
                if (!t.isEmpty()) out.add(t);
            }
        } catch (IOException | RuntimeException e) {
            out.clear();
        }
        return out;
    }

    /** Adds [types] to what is remembered for [packageName]. Returns false when it could not be saved. */
    public synchronized boolean remember(String packageName, Collection<String> types) {
        if (!isPackageName(packageName) || types == null || types.isEmpty()) return true;
        Set<String> all = read(packageName);
        boolean grew = false;
        for (String t : types) {
            if (t == null) continue;
            String v = t.trim();
            if (v.isEmpty() || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) continue;
            grew |= all.add(v);
        }
        if (!grew) return true;
        StringBuilder sb = new StringBuilder();
        for (String t : all) sb.append(t).append('\n');
        if (!mDir.isDirectory() && !mDir.mkdirs() && !mDir.isDirectory()) return false;
        File target = fileOf(packageName);
        File tmp = new File(mDir, packageName + ".types.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            return false;
        }
        return true;
    }

    /** Forgets [packageName] (its last copy was purged). */
    public synchronized void forget(String packageName) {
        if (!isPackageName(packageName)) return;
        fileOf(packageName).delete();
    }
}
