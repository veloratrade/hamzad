package top.niunaijun.blackbox.utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 0.2.9 (owner: "a copy of Hark signs in, after closing it from Recents it is signed out").
 *
 * Every copy runs under the host's Linux uid, and Android Keystore keys belong to a uid, so all
 * copies (every slot, every app) shared one key list: an alias such as Hark's
 * "hark_better_auth_session_token_v1" was the same key in every copy. When a copy that is
 * signed out cleared its session it deleted that key, and the signed-in copy (still working
 * from memory) could no longer decrypt its stored session on its next cold start.
 *
 * Pure rules (unit tested): a copy's alias A is stored as "hamzad:<userId>:<package>:A".
 * Keys made before this change (no prefix, "legacy") stay readable so nothing signs out on the
 * update, but a copy never deletes one: deleting a legacy alias only hides it from that copy
 * (see {@link HiddenLegacy}), so another copy still using it keeps it.
 */
public final class KeystoreNamespace {

    /** android.system.keystore2.Domain.APP */
    public static final int DOMAIN_APP = 0;
    /** android.system.keystore2.ResponseCode.KEY_NOT_FOUND */
    public static final int KEY_NOT_FOUND = 7;

    static final String ROOT = "hamzad:";

    private final String prefix;

    public KeystoreNamespace(int userId, String packageName) {
        if (packageName == null || packageName.isEmpty()) throw new IllegalArgumentException("package");
        this.prefix = ROOT + userId + ":" + packageName + ":";
    }

    public String prefix() {
        return prefix;
    }

    /** The alias stored in the real keystore for the copy's alias. Idempotent. */
    public String toReal(String alias) {
        if (alias == null) return null;
        if (alias.startsWith(prefix)) return alias;
        return prefix + alias;
    }

    /** The copy's alias for a real one; null when it belongs to another copy. Legacy ones are unchanged. */
    public String toGuest(String real) {
        if (real == null) return null;
        if (real.startsWith(prefix)) return real.substring(prefix.length());
        if (real.startsWith(ROOT)) return null;
        return real;
    }

    /**
     * Which copy a real alias belongs to: {slot, package, the copy's own alias}, or null for a
     * legacy (un-namespaced) or malformed alias. Used by the host to tell which copies keep keys
     * in the phone's hardware (those cannot go into a backup).
     */
    public static String[] owner(String real) {
        if (real == null || !real.startsWith(ROOT)) return null;
        int a = ROOT.length();
        int b = real.indexOf(':', a);
        if (b <= a) return null;
        String slot = real.substring(a, b);
        for (int i = 0; i < slot.length(); i++) if (!Character.isDigit(slot.charAt(i))) return null;
        int c = real.indexOf(':', b + 1);
        if (c <= b + 1 || c == real.length() - 1) return null;
        return new String[]{slot, real.substring(b + 1, c), real.substring(c + 1)};
    }

    /** A key made before 0.2.9 (no namespace) that a copy may still read. */
    public static boolean isLegacy(String real) {
        return real != null && !real.startsWith(ROOT);
    }

    /** A legacy alias the copy may fall back to for [alias] (never for a namespaced name). */
    public boolean mayUseLegacy(String alias, Set<String> hidden) {
        return alias != null && isLegacy(alias) && !alias.startsWith(prefix)
                && (hidden == null || !hidden.contains(alias));
    }

    /**
     * What the copy sees in a listing of the real keystore: its own keys (prefix removed) and
     * legacy keys it has not deleted; other copies' keys are left out. Sorted, without repeats.
     */
    public List<String> visible(Collection<String> realAliases, Set<String> hidden) {
        TreeSet<String> out = new TreeSet<>();
        if (realAliases != null) {
            for (String real : realAliases) {
                String guest = toGuest(real);
                if (guest == null) continue;
                if (isLegacy(real) && hidden != null && hidden.contains(real)) continue;
                out.add(guest);
            }
        }
        return new ArrayList<>(out);
    }

    /** The part of a sorted listing after [startingPastAlias] (IKeystoreService.listEntriesBatched). */
    public static List<String> after(List<String> sorted, String startingPastAlias) {
        if (startingPastAlias == null) return sorted;
        List<String> out = new ArrayList<>();
        for (String s : sorted) {
            if (s.compareTo(startingPastAlias) > 0) out.add(s);
        }
        return out;
    }

    /**
     * Legacy aliases one copy deleted, kept in a file in that copy's own data folder (one alias
     * per line). Only ever appended to; never deletes anything.
     */
    public static final class HiddenLegacy {
        private final File file;
        private Set<String> cache;

        public HiddenLegacy(File file) {
            this.file = file;
        }

        public synchronized Set<String> get() {
            if (cache == null) cache = read(file);
            return cache;
        }

        public synchronized boolean contains(String alias) {
            return get().contains(alias);
        }

        /** Records [alias]; true when it was not recorded before. */
        public synchronized boolean add(String alias) {
            if (alias == null || alias.indexOf('\n') >= 0 || alias.indexOf('\r') >= 0) return false;
            if (!get().add(alias)) return false;
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            try (OutputStream o = new FileOutputStream(file, true)) {
                o.write((alias + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // still hidden for this process
            }
            return true;
        }

        static Set<String> read(File f) {
            Set<String> out = new HashSet<>();
            if (f == null || !f.isFile()) return out;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.isEmpty()) out.add(line);
                }
            } catch (IOException ignored) {
            }
            return out;
        }
    }
}
