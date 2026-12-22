package top.niunaijun.blackbox.core.softks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One key of the software keystore: what keystore2 keeps for a key (its authorizations, the
 * public certificate and chain for RSA/EC) plus the key material itself (raw bytes for AES and
 * HMAC, PKCS#8 for RSA/EC). Immutable; a change makes a new object.
 */
public final class SoftKey {
    public final String alias;
    public final long keyId;
    public final int algorithm;
    /** The security level the copy asked for (the one it gets told back). */
    public final int securityLevel;
    public final byte[] material;
    public final byte[] certificate;
    public final byte[] certificateChain;
    public final List<Km.Param> authorizations;
    public final long createdAt;
    public final long modifiedAt;
    /** 0 = live; else when it was deleted (a tombstone, kept and restorable). */
    public final long deletedAt;

    public SoftKey(String alias, long keyId, int algorithm, int securityLevel, byte[] material, byte[] certificate,
                   byte[] certificateChain, List<Km.Param> authorizations, long createdAt, long modifiedAt, long deletedAt) {
        this.alias = alias;
        this.keyId = keyId;
        this.algorithm = algorithm;
        this.securityLevel = securityLevel;
        this.material = material;
        this.certificate = certificate;
        this.certificateChain = certificateChain;
        this.authorizations = Collections.unmodifiableList(new ArrayList<>(authorizations));
        this.createdAt = createdAt;
        this.modifiedAt = modifiedAt;
        this.deletedAt = deletedAt;
    }

    public boolean isLive() {
        return deletedAt == 0;
    }

    public SoftKey deleted(long now) {
        return new SoftKey(alias, keyId, algorithm, securityLevel, material, certificate, certificateChain,
                authorizations, createdAt, now, now);
    }

    public SoftKey restored(long now) {
        return new SoftKey(alias, keyId, algorithm, securityLevel, material, certificate, certificateChain,
                authorizations, createdAt, now, 0);
    }

    public SoftKey withCertificates(byte[] cert, byte[] chain, long now) {
        return new SoftKey(alias, keyId, algorithm, securityLevel, material, cert, chain, authorizations, createdAt, now, deletedAt);
    }

    public List<Long> purposes() {
        return Km.all(authorizations, Km.TAG_PURPOSE);
    }
}
