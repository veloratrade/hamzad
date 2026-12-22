package com.velora.mcsmoke;

import android.content.ClipboardManager;
import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 0.2.9 smoke (owner: a Hark copy loses its sign-in after a cold start). Like Hark's session
 * store: an AES key in the Android Keystore under a fixed alias, a value encrypted with it in
 * the app's files, decrypted on the next start. Fields of TARGET_STARTED:
 * ks=new|reuse (did the alias already exist; a NEW copy must say new: keys are per copy),
 * ksDec=ok|none|FAIL:<reason> (the value stored on an earlier run still decrypts),
 * clip=ok|ERR:<exception> (clipboard queries from a copy; was SecurityException).
 * Full-restore smoke (only when the file "ksx" is in the app's files dir):
 * ksx=aes:new|reuse:ok,hmac:...,ec:...,rsa:... — an AES-256-GCM key (a value encrypted on the first
 * run must decrypt later, also after a backup/restore), an HMAC-SHA256 key (its MAC of a fixed message must
 * stay the same across runs and a backup/restore), an EC P-256 key (sign, verified with its
 * certificate) and an RSA-2048 key (OAEP encrypt with its certificate, decrypt in the keystore).
 */
final class KeystoreProbe {
    static final String ALIAS = "mcsmoke_session_key";

    static String run(Context c) {
        StringBuilder sb = new StringBuilder();
        File store = new File(c.getFilesDir(), "mcsmoke-ks.bin");
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            boolean existed = ks.containsAlias(ALIAS);
            sb.append(" ks=").append(existed ? "reuse" : "new");
            SecretKey key = existed ? (SecretKey) ks.getKey(ALIAS, null) : null;
            String dec = "none";
            boolean writeNew = true;
            if (store.isFile()) {
                if (key == null) {
                    dec = "FAIL:key_missing";
                } else {
                    try {
                        byte[] raw = Files.readAllBytes(store.toPath());
                        Cipher d = Cipher.getInstance("AES/GCM/NoPadding");
                        d.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw, 0, 12));
                        String v = new String(d.doFinal(raw, 12, raw.length - 12), StandardCharsets.UTF_8);
                        dec = "mcsmoke".equals(v) ? "ok" : "FAIL:value";
                        writeNew = !"ok".equals(dec);
                    } catch (Throwable t) {
                        dec = "FAIL:" + t.getClass().getSimpleName();
                    }
                }
            }
            sb.append(" ksDec=").append(dec);
            if (key == null) {
                KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build());
                key = g.generateKey();
            }
            if (writeNew) {
                Cipher e = Cipher.getInstance("AES/GCM/NoPadding");
                e.init(Cipher.ENCRYPT_MODE, key);
                byte[] iv = e.getIV();
                byte[] ct = e.doFinal("mcsmoke".getBytes(StandardCharsets.UTF_8));
                byte[] out = Arrays.copyOf(iv, iv.length + ct.length);
                System.arraycopy(ct, 0, out, iv.length, ct.length);
                Files.write(store.toPath(), out);
            }
            sb.append(" ksList=").append(java.util.Collections.list(ks.aliases()).contains(ALIAS) ? 1 : 0);
            if (new File(c.getFilesDir(), "ksx").exists()) sb.append(" ksx=").append(extended(c, ks));
        } catch (Throwable t) {
            sb.append(" ks=ERR:").append(t.getClass().getSimpleName());
        }
        return clipboard(sb, c);
    }

    private static String extended(Context c, KeyStore ks) {
        StringBuilder sb = new StringBuilder();
        // AES-256-GCM session key like Hark's, under an alias no older host ever used (the
        // main check's alias can be a shared legacy key from before 0.2.9)
        try {
            boolean had = ks.containsAlias("mcsmoke_fr_session");
            File f = new File(c.getFilesDir(), "mcsmoke-fr.bin");
            String r;
            if (had && f.isFile()) {
                byte[] raw = Files.readAllBytes(f.toPath());
                Cipher d = Cipher.getInstance("AES/GCM/NoPadding");
                d.init(Cipher.DECRYPT_MODE, (SecretKey) ks.getKey("mcsmoke_fr_session", null), new GCMParameterSpec(128, raw, 0, 12));
                r = "mcsmoke-fr".equals(new String(d.doFinal(raw, 12, raw.length - 12), StandardCharsets.UTF_8)) ? "ok" : "FAIL:value";
            } else if (f.isFile()) {
                r = "FAIL:key_missing";
            } else {
                KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                g.init(new KeyGenParameterSpec.Builder("mcsmoke_fr_session", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build());
                SecretKey key = g.generateKey();
                Cipher e = Cipher.getInstance("AES/GCM/NoPadding");
                e.init(Cipher.ENCRYPT_MODE, key);
                byte[] iv = e.getIV();
                byte[] ct = e.doFinal("mcsmoke-fr".getBytes(StandardCharsets.UTF_8));
                byte[] out = Arrays.copyOf(iv, iv.length + ct.length);
                System.arraycopy(ct, 0, out, iv.length, ct.length);
                Files.write(f.toPath(), out);
                r = "ok";
            }
            sb.append("aes:").append(had ? "reuse" : "new").append(':').append(r).append(',');
        } catch (Throwable t) {
            sb.append("aes:FAIL:").append(t.getClass().getSimpleName()).append(',');
        }
        // HMAC-SHA256
        try {
            boolean had = ks.containsAlias("mcsmoke_hmac");
            if (!had) {
                KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
                g.init(new KeyGenParameterSpec.Builder("mcsmoke_hmac", KeyProperties.PURPOSE_SIGN).build());
                g.generateKey();
            }
            javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
            m.init((SecretKey) ks.getKey("mcsmoke_hmac", null));
            byte[] mac = m.doFinal("mcsmoke".getBytes(StandardCharsets.UTF_8));
            File f = new File(c.getFilesDir(), "mcsmoke-hmac.bin");
            String r;
            if (had && f.isFile()) {
                r = Arrays.equals(mac, Files.readAllBytes(f.toPath())) ? "ok" : "FAIL:mac_changed";
            } else {
                Files.write(f.toPath(), mac);
                r = "ok";
            }
            sb.append("hmac:").append(had ? "reuse" : "new").append(':').append(r);
        } catch (Throwable t) {
            sb.append("hmac:FAIL:").append(t.getClass().getSimpleName());
        }
        // EC P-256 sign / verify with the certificate's public key
        try {
            boolean had = ks.containsAlias("mcsmoke_ec");
            if (!had) {
                java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                g.initialize(new KeyGenParameterSpec.Builder("mcsmoke_ec", KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                        .setDigests(KeyProperties.DIGEST_SHA256).build());
                g.generateKeyPair();
            }
            java.security.PrivateKey priv = (java.security.PrivateKey) ks.getKey("mcsmoke_ec", null);
            java.security.cert.Certificate cert = ks.getCertificate("mcsmoke_ec");
            java.security.Signature s = java.security.Signature.getInstance("SHA256withECDSA");
            s.initSign(priv);
            s.update("mcsmoke".getBytes(StandardCharsets.UTF_8));
            byte[] sig = s.sign();
            java.security.Signature v = java.security.Signature.getInstance("SHA256withECDSA");
            v.initVerify(cert.getPublicKey());
            v.update("mcsmoke".getBytes(StandardCharsets.UTF_8));
            sb.append(",ec:").append(had ? "reuse" : "new").append(':').append(v.verify(sig) ? "ok" : "FAIL:verify");
        } catch (Throwable t) {
            sb.append(",ec:FAIL:").append(t.getClass().getSimpleName());
        }
        // RSA-2048 OAEP: encrypt with the certificate, decrypt with the keystore key
        try {
            boolean had = ks.containsAlias("mcsmoke_rsa");
            if (!had) {
                java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
                g.initialize(new KeyGenParameterSpec.Builder("mcsmoke_rsa", KeyProperties.PURPOSE_DECRYPT | KeyProperties.PURPOSE_ENCRYPT)
                        .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).build());
                g.generateKeyPair();
            }
            // MGF1 with SHA-1: what Android Keystore supports on every version (API 31+)
            javax.crypto.spec.OAEPParameterSpec spec = new javax.crypto.spec.OAEPParameterSpec("SHA-256", "MGF1",
                    java.security.spec.MGF1ParameterSpec.SHA1, javax.crypto.spec.PSource.PSpecified.DEFAULT);
            Cipher e = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            e.init(Cipher.ENCRYPT_MODE, ks.getCertificate("mcsmoke_rsa").getPublicKey(), spec);
            byte[] ct = e.doFinal("mcsmoke".getBytes(StandardCharsets.UTF_8));
            Cipher d = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            d.init(Cipher.DECRYPT_MODE, ks.getKey("mcsmoke_rsa", null), spec);
            String v = new String(d.doFinal(ct), StandardCharsets.UTF_8);
            sb.append(",rsa:").append(had ? "reuse" : "new").append(':').append("mcsmoke".equals(v) ? "ok" : "FAIL:value");
        } catch (Throwable t) {
            sb.append(",rsa:FAIL:").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }

    private static String clipboard(StringBuilder sb, Context c) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.hasPrimaryClip();
            cm.getPrimaryClipDescription();
            sb.append(" clip=ok");
        } catch (Throwable t) {
            sb.append(" clip=ERR:").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }
}
