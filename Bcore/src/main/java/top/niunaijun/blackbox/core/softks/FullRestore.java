package top.niunaijun.blackbox.core.softks;

import java.io.File;
import java.io.IOException;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Where the software keystore of a copy lives: {@code blackbox/keystore/<slot>/<package>/}
 * (Hamzad's own folder, outside the copy's data, so clearing or reinstalling the app inside the
 * copy never touches it), with the install's master key in {@code blackbox/keystore/.master}.
 * Used by the copy's process (IKeystoreServiceProxy) and by the host (switch, backup, restore).
 */
public final class FullRestore {
    private FullRestore() {}

    private static volatile MasterKey sMaster;

    public static File root() {
        return new File(BEnvironment.getVirtualRoot(), "keystore");
    }

    public static File dir(int slot, String pkg) {
        return new File(new File(root(), String.valueOf(slot)), pkg);
    }

    public static MasterKey master() throws IOException {
        MasterKey m = sMaster;
        if (m == null) {
            synchronized (FullRestore.class) {
                if (sMaster == null) sMaster = MasterKey.load(root());
                m = sMaster;
            }
        }
        return m;
    }

    public static SoftKeyStore store(int slot, String pkg) throws IOException {
        return new SoftKeyStore(dir(slot, pkg), master());
    }

    public static boolean isOn(int slot, String pkg) {
        return FullRestoreFlag.isOn(dir(slot, pkg));
    }

    public static void setOn(int slot, String pkg, boolean on) throws IOException {
        FullRestoreFlag.set(dir(slot, pkg), on);
    }

    /** Plain key list for the encrypted backup, or null when the copy keeps no software keys. */
    public static byte[] exportPlain(int slot, String pkg) throws IOException {
        File d = dir(slot, pkg);
        if (!new File(d, SoftKeyStore.FILE).isFile()) return null;
        return store(slot, pkg).exportPlain();
    }

    /** Restore: writes the key list (re-encrypted with this install's key); an older file is kept aside. */
    public static void importPlain(int slot, String pkg, byte[] plain, String stamp) throws IOException {
        store(slot, pkg).importPlain(plain, stamp);
    }

    public static int liveKeys(int slot, String pkg) {
        try {
            File d = dir(slot, pkg);
            if (!new File(d, SoftKeyStore.FILE).isFile()) return 0;
            return store(slot, pkg).liveCount();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * A copy was removed (or is replaced by a restore): its folder is renamed aside, never
     * deleted, so a new copy in the same slot starts without the old copy's keys.
     */
    public static boolean moveAside(int slot, String pkg, String stamp) {
        File d = dir(slot, pkg);
        if (!d.exists()) return true;
        File dest = new File(new File(root(), "removed"), slot + "/" + pkg + "." + stamp);
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        return d.renameTo(dest);
    }
}
