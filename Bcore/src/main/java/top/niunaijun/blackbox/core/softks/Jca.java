package top.niunaijun.blackbox.core.softks;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.Security;
import java.security.Signature;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;

/**
 * JCA objects from a software provider. Inside a copy the AndroidKeyStore providers are
 * installed too; they only take Keystore keys, but asking a named software provider keeps the
 * software keystore from ever going back into Android Keystore.
 */
final class Jca {
    private Jca() {}

    interface Get<T> {
        T get(Provider p) throws GeneralSecurityException;
    }

    private static <T> T first(String what, Get<T> get) throws NoSuchAlgorithmException {
        for (Provider p : Security.getProviders()) {
            if (p.getName().startsWith("AndroidKeyStore")) continue;
            try {
                return get.get(p);
            } catch (GeneralSecurityException | RuntimeException ignored) {
                // not in this provider
            }
        }
        throw new NoSuchAlgorithmException(what);
    }

    static Cipher cipher(String t) throws NoSuchAlgorithmException {
        return first(t, p -> Cipher.getInstance(t, p));
    }

    static Signature signature(String a) throws NoSuchAlgorithmException {
        return first(a, p -> Signature.getInstance(a, p));
    }

    static Mac mac(String a) throws NoSuchAlgorithmException {
        return first(a, p -> Mac.getInstance(a, p));
    }

    static KeyFactory keyFactory(String a) throws NoSuchAlgorithmException {
        return first(a, p -> KeyFactory.getInstance(a, p));
    }

    static KeyPairGenerator keyPairGenerator(String a) throws NoSuchAlgorithmException {
        return first(a, p -> KeyPairGenerator.getInstance(a, p));
    }

    static KeyAgreement keyAgreement(String a) throws NoSuchAlgorithmException {
        return first(a, p -> KeyAgreement.getInstance(a, p));
    }
}
