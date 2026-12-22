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
        } catch (Throwable t) {
            sb.append(" ks=ERR:").append(t.getClass().getSimpleName());
        }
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
