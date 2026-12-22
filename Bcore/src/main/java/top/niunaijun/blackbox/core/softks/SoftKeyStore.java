package top.niunaijun.blackbox.core.softks;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * The software keystore of one copy (full-restore mode): its keys, encrypted at rest with the
 * install's {@link MasterKey} in {@code <dir>/softkeys.bin}.
 *
 * Never deletes key material: deleting a key (or replacing it with a new key of the same alias)
 * keeps the old one as a tombstone that {@link #restoreDeleted} brings back. Nothing purges
 * tombstones. Several processes of one copy may share the file: every change is a
 * read-modify-write under a file lock, and reads reload when the file changed.
 */
public final class SoftKeyStore {
    public static final String FILE = "softkeys.bin";
    private static final int MAGIC = 0x485a534b; // "HZSK"
    private static final int VERSION = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The plain content: keys (live and tombstones) and real-keystore aliases this copy deleted. */
    public static final class State {
        public final List<SoftKey> keys = new ArrayList<>();
        /** Aliases of keys in the real keystore that the copy deleted while in full-restore mode (hidden, never deleted). */
        public final TreeSet<String> hiddenReal = new TreeSet<>();

        SoftKey live(String alias) {
            for (SoftKey k : keys) if (k.isLive() && k.alias.equals(alias)) return k;
            return null;
        }
    }

    private final File dir;
    private final File file;
    private final MasterKey master;
    private State state = new State();
    /** What the loaded state was read from (inode + mtime in ns + size); null = nothing read yet. */
    private String stamp = null;

    public SoftKeyStore(File dir, MasterKey master) {
        this.dir = dir;
        this.file = new File(dir, FILE);
        this.master = master;
    }

    public File file() {
        return file;
    }

    public boolean exists() {
        return file.isFile();
    }

    // ------------------------------------------------------------------ reads

    public synchronized SoftKey live(String alias) throws IOException {
        if (alias == null) return null;
        return fresh().live(alias);
    }

    public synchronized SoftKey byId(long keyId) throws IOException {
        for (SoftKey k : fresh().keys) if (k.isLive() && k.keyId == keyId) return k;
        return null;
    }

    public synchronized List<String> liveAliases() throws IOException {
        TreeSet<String> out = new TreeSet<>();
        for (SoftKey k : fresh().keys) if (k.isLive()) out.add(k.alias);
        return new ArrayList<>(out);
    }

    public synchronized List<SoftKey> tombstones() throws IOException {
        List<SoftKey> out = new ArrayList<>();
        for (SoftKey k : fresh().keys) if (!k.isLive()) out.add(k);
        return out;
    }

    public synchronized boolean isHiddenReal(String alias) throws IOException {
        return alias != null && fresh().hiddenReal.contains(alias);
    }

    public synchronized int liveCount() throws IOException {
        int n = 0;
        for (SoftKey k : fresh().keys) if (k.isLive()) n++;
        return n;
    }

    // ------------------------------------------------------------------ changes

    public interface Change<R> {
        R apply(State s) throws Exception;
    }

    /** A read-modify-write under the file lock. */
    public synchronized <R> R change(Change<R> change) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("mkdir " + dir);
        try (RandomAccessFile lock = new RandomAccessFile(new File(dir, FILE + ".lock"), "rw");
             FileLock ignored = lock.getChannel().lock()) {
            stamp = null;
            State s = fresh();
            R r;
            try {
                r = change.apply(s);
            } catch (IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
            write(s);
            return r;
        }
    }

    /** Adds [key] as the live key of its alias; a live key with that alias becomes a tombstone. */
    public SoftKey put(SoftKey key) throws IOException {
        final long now = System.currentTimeMillis();
        return change(s -> {
            for (int i = 0; i < s.keys.size(); i++) {
                SoftKey k = s.keys.get(i);
                if (k.isLive() && k.alias.equals(key.alias)) s.keys.set(i, k.deleted(now));
            }
            s.keys.add(key);
            s.hiddenReal.remove(key.alias);
            return key;
        });
    }

    /** Soft delete: the live key of [alias] becomes a tombstone. False when there is none. */
    public boolean delete(String alias) throws IOException {
        final long now = System.currentTimeMillis();
        return change(s -> {
            for (int i = 0; i < s.keys.size(); i++) {
                SoftKey k = s.keys.get(i);
                if (k.isLive() && k.alias.equals(alias)) {
                    s.keys.set(i, k.deleted(now));
                    return true;
                }
            }
            return false;
        });
    }

    /** Brings the newest tombstone of [alias] back (a live key of that alias becomes a tombstone). */
    public boolean restoreDeleted(String alias) throws IOException {
        final long now = System.currentTimeMillis();
        return change(s -> {
            int best = -1;
            for (int i = 0; i < s.keys.size(); i++) {
                SoftKey k = s.keys.get(i);
                if (!k.isLive() && k.alias.equals(alias) && (best < 0 || k.deletedAt >= s.keys.get(best).deletedAt)) best = i;
            }
            if (best < 0) return false;
            for (int i = 0; i < s.keys.size(); i++) {
                SoftKey k = s.keys.get(i);
                if (k.isLive() && k.alias.equals(alias)) s.keys.set(i, k.deleted(now));
            }
            s.keys.set(best, s.keys.get(best).restored(now));
            return true;
        });
    }

    public boolean setCertificates(long keyId, byte[] cert, byte[] chain) throws IOException {
        final long now = System.currentTimeMillis();
        return change(s -> {
            for (int i = 0; i < s.keys.size(); i++) {
                SoftKey k = s.keys.get(i);
                if (k.isLive() && k.keyId == keyId) {
                    s.keys.set(i, k.withCertificates(cert != null ? cert : k.certificate, chain, now));
                    return true;
                }
            }
            return false;
        });
    }

    public void hideReal(String alias) throws IOException {
        change(s -> s.hiddenReal.add(alias));
    }

    public void unhideReal(String alias) throws IOException {
        if (!isHiddenReal(alias)) return;
        change(s -> s.hiddenReal.remove(alias));
    }

    /** A key id unused here (random, never 0; the real keystore's ids are random 64-bit too). */
    public static long newKeyId() {
        long id;
        do {
            id = RANDOM.nextLong();
        } while (id == 0 || id == Long.MIN_VALUE);
        return id;
    }

    // ------------------------------------------------------------------ backup

    /** The plain content (for the encrypted backup archive), or null when the copy has no file. */
    public synchronized byte[] exportPlain() throws IOException {
        if (!file.isFile()) return null;
        return serialize(fresh());
    }

    /** Replaces the content with a plain export (restore). An existing file is kept aside first. */
    public void importPlain(byte[] plain, String keepAsideSuffix) throws IOException {
        final State incoming = parse(plain);
        synchronized (this) {
            if (file.isFile()) {
                File aside = new File(dir, FILE + ".before-" + keepAsideSuffix);
                if (!file.renameTo(aside)) throw new IOException("could not keep " + file + " aside");
            }
            change(s -> {
                s.keys.clear();
                s.keys.addAll(incoming.keys);
                s.hiddenReal.clear();
                s.hiddenReal.addAll(incoming.hiddenReal);
                return null;
            });
        }
    }

    // ------------------------------------------------------------------ file

    private State fresh() throws IOException {
        if (!file.isFile()) {
            if (!"none".equals(stamp)) {
                state = new State();
                stamp = "none";
            }
            return state;
        }
        String now = stampOf(file);
        if (!now.equals(stamp)) {
            byte[] sealed = Files.readAllBytes(file.toPath());
            try {
                state = parse(master.open(sealed));
            } catch (GeneralSecurityException e) {
                throw new IOException("software keystore file unreadable: " + e.getMessage(), e);
            }
            stamp = now;
        }
        return state;
    }

    private void write(State s) throws IOException {
        byte[] sealed;
        try {
            sealed = master.seal(serialize(s));
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
        File tmp = new File(dir, FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sealed);
            out.getFD().sync();
        }
        if (!tmp.renameTo(file)) throw new IOException("could not save " + file);
        state = s;
        stamp = stampOf(file);
    }

    private static String stampOf(File f) throws IOException {
        java.nio.file.attribute.BasicFileAttributes a =
                Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes.class);
        return a.fileKey() + "/" + a.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS) + "/" + a.size();
    }

    public static byte[] serialize(State s) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bo);
        o.writeInt(MAGIC);
        o.writeInt(VERSION);
        o.writeInt(s.keys.size());
        for (SoftKey k : s.keys) {
            o.writeUTF(k.alias);
            o.writeLong(k.keyId);
            o.writeInt(k.algorithm);
            o.writeInt(k.securityLevel);
            bytes(o, k.material);
            bytes(o, k.certificate);
            bytes(o, k.certificateChain);
            o.writeInt(k.authorizations.size());
            for (Km.Param p : k.authorizations) {
                o.writeInt(p.tag);
                o.writeInt(p.kind);
                o.writeLong(p.num);
                bytes(o, p.blob);
            }
            o.writeLong(k.createdAt);
            o.writeLong(k.modifiedAt);
            o.writeLong(k.deletedAt);
        }
        o.writeInt(s.hiddenReal.size());
        for (String a : s.hiddenReal) o.writeUTF(a);
        o.flush();
        return bo.toByteArray();
    }

    public static State parse(byte[] plain) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain));
        if (in.readInt() != MAGIC) throw new IOException("not a software keystore");
        int v = in.readInt();
        if (v != VERSION) throw new IOException("software keystore version " + v + " not supported");
        State s = new State();
        int n = count(in.readInt());
        for (int i = 0; i < n; i++) {
            String alias = in.readUTF();
            long id = in.readLong();
            int alg = in.readInt();
            int sl = in.readInt();
            byte[] mat = bytes(in);
            byte[] cert = bytes(in);
            byte[] chain = bytes(in);
            int na = count(in.readInt());
            List<Km.Param> auths = new ArrayList<>(na);
            for (int j = 0; j < na; j++) {
                int tag = in.readInt();
                int kind = in.readInt();
                long num = in.readLong();
                auths.add(new Km.Param(tag, kind, num, bytes(in)));
            }
            long c = in.readLong();
            long m = in.readLong();
            long d = in.readLong();
            s.keys.add(new SoftKey(alias, id, alg, sl, mat, cert, chain, auths, c, m, d));
        }
        int nh = count(in.readInt());
        for (int i = 0; i < nh; i++) s.hiddenReal.add(in.readUTF());
        return s;
    }

    private static int count(int n) throws IOException {
        if (n < 0 || n > 100_000) throw new IOException("bad count " + n);
        return n;
    }

    private static void bytes(DataOutputStream o, byte[] b) throws IOException {
        if (b == null) {
            o.writeInt(-1);
        } else {
            o.writeInt(b.length);
            o.write(b);
        }
    }

    private static byte[] bytes(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        if (n > 16 << 20) throw new IOException("bad length " + n);
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    /** Sorted, for listEntries merges. */
    public static List<String> merge(List<String> a, List<String> b) {
        TreeSet<String> t = new TreeSet<>(a);
        t.addAll(b);
        return Collections.unmodifiableList(new ArrayList<>(t));
    }
}
