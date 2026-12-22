package top.niunaijun.blackbox.core.softks;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Hamzad's per-install key for the software keystore files at rest: 32 random bytes in
 * {@code <root>/.master}, created once, never sent anywhere and never part of a backup (a
 * backup carries the key list re-encrypted with the account's backup key instead). The host app
 * has allowBackup=false, so Android's own backup does not copy it either. Protection at rest is
 * the app sandbox: anyone who can read Hamzad's private folder can read both files.
 */
public final class MasterKey {
    public static final String FILE = ".master";
    private static final byte[] MAGIC = {'H', 'Z', 'S', 'K'};
    private static final byte VERSION = 1;
    private static final byte[] AAD = "hamzad-softkeys-v1".getBytes();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    private MasterKey(byte[] key) {
        this.key = key;
    }

    public static MasterKey of(byte[] key) {
        if (key == null || key.length != 32) throw new IllegalArgumentException("master key");
        return new MasterKey(key.clone());
    }

    /** Loads the key in {@code root}, creating it the first time (under a file lock: one key per install). */
    public static synchronized MasterKey load(File root) throws IOException {
        File f = new File(root, FILE);
        if (f.isFile() && f.length() == 32) return new MasterKey(Files.readAllBytes(f.toPath()));
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) throw new IOException("mkdir " + root);
        try (RandomAccessFile lock = new RandomAccessFile(new File(root, FILE + ".lock"), "rw");
             FileLock ignored = lock.getChannel().lock()) {
            if (!(f.isFile() && f.length() == 32)) {
                byte[] k = new byte[32];
                RANDOM.nextBytes(k);
                File tmp = new File(root, FILE + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(k);
                    out.getFD().sync();
                }
                if (!tmp.renameTo(f)) throw new IOException("could not save " + f);
            }
        }
        byte[] stored = Files.readAllBytes(f.toPath());
        if (stored.length != 32) throw new IOException("bad master key file");
        return new MasterKey(stored);
    }

    public byte[] seal(byte[] plain) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(AAD);
        byte[] ct = c.doFinal(plain);
        ByteBuffer b = ByteBuffer.allocate(MAGIC.length + 1 + nonce.length + ct.length);
        b.put(MAGIC).put(VERSION).put(nonce).put(ct);
        return b.array();
    }

    public byte[] open(byte[] sealed) throws GeneralSecurityException {
        if (sealed == null || sealed.length < MAGIC.length + 1 + 12 + 16
                || !Arrays.equals(Arrays.copyOf(sealed, MAGIC.length), MAGIC) || sealed[MAGIC.length] != VERSION) {
            throw new GeneralSecurityException("not a software keystore file");
        }
        int off = MAGIC.length + 1;
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, sealed, off, 12));
        c.updateAAD(AAD);
        return c.doFinal(sealed, off + 12, sealed.length - off - 12);
    }
}
