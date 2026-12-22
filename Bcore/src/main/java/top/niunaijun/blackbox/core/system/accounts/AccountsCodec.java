package top.niunaijun.blackbox.core.system.accounts;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Accounts a copy added through the engine's AccountManager (BAccountManagerService), in a form
 * that goes into a backup («بازیابی کامل»): name, type, password, user data, auth tokens,
 * visibility. Before this the backup left them out (docs/backup.md "Not included"), so an app
 * that keeps its sign-in in AccountManager (Google-style authenticators, many messengers' sync
 * accounts) came back signed out even though its files were restored.
 *
 * Own versioned binary format (not android.os.Parcel, whose layout is tied to the Android
 * version that wrote it; a backup must open on another phone / Android version). Pure Java,
 * JVM-tested (AccountsCodecTest).
 */
public final class AccountsCodec {
    private AccountsCodec() {}

    static final int MAGIC = 0x485a4143; // "HZAC"
    static final int VERSION = 1;
    /** No copy needs more; protects restore from a damaged / hostile blob. */
    static final int MAX_ACCOUNTS = 512;
    static final int MAX_MAP = 4096;

    /** One account, independent of android.accounts.Account. */
    public static final class Record {
        public String type;
        public String name;
        public String password;
        public Map<String, String> userData = new LinkedHashMap<>();
        public Map<String, String> authTokens = new LinkedHashMap<>();
        public Map<String, Integer> visibility = new LinkedHashMap<>();
        public long lastAuthenticated;

        public Record() {}

        public Record(String type, String name) {
            this.type = type;
            this.name = name;
        }
    }

    /** The accounts whose type is one of [ownedTypes] (the types the copy's own app authenticates). */
    public static List<Record> owned(Collection<Record> all, Set<String> ownedTypes) {
        List<Record> out = new ArrayList<>();
        if (all == null || ownedTypes == null || ownedTypes.isEmpty()) return out;
        for (Record r : all) {
            if (r != null && r.type != null && r.name != null && ownedTypes.contains(r.type)) out.add(r);
        }
        return out;
    }

    public static byte[] encode(List<Record> records) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(records.size());
        for (Record r : records) {
            writeStr(out, r.type);
            writeStr(out, r.name);
            writeStr(out, r.password);
            writeStrMap(out, r.userData);
            writeStrMap(out, r.authTokens);
            out.writeInt(r.visibility == null ? 0 : r.visibility.size());
            if (r.visibility != null) {
                for (Map.Entry<String, Integer> e : r.visibility.entrySet()) {
                    writeStr(out, e.getKey());
                    out.writeInt(e.getValue() == null ? 0 : e.getValue());
                }
            }
            out.writeLong(r.lastAuthenticated);
        }
        out.flush();
        return bos.toByteArray();
    }

    public static List<Record> decode(byte[] bytes) throws IOException {
        if (bytes == null) throw new IOException("no accounts data");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != MAGIC) throw new IOException("not an accounts blob");
        int v = in.readInt();
        if (v != VERSION) throw new IOException("accounts blob version " + v + " not supported");
        int n = in.readInt();
        if (n < 0 || n > MAX_ACCOUNTS) throw new IOException("bad account count " + n);
        List<Record> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Record r = new Record();
            r.type = readStr(in);
            r.name = readStr(in);
            r.password = readStr(in);
            r.userData = readStrMap(in);
            r.authTokens = readStrMap(in);
            int m = in.readInt();
            if (m < 0 || m > MAX_MAP) throw new IOException("bad visibility size " + m);
            for (int j = 0; j < m; j++) {
                String k = readStr(in);
                int val = in.readInt();
                if (k != null) r.visibility.put(k, val);
            }
            r.lastAuthenticated = in.readLong();
            if (r.type == null || r.name == null) throw new IOException("account without name/type");
            out.add(r);
        }
        if (in.available() != 0) throw new IOException("trailing bytes in accounts blob");
        return out;
    }

    private static void writeStr(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    private static String readStr(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len == -1) return null;
        if (len < 0 || len > (1 << 20)) throw new IOException("bad string length " + len);
        byte[] b = new byte[len];
        in.readFully(b);
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void writeStrMap(DataOutputStream out, Map<String, String> m) throws IOException {
        out.writeInt(m == null ? 0 : m.size());
        if (m == null) return;
        for (Map.Entry<String, String> e : m.entrySet()) {
            writeStr(out, e.getKey());
            writeStr(out, e.getValue());
        }
    }

    private static Map<String, String> readStrMap(DataInputStream in) throws IOException {
        int m = in.readInt();
        if (m < 0 || m > MAX_MAP) throw new IOException("bad map size " + m);
        Map<String, String> out = new LinkedHashMap<>();
        for (int j = 0; j < m; j++) {
            String k = readStr(in);
            String v = readStr(in);
            if (k != null) out.put(k, v);
        }
        return out;
    }
}
