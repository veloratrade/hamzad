package top.niunaijun.blackbox.core.softks;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The per-copy «بازگردانی کامل حساب» switch: a file "full_restore" in the copy's software
 * keystore folder holding "1" (on) or "0" (off). 0.2.9 final (owner decision 2026-12-22): on
 * for every copy by default, so a missing file means ON; only an explicit "0" (the per-copy
 * switch under «پیشرفته», for an app that has trouble) turns it off. Read by the copy's own
 * process at key creation time. Keys a copy already keeps (in hardware or software) are never
 * touched by this switch.
 */
public final class FullRestoreFlag {
    public static final String FILE = "full_restore";

    private FullRestoreFlag() {}

    public static boolean isOn(File dir) {
        File f = new File(dir, FILE);
        if (!f.isFile()) return true;
        try {
            return !"0".equals(new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII).trim());
        } catch (IOException e) {
            return true;
        }
    }

    /** Whether the copy's folder holds an explicit "0" (the user turned it off). */
    public static boolean isExplicitlyOff(File dir) {
        return !isOn(dir);
    }

    public static void set(File dir, boolean on) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("mkdir " + dir);
        File tmp = new File(dir, FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write((on ? "1" : "0").getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
        if (!tmp.renameTo(new File(dir, FILE))) throw new IOException("could not save " + FILE);
    }
}
