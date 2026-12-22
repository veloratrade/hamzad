package top.niunaijun.blackbox.core.softks;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/** Full restore: the software keystore (JVM, no Android). */
public class SoftKeystoreTest {
    private static File tmp() throws Exception {
        return Files.createTempDirectory("softks").toFile();
    }

    private static MasterKey master() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        return MasterKey.of(k);
    }

    /** What AndroidKeyStoreKeyGeneratorSpi sends for AES/GCM/NoPadding, ENCRYPT|DECRYPT. */
    static List<Km.Param> aesGcm(int bits) {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_KEY_SIZE, bits));
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_AES));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_ENCRYPT));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_DECRYPT));
        p.add(Km.Param.of(Km.TAG_MIN_MAC_LENGTH, 96));
        p.add(Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_GCM));
        p.add(Km.Param.of(Km.TAG_PADDING, Km.PAD_NONE));
        p.add(Km.Param.bool(Km.TAG_NO_AUTH_REQUIRED));
        return p;
    }

    static List<Km.Param> op(int purpose, Km.Param... more) {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_PURPOSE, purpose));
        p.addAll(Arrays.asList(more));
        return p;
    }

    private static byte[] gcm(SoftKey k, int purpose, byte[] nonce, byte[] aad, byte[] data, List<Km.Param> out) throws Exception {
        List<Km.Param> o = op(purpose, Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_GCM), Km.Param.of(Km.TAG_PADDING, Km.PAD_NONE),
                Km.Param.of(Km.TAG_MAC_LENGTH, 128));
        if (nonce != null) o.add(Km.Param.bytes(Km.TAG_NONCE, nonce));
        SoftCrypto.Op op = SoftCrypto.begin(k, o);
        if (out != null) out.addAll(op.outParams);
        if (aad != null) op.updateAad(aad);
        byte[] first = op.update(Arrays.copyOf(data, data.length / 2));
        byte[] rest = op.finish(Arrays.copyOfRange(data, data.length / 2, data.length), null);
        byte[] all = Arrays.copyOf(first, first.length + rest.length);
        System.arraycopy(rest, 0, all, first.length, rest.length);
        return all;
    }

    @Test
    public void aesRoundTripSurvivesReload() throws Exception {
        File dir = tmp();
        MasterKey mk = master();
        SoftKeyStore store = new SoftKeyStore(dir, mk);
        SoftKey k = store.put(SoftCrypto.generate("hark_better_auth_session_token_v1", aesGcm(256), Km.SL_TEE, 1000));
        assertEquals(32, k.material.length);
        assertEquals(Integer.valueOf(Km.ORIGIN_GENERATED), Km.intOf(k.authorizations, Km.TAG_ORIGIN));
        assertEquals(Integer.valueOf(256), Km.intOf(k.authorizations, Km.TAG_KEY_SIZE));

        List<Km.Param> out = new ArrayList<>();
        byte[] plain = "session-token-xyz".getBytes(StandardCharsets.UTF_8);
        byte[] ct = gcm(k, Km.PURPOSE_ENCRYPT, null, "aad".getBytes(), plain, out);
        Km.Param nonce = Km.find(out, Km.TAG_NONCE);
        assertNotNull("keystore makes the GCM nonce", nonce);
        assertEquals(12, nonce.blob.length);
        assertEquals(plain.length + 16, ct.length);

        // the file is encrypted at rest
        byte[] onDisk = Files.readAllBytes(new File(dir, SoftKeyStore.FILE).toPath());
        assertFalse(new String(onDisk, StandardCharsets.ISO_8859_1).contains("hark_better_auth"));

        // a new process: reload from the file and decrypt
        SoftKeyStore again = new SoftKeyStore(dir, mk);
        SoftKey k2 = again.live("hark_better_auth_session_token_v1");
        assertNotNull(k2);
        assertEquals(k.keyId, k2.keyId);
        assertNotNull(again.byId(k.keyId));
        assertArrayEquals(plain, gcm(k2, Km.PURPOSE_DECRYPT, nonce.blob, "aad".getBytes(), ct, null));

        // tampering is VERIFICATION_FAILED (the provider turns it into AEADBadTagException)
        ct[3] ^= 1;
        try {
            gcm(k2, Km.PURPOSE_DECRYPT, nonce.blob, "aad".getBytes(), ct, null);
            fail();
        } catch (Km.Error e) {
            assertEquals(Km.ERR_VERIFICATION_FAILED, e.code);
        }
        // a randomized-encryption key refuses a caller nonce, like KeyMint
        try {
            gcm(k2, Km.PURPOSE_ENCRYPT, new byte[12], null, plain, null);
            fail();
        } catch (Km.Error e) {
            assertEquals(Km.ERR_CALLER_NONCE_PROHIBITED, e.code);
        }
        // the store file opens only with this install's key
        try {
            new SoftKeyStore(dir, master()).live("x");
            fail();
        } catch (java.io.IOException expected) {
            // expected
        }
    }

    @Test
    public void aesCbcPkcs7And128() throws Exception {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_KEY_SIZE, 128));
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_AES));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_ENCRYPT));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_DECRYPT));
        p.add(Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_CBC));
        p.add(Km.Param.of(Km.TAG_PADDING, Km.PAD_PKCS7));
        SoftKey k = SoftCrypto.generate("cbc", p, Km.SL_TEE, 1);
        byte[] plain = new byte[100];
        new SecureRandom().nextBytes(plain);
        SoftCrypto.Op e = SoftCrypto.begin(k, op(Km.PURPOSE_ENCRYPT, Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_CBC),
                Km.Param.of(Km.TAG_PADDING, Km.PAD_PKCS7)));
        byte[] iv = Km.find(e.outParams, Km.TAG_NONCE).blob;
        assertEquals(16, iv.length);
        byte[] a = e.update(plain);
        byte[] b = e.finish(null, null);
        byte[] ct = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, ct, a.length, b.length);
        // same result as plain javax AES/CBC/PKCS5Padding with the raw key
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k.material, "AES"), new javax.crypto.spec.IvParameterSpec(iv));
        assertArrayEquals(plain, c.doFinal(ct));
        SoftCrypto.Op d = SoftCrypto.begin(k, op(Km.PURPOSE_DECRYPT, Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_CBC),
                Km.Param.of(Km.TAG_PADDING, Km.PAD_PKCS7), Km.Param.bytes(Km.TAG_NONCE, iv)));
        assertArrayEquals(plain, d.finish(ct, null));
        // GCM is not authorized for this key
        try {
            SoftCrypto.begin(k, op(Km.PURPOSE_ENCRYPT, Km.Param.of(Km.TAG_BLOCK_MODE, Km.MODE_GCM)));
            fail();
        } catch (Km.Error x) {
            assertEquals(Km.ERR_INCOMPATIBLE_BLOCK_MODE, x.code);
        }
    }

    @Test
    public void hmacSha256() throws Exception {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_KEY_SIZE, 256));
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_HMAC));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_SIGN));
        p.add(Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256));
        p.add(Km.Param.of(Km.TAG_MIN_MAC_LENGTH, 256));
        SoftKey k = SoftCrypto.generate("mac", p, Km.SL_TEE, 1);
        SoftCrypto.Op op = SoftCrypto.begin(k, op(Km.PURPOSE_SIGN, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256),
                Km.Param.of(Km.TAG_MAC_LENGTH, 256)));
        op.update("hello ".getBytes());
        byte[] mac = op.finish("world".getBytes(), null);
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(k.material, "HmacSHA256"));
        assertArrayEquals(m.doFinal("hello world".getBytes()), mac);
    }

    private static X509Certificate cert(SoftKey k) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(k.certificate));
    }

    @Test
    public void ecSignWithSelfSignedCertificate() throws Exception {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_EC));
        p.add(Km.Param.of(Km.TAG_KEY_SIZE, 256));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_SIGN));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_VERIFY));
        p.add(Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256));
        p.add(Km.Param.bytes(Km.TAG_CERTIFICATE_SERIAL, BigInteger.valueOf(7).toByteArray()));
        p.add(Km.Param.of(Km.TAG_CERTIFICATE_NOT_BEFORE, 0));
        p.add(Km.Param.of(Km.TAG_CERTIFICATE_NOT_AFTER, 2461449600000L));
        SoftKey k = SoftCrypto.generate("ec", p, Km.SL_TEE, 1);
        X509Certificate c = cert(k);
        c.verify(c.getPublicKey()); // self-signed by the key
        assertEquals(BigInteger.valueOf(7), c.getSerialNumber());
        assertEquals("CN=Android Keystore Key", c.getSubjectX500Principal().getName());
        assertEquals(Integer.valueOf(Km.CURVE_P256), Km.intOf(k.authorizations, Km.TAG_EC_CURVE));
        assertNull("certificate params are not key characteristics", Km.find(k.authorizations, Km.TAG_CERTIFICATE_SERIAL));

        SoftCrypto.Op s = SoftCrypto.begin(k, op(Km.PURPOSE_SIGN, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256)));
        byte[] sig = s.finish("data".getBytes(), null);
        Signature v = Signature.getInstance("SHA256withECDSA");
        v.initVerify(c.getPublicKey());
        v.update("data".getBytes());
        assertTrue(v.verify(sig));
        SoftCrypto.Op ver = SoftCrypto.begin(k, op(Km.PURPOSE_VERIFY, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256)));
        ver.finish("data".getBytes(), sig);
    }

    @Test
    public void ecImportDerivesThePublicKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        java.security.KeyPair kp = g.generateKeyPair();
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_EC));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_SIGN));
        p.add(Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_NONE));
        SoftKey k = SoftCrypto.importKey("imp", p, kp.getPrivate().getEncoded(), Km.SL_TEE, 1);
        assertArrayEquals(kp.getPublic().getEncoded(), cert(k).getPublicKey().getEncoded());
        assertEquals(Integer.valueOf(Km.ORIGIN_IMPORTED), Km.intOf(k.authorizations, Km.TAG_ORIGIN));
    }

    @Test
    public void rsaSignAndOaepDecrypt() throws Exception {
        List<Km.Param> p = new ArrayList<>();
        p.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_RSA));
        p.add(Km.Param.of(Km.TAG_KEY_SIZE, 2048));
        p.add(Km.Param.of(Km.TAG_RSA_PUBLIC_EXPONENT, 65537));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_SIGN));
        p.add(Km.Param.of(Km.TAG_PURPOSE, Km.PURPOSE_DECRYPT));
        p.add(Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256));
        p.add(Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_PKCS1_SIGN));
        p.add(Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_OAEP));
        p.add(Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_PSS));
        SoftKey k = SoftCrypto.generate("rsa", p, Km.SL_TEE, 1);
        PublicKey pub = cert(k).getPublicKey();

        SoftCrypto.Op s = SoftCrypto.begin(k, op(Km.PURPOSE_SIGN, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256),
                Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_PKCS1_SIGN)));
        s.update("abc".getBytes());
        byte[] sig = s.finish(null, null);
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(pub);
        v.update("abc".getBytes());
        assertTrue(v.verify(sig));

        SoftCrypto.Op pss = SoftCrypto.begin(k, op(Km.PURPOSE_SIGN, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256),
                Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_PSS)));
        assertEquals(256, pss.finish("abc".getBytes(), null).length);

        Cipher enc = Cipher.getInstance("RSA/ECB/OAEPPadding");
        enc.init(Cipher.ENCRYPT_MODE, pub, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT));
        byte[] ct = enc.doFinal("secret".getBytes());
        SoftCrypto.Op d = SoftCrypto.begin(k, op(Km.PURPOSE_DECRYPT, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA256),
                Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_OAEP)));
        assertArrayEquals("secret".getBytes(), d.finish(ct, null));
        // encrypt is not one of its purposes, sign with an unauthorized digest is refused
        try {
            SoftCrypto.begin(k, op(Km.PURPOSE_SIGN, Km.Param.of(Km.TAG_DIGEST, Km.DIGEST_SHA512),
                    Km.Param.of(Km.TAG_PADDING, Km.PAD_RSA_PKCS1_SIGN)));
            fail();
        } catch (Km.Error e) {
            assertEquals(Km.ERR_INCOMPATIBLE_DIGEST, e.code);
        }
    }

    @Test
    public void softDeleteKeepsTheKeyAndRestores() throws Exception {
        File dir = tmp();
        MasterKey mk = master();
        SoftKeyStore store = new SoftKeyStore(dir, mk);
        SoftKey k = store.put(SoftCrypto.generate("a", aesGcm(256), Km.SL_TEE, 1));
        assertTrue(store.delete("a"));
        assertNull(store.live("a"));
        assertNull(store.byId(k.keyId));
        assertFalse(store.liveAliases().contains("a"));
        assertFalse("nothing left to delete", store.delete("a"));
        List<SoftKey> tomb = new SoftKeyStore(dir, mk).tombstones();
        assertEquals(1, tomb.size());
        assertArrayEquals("material kept", k.material, tomb.get(0).material);
        assertTrue(tomb.get(0).deletedAt > 0);

        // replacing by a new key of the same alias keeps the old one too
        SoftKey k2 = store.put(SoftCrypto.generate("a", aesGcm(128), Km.SL_TEE, 2));
        SoftKey k3 = store.put(SoftCrypto.generate("a", aesGcm(128), Km.SL_TEE, 3));
        assertEquals(k3.keyId, store.live("a").keyId);
        assertEquals(2, store.tombstones().size());

        // restore brings back the newest tombstone (k2); the live one (k3) becomes a tombstone
        assertTrue(store.restoreDeleted("a"));
        assertEquals(k2.keyId, new SoftKeyStore(dir, mk).live("a").keyId);
        assertEquals(2, store.tombstones().size());
        assertFalse(store.restoreDeleted("nope"));

        // hidden real-keystore aliases (deleted by the copy, never really deleted)
        store.hideReal("old_hw_key");
        assertTrue(new SoftKeyStore(dir, mk).isHiddenReal("old_hw_key"));
        store.unhideReal("old_hw_key");
        assertFalse(store.isHiddenReal("old_hw_key"));
    }

    @Test
    public void twoStoreObjectsOnOneFileSeeEachOther() throws Exception {
        File dir = tmp();
        MasterKey mk = master();
        SoftKeyStore p1 = new SoftKeyStore(dir, mk);
        SoftKeyStore p2 = new SoftKeyStore(dir, mk);
        p1.put(SoftCrypto.generate("one", aesGcm(256), Km.SL_TEE, 1));
        assertNotNull(p2.live("one"));
        p2.put(SoftCrypto.generate("two", aesGcm(256), Km.SL_TEE, 1));
        assertEquals(Arrays.asList("one", "two"), p1.liveAliases());
        p1.delete("one");
        assertEquals(Arrays.asList("two"), p2.liveAliases());
    }

    @Test
    public void backupExportImportToAnotherInstall() throws Exception {
        File dir = tmp();
        SoftKeyStore store = new SoftKeyStore(dir, master());
        assertNull("no file, nothing to back up", store.exportPlain());
        SoftKey k = store.put(SoftCrypto.generate("s", aesGcm(256), Km.SL_TEE, 1));
        List<Km.Param> out = new ArrayList<>();
        byte[] ct = gcm(k, Km.PURPOSE_ENCRYPT, null, null, "v".getBytes(), out);
        byte[] plain = store.exportPlain();

        // a new install has another master key; restore writes the list with it
        File dir2 = tmp();
        MasterKey other = master();
        new File(dir2, SoftKeyStore.FILE).getParentFile().mkdirs();
        Files.write(new File(dir2, SoftKeyStore.FILE).toPath(), "old".getBytes()); // a file already there is kept aside
        SoftKeyStore restored = new SoftKeyStore(dir2, other);
        restored.importPlain(plain, "20261222");
        assertTrue(new File(dir2, SoftKeyStore.FILE + ".before-20261222").isFile());
        SoftKey r = new SoftKeyStore(dir2, other).live("s");
        assertNotNull(r);
        assertArrayEquals("v".getBytes(), gcm(r, Km.PURPOSE_DECRYPT, Km.find(out, Km.TAG_NONCE).blob, null, ct, null));
    }

    @Test
    public void masterKeyIsCreatedOnceAndSealsTamperProof() throws Exception {
        File root = tmp();
        MasterKey a = MasterKey.load(root);
        MasterKey b = MasterKey.load(root);
        byte[] sealed = a.seal("x".getBytes());
        assertArrayEquals("x".getBytes(), b.open(sealed));
        sealed[sealed.length - 1] ^= 1;
        try {
            b.open(sealed);
            fail();
        } catch (java.security.GeneralSecurityException expected) {
            // expected
        }
    }

    @Test
    public void routingRules() {
        assertFalse("off: real keystore as before", SoftKeyRouting.forNewKey(false, aesGcm(256), false).software());
        assertTrue(SoftKeyRouting.forNewKey(true, aesGcm(256), false).software());
        List<Km.Param> att = new ArrayList<>(aesGcm(256));
        att.add(Km.Param.bytes(Km.TAG_ATTESTATION_CHALLENGE, new byte[]{1}));
        assertFalse(SoftKeyRouting.forNewKey(true, att, false).software());
        assertFalse(SoftKeyRouting.forNewKey(true, aesGcm(256), true).software());
        List<Km.Param> bio = new ArrayList<>(aesGcm(256));
        bio.add(Km.Param.of(Km.TAG_USER_SECURE_ID, 42));
        bio.add(Km.Param.of(Km.TAG_USER_AUTH_TYPE, 2));
        assertFalse("fingerprint-bound keys stay in hardware", SoftKeyRouting.forNewKey(true, bio, false).software());
        List<Km.Param> des = new ArrayList<>();
        des.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_3DES));
        assertFalse(SoftKeyRouting.forNewKey(true, des, false).software());
        List<Km.Param> x25519 = new ArrayList<>();
        x25519.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_EC));
        x25519.add(Km.Param.of(Km.TAG_EC_CURVE, Km.CURVE_25519));
        assertFalse(SoftKeyRouting.forNewKey(true, x25519, false).software());
        List<Km.Param> ec = new ArrayList<>();
        ec.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_EC));
        ec.add(Km.Param.of(Km.TAG_KEY_SIZE, 384));
        assertTrue(SoftKeyRouting.forNewKey(true, ec, false).software());
        List<Km.Param> hmac = new ArrayList<>();
        hmac.add(Km.Param.of(Km.TAG_ALGORITHM, Km.ALG_HMAC));
        hmac.add(Km.Param.of(Km.TAG_KEY_SIZE, 256));
        assertTrue(SoftKeyRouting.forNewKey(true, hmac, false).software());
    }

    @Test
    public void toggleFileDefaultsOn() throws Exception {
        File dir = new File(tmp(), "0/com.hark.android");
        assertTrue("0.2.9 final: on by default (no file)", FullRestoreFlag.isOn(dir));
        assertFalse("reading never creates the folder", dir.exists());
        FullRestoreFlag.set(dir, true);
        assertTrue(FullRestoreFlag.isOn(dir));
        FullRestoreFlag.set(dir, false);
        assertFalse(FullRestoreFlag.isOn(dir));
        assertTrue("turning off keeps the file (and every key)", new File(dir, FullRestoreFlag.FILE).isFile());
        assertTrue(FullRestoreFlag.isExplicitlyOff(dir));
        FullRestoreFlag.set(dir, true);
        assertTrue(FullRestoreFlag.isOn(dir));
    }

    @Test
    public void storeFormatRoundTrip() throws Exception {
        SoftKeyStore.State s = new SoftKeyStore.State();
        s.keys.add(SoftCrypto.generate("ünï", aesGcm(256), Km.SL_STRONGBOX, 5).deleted(9));
        s.hiddenReal.add("h");
        SoftKeyStore.State t = SoftKeyStore.parse(SoftKeyStore.serialize(s));
        assertEquals("ünï", t.keys.get(0).alias);
        assertEquals(9, t.keys.get(0).deletedAt);
        assertEquals(Km.SL_STRONGBOX, t.keys.get(0).securityLevel);
        assertEquals(s.keys.get(0).authorizations, t.keys.get(0).authorizations);
        assertTrue(t.hiddenReal.contains("h"));
        try {
            SoftKeyStore.parse("junk-junk-junk".getBytes());
            fail();
        } catch (java.io.IOException expected) {
            // expected
        }
    }
}
