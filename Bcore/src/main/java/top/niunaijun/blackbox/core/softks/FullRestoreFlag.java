package top.niunaijun.blackbox.core.softks;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The per-copy «بازگردانی کامل حساب» switch: a file "full_restore" in the copy's software
 * keystore folder holding "1" (on) or "0" (off). Missing = off (the default; copies made before
 * this option stay as they were). Read by the copy's own process at key creation time.
 */
public final class FullRestoreFlag {
    public static final String FILE = "full_restore";

    private FullRestoreFlag() {}

    public static boolean isOn(File dir) {
        File f = new File(dir, FILE);
        if (!f.isFile()) return false;
        try {
            return "1".equals(new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII).trim());
        } catch (IOException e) {
            return false;
        }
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
