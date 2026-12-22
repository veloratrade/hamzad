package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.2.9, owner's phone (API 37): two Hark copies (two slots) shared the host uid's keystore
 * alias "hark_better_auth_session_token_v1"; the signed-out copy deleted it and the signed-in
 * copy lost its session at its next cold start.
 */
public class KeystoreNamespaceTest {
    static final String HARK = "hark_better_auth_session_token_v1";

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void ownerOfARealAlias() {
        String real = new KeystoreNamespace(3, "com.hark.android").toReal(HARK);
        String[] o = KeystoreNamespace.owner(real);
        assertEquals("3", o[0]);
        assertEquals("com.hark.android", o[1]);
        assertEquals(HARK, o[2]);
        assertEquals("a:b", KeystoreNamespace.owner("hamzad:0:x.y:a:b")[2]);
        assertNull(KeystoreNamespace.owner(HARK));
        assertNull(KeystoreNamespace.owner("hamzad:x:com.a:k"));
        assertNull(KeystoreNamespace.owner("hamzad::com.a:k"));
        assertNull(KeystoreNamespace.owner("hamzad:1:com.a:"));
        assertNull(KeystoreNamespace.owner("hamzad:1:com.a"));
        assertNull(KeystoreNamespace.owner(null));
    }

    @Test public void eachCopyHasItsOwnRealAlias() {
        KeystoreNamespace slot0 = new KeystoreNamespace(0, "com.hark.android");
        KeystoreNamespace slot3 = new KeystoreNamespace(3, "com.hark.android");
        KeystoreNamespace other = new KeystoreNamespace(0, "com.example.app");
        assertFalse(slot0.toReal(HARK).equals(slot3.toReal(HARK)));
        assertFalse(slot0.toReal(HARK).equals(other.toReal(HARK)));
        assertEquals("hamzad:0:com.hark.android:" + HARK, slot0.toReal(HARK));
    }

    @Test public void toRealIsIdempotentAndReversible() {
        KeystoreNamespace ns = new KeystoreNamespace(2, "com.hark.android");
        String real = ns.toReal(HARK);
        assertEquals(real, ns.toReal(real));
        assertEquals(HARK, ns.toGuest(real));
        assertNull(ns.toReal(null));
    }

    @Test public void otherCopiesKeysAreInvisible() {
        KeystoreNamespace slot0 = new KeystoreNamespace(0, "com.hark.android");
        KeystoreNamespace slot3 = new KeystoreNamespace(3, "com.hark.android");
        assertNull(slot0.toGuest(slot3.toReal(HARK)));
    }

    @Test public void listingShowsOwnAndLegacyButNotOthersOrHidden() {
        KeystoreNamespace slot0 = new KeystoreNamespace(0, "com.hark.android");
        KeystoreNamespace slot3 = new KeystoreNamespace(3, "com.hark.android");
        List<String> real = Arrays.asList(
                slot0.toReal("own_key"), slot3.toReal("foreign_key"), "legacy_key", "legacy_hidden",
                slot0.toReal("legacy_key"));
        Set<String> hidden = new HashSet<>(Collections.singletonList("legacy_hidden"));
        assertEquals(Arrays.asList("legacy_key", "own_key"), slot0.visible(real, hidden));
    }

    @Test public void legacyFallbackOnlyForPlainNotHiddenAliases() {
        KeystoreNamespace ns = new KeystoreNamespace(0, "com.hark.android");
        Set<String> hidden = new HashSet<>(Collections.singletonList("gone"));
        assertTrue(ns.mayUseLegacy(HARK, hidden));
        assertFalse(ns.mayUseLegacy("gone", hidden));
        assertFalse(ns.mayUseLegacy(ns.toReal(HARK), hidden));
        assertFalse(ns.mayUseLegacy("hamzad:5:x.y:z", hidden));
        assertFalse(ns.mayUseLegacy(null, hidden));
    }

    @Test public void batchedListingContinuesAfterLastAlias() {
        List<String> all = Arrays.asList("a", "b", "c");
        assertEquals(all, KeystoreNamespace.after(all, null));
        assertEquals(Arrays.asList("c"), KeystoreNamespace.after(all, "b"));
        assertTrue(KeystoreNamespace.after(all, "c").isEmpty());
    }

    @Test public void hiddenLegacyIsPersistedAndOnlyAppended() throws Exception {
        File f = new File(tmp.getRoot(), "no_backup/.hamzad_keystore_legacy_deleted");
        KeystoreNamespace.HiddenLegacy h = new KeystoreNamespace.HiddenLegacy(f);
        assertFalse(h.contains(HARK));
        assertTrue(h.add(HARK));
        assertFalse(h.add(HARK));
        assertFalse(h.add("bad\nalias"));
        assertTrue(new KeystoreNamespace.HiddenLegacy(f).contains(HARK));
        assertEquals(1, new KeystoreNamespace.HiddenLegacy(f).get().size());
    }

    @Test(expected = IllegalArgumentException.class)
    public void needsAPackage() {
        new KeystoreNamespace(0, "");
    }
}
