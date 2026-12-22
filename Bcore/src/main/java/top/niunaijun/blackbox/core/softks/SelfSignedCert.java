package top.niunaijun.blackbox.core.softks;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;

/**
 * The certificate keystore2 returns for a generated RSA/EC key: self-signed by the key itself,
 * with the subject, serial and validity the app asked for (KeyGenParameterSpec), no extensions
 * and no attestation (attestation requests never come to the software keystore).
 */
final class SelfSignedCert {
    private SelfSignedCert() {}

    static final String RSA_SHA256 = "1.2.840.113549.1.1.11";
    static final String ECDSA_SHA256 = "1.2.840.10045.4.3.2";

    /** CN=Android Keystore Key, KeyMint's default subject. */
    static byte[] defaultSubject() {
        return Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8("Android Keystore Key"))));
    }

    static byte[] build(PublicKey pub, PrivateKey signer, byte[] subject, BigInteger serial, long notBefore, long notAfter)
            throws GeneralSecurityException {
        boolean ec = signer instanceof ECPrivateKey;
        byte[] alg = ec ? Der.seq(Der.oid(ECDSA_SHA256)) : Der.seq(Der.oid(RSA_SHA256), Der.nul());
        byte[] name = subject != null && subject.length > 0 ? subject : defaultSubject();
        byte[] tbs = Der.seq(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
                Der.integer(serial != null && serial.signum() > 0 ? serial : BigInteger.ONE),
                alg,
                name,
                Der.seq(Der.time(notBefore), Der.time(notAfter)),
                name,
                pub.getEncoded());
        Signature s = Jca.signature(ec ? "SHA256withECDSA" : "SHA256withRSA");
        s.initSign(signer);
        s.update(tbs);
        return Der.seq(tbs, alg, Der.bitString(s.sign()));
    }
}
