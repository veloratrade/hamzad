package top.niunaijun.blackbox.core.softks;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * KeyMint's behaviour for the algorithms the software keystore takes: key generation and
 * import, and operations (begin / updateAad / update / finish / abort) for AES (GCM, CBC, CTR,
 * ECB), HMAC, RSA (sign, decrypt incl. OAEP; verify/encrypt with the public key) and EC (ECDSA
 * sign/verify, ECDH). Errors are KeyMint's codes ({@link Km.Error}), which the framework maps to
 * the same exceptions a phone's keystore would cause (e.g. VERIFICATION_FAILED -> AEADBadTagException).
 */
public final class SoftCrypto {
    private SoftCrypto() {}

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Tags that only steer key generation and are not part of a key's characteristics. */
    private static boolean generationOnly(int tag) {
        switch (tag) {
            case Km.TAG_CERTIFICATE_SERIAL:
            case Km.TAG_CERTIFICATE_SUBJECT:
            case Km.TAG_CERTIFICATE_NOT_BEFORE:
            case Km.TAG_CERTIFICATE_NOT_AFTER:
            case Km.TAG_ATTESTATION_CHALLENGE:
            case Km.TAG_ATTESTATION_APPLICATION_ID:
            case Km.TAG_NONCE:
            case Km.TAG_ASSOCIATED_DATA:
                return true;
            default:
                return false;
        }
    }

    // ------------------------------------------------------------------ keys

    public static SoftKey generate(String alias, List<Km.Param> params, int securityLevel, long now) throws Km.Error {
        Integer alg = Km.intOf(params, Km.TAG_ALGORITHM);
        if (alg == null) throw new Km.Error(Km.ERR_UNSUPPORTED_ALGORITHM, "no algorithm");
        Integer size = Km.intOf(params, Km.TAG_KEY_SIZE);
        try {
            switch (alg) {
                case Km.ALG_AES: {
                    int bits = size == null ? 0 : size;
                    if (bits != 128 && bits != 192 && bits != 256) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "AES " + bits);
                    return secret(alias, alg, bits, random(bits / 8), params, securityLevel, now, Km.ORIGIN_GENERATED);
                }
                case Km.ALG_HMAC: {
                    int bits = size == null ? 0 : size;
                    if (bits < 64 || bits > 512 || bits % 8 != 0) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "HMAC " + bits);
                    return secret(alias, alg, bits, random(bits / 8), params, securityLevel, now, Km.ORIGIN_GENERATED);
                }
                case Km.ALG_RSA: {
                    int bits = size == null ? 2048 : size;
                    if (bits < 512 || bits > 8192) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "RSA " + bits);
                    Km.Param e = Km.find(params, Km.TAG_RSA_PUBLIC_EXPONENT);
                    BigInteger exp = e == null ? RSAKeyGenParameterSpec.F4 : BigInteger.valueOf(e.num);
                    KeyPairGenerator g = Jca.keyPairGenerator("RSA");
                    g.initialize(new RSAKeyGenParameterSpec(bits, exp), RANDOM);
                    return asymmetric(alias, alg, bits, g.generateKeyPair(), params, securityLevel, now, Km.ORIGIN_GENERATED);
                }
                case Km.ALG_EC: {
                    int curve = curveOf(params);
                    String name = curveName(curve);
                    if (name == null) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "EC curve " + curve);
                    KeyPairGenerator g = Jca.keyPairGenerator("EC");
                    g.initialize(new ECGenParameterSpec(name), RANDOM);
                    return asymmetric(alias, alg, curveBits(curve), g.generateKeyPair(), withCurve(params, curve), securityLevel, now,
                            Km.ORIGIN_GENERATED);
                }
                default:
                    throw new Km.Error(Km.ERR_UNSUPPORTED_ALGORITHM, "algorithm " + alg);
            }
        } catch (GeneralSecurityException e) {
            throw new Km.Error(Km.ERR_UNKNOWN, "generate: " + e);
        }
    }

    /** importKey: raw bytes for AES/HMAC, PKCS#8 for RSA/EC (keystore2's formats). */
    public static SoftKey importKey(String alias, List<Km.Param> params, byte[] data, int securityLevel, long now) throws Km.Error {
        Integer alg = Km.intOf(params, Km.TAG_ALGORITHM);
        if (alg == null) throw new Km.Error(Km.ERR_UNSUPPORTED_ALGORITHM, "no algorithm");
        if (data == null || data.length == 0) throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "no key data");
        try {
            switch (alg) {
                case Km.ALG_AES: {
                    int bits = data.length * 8;
                    if (bits != 128 && bits != 192 && bits != 256) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "AES " + bits);
                    return secret(alias, alg, bits, data.clone(), params, securityLevel, now, Km.ORIGIN_IMPORTED);
                }
                case Km.ALG_HMAC:
                    return secret(alias, alg, data.length * 8, data.clone(), params, securityLevel, now, Km.ORIGIN_IMPORTED);
                case Km.ALG_RSA: {
                    PrivateKey priv = Jca.keyFactory("RSA").generatePrivate(new PKCS8EncodedKeySpec(data));
                    if (!(priv instanceof RSAPrivateCrtKey)) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_FORMAT, "RSA key without CRT");
                    RSAPrivateCrtKey k = (RSAPrivateCrtKey) priv;
                    PublicKey pub = Jca.keyFactory("RSA").generatePublic(new RSAPublicKeySpec(k.getModulus(), k.getPublicExponent()));
                    List<Km.Param> p = new ArrayList<>(params);
                    if (!Km.has(p, Km.TAG_RSA_PUBLIC_EXPONENT)) p.add(Km.Param.of(Km.TAG_RSA_PUBLIC_EXPONENT, k.getPublicExponent().longValue()));
                    return asymmetric(alias, alg, k.getModulus().bitLength(), new KeyPair(pub, priv), p, securityLevel, now,
                            Km.ORIGIN_IMPORTED);
                }
                case Km.ALG_EC: {
                    KeyFactory kf = Jca.keyFactory("EC");
                    ECPrivateKey k = (ECPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(data));
                    PublicKey pub = kf.generatePublic(new ECPublicKeySpec(EcMath.publicPoint(k.getS(), k.getParams()), k.getParams()));
                    int bits = k.getParams().getCurve().getField().getFieldSize();
                    int curve = bits == 224 ? Km.CURVE_P224 : bits == 256 ? Km.CURVE_P256 : bits == 384 ? Km.CURVE_P384
                            : bits == 521 ? Km.CURVE_P521 : -1;
                    if (curve < 0) throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_SIZE, "EC " + bits);
                    return asymmetric(alias, alg, bits, new KeyPair(pub, k), withCurve(params, curve), securityLevel, now,
                            Km.ORIGIN_IMPORTED);
                }
                default:
                    throw new Km.Error(Km.ERR_UNSUPPORTED_ALGORITHM, "algorithm " + alg);
            }
        } catch (GeneralSecurityException | ClassCastException e) {
            throw new Km.Error(Km.ERR_UNSUPPORTED_KEY_FORMAT, "import: " + e);
        }
    }

    private static SoftKey secret(String alias, int alg, int bits, byte[] material, List<Km.Param> params, int sl, long now, int origin) {
        return new SoftKey(alias, SoftKeyStore.newKeyId(), alg, sl, material, null, null,
                characteristics(params, bits, origin, now), now, now, 0);
    }

    private static SoftKey asymmetric(String alias, int alg, int bits, KeyPair kp, List<Km.Param> params, int sl, long now, int origin)
            throws GeneralSecurityException {
        Km.Param subject = Km.find(params, Km.TAG_CERTIFICATE_SUBJECT);
        Km.Param serial = Km.find(params, Km.TAG_CERTIFICATE_SERIAL);
        Km.Param nb = Km.find(params, Km.TAG_CERTIFICATE_NOT_BEFORE);
        Km.Param na = Km.find(params, Km.TAG_CERTIFICATE_NOT_AFTER);
        byte[] cert = SelfSignedCert.build(kp.getPublic(), kp.getPrivate(),
                subject == null ? null : subject.blob,
                serial == null || serial.blob == null ? BigInteger.ONE : new BigInteger(1, serial.blob),
                nb == null ? 0L : nb.num,
                na == null ? 2461449600000L /* 2048-01-01, KeyGenParameterSpec's default */ : na.num);
        return new SoftKey(alias, SoftKeyStore.newKeyId(), alg, sl, kp.getPrivate().getEncoded(), cert, null,
                characteristics(params, bits, origin, now), now, now, 0);
    }

    private static List<Km.Param> characteristics(List<Km.Param> params, int bits, int origin, long now) {
        List<Km.Param> out = new ArrayList<>();
        for (Km.Param p : params) if (!generationOnly(p.tag) && p.tag != Km.TAG_KEY_SIZE) out.add(p);
        out.add(Km.Param.of(Km.TAG_KEY_SIZE, bits));
        if (!Km.has(out, Km.TAG_ORIGIN)) out.add(Km.Param.of(Km.TAG_ORIGIN, origin));
        if (!Km.has(out, Km.TAG_CREATION_DATETIME)) out.add(Km.Param.of(Km.TAG_CREATION_DATETIME, now));
        return out;
    }

    private static List<Km.Param> withCurve(List<Km.Param> params, int curve) {
        if (Km.has(params, Km.TAG_EC_CURVE)) return params;
        List<Km.Param> p = new ArrayList<>(params);
        p.add(Km.Param.of(Km.TAG_EC_CURVE, curve));
        return p;
    }

    static int curveOf(List<Km.Param> params) {
        Integer c = Km.intOf(params, Km.TAG_EC_CURVE);
        if (c != null) return c;
        Integer size = Km.intOf(params, Km.TAG_KEY_SIZE);
        if (size == null) return Km.CURVE_P256;
        switch (size) {
            case 224: return Km.CURVE_P224;
            case 256: return Km.CURVE_P256;
            case 384: return Km.CURVE_P384;
            case 521: return Km.CURVE_P521;
            default: return -1;
        }
    }

    static String curveName(int curve) {
        switch (curve) {
            case Km.CURVE_P224: return "secp224r1";
            case Km.CURVE_P256: return "secp256r1";
            case Km.CURVE_P384: return "secp384r1";
            case Km.CURVE_P521: return "secp521r1";
            default: return null;
        }
    }

    private static int curveBits(int curve) {
        switch (curve) {
            case Km.CURVE_P224: return 224;
            case Km.CURVE_P384: return 384;
            case Km.CURVE_P521: return 521;
            default: return 256;
        }
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    public static PublicKey publicKey(SoftKey k) throws GeneralSecurityException {
        if (k.certificate == null) throw new GeneralSecurityException("no certificate");
        X509Certificate c = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(k.certificate));
        // re-encode through a software KeyFactory (never an Android Keystore public key)
        return Jca.keyFactory(k.algorithm == Km.ALG_EC ? "EC" : "RSA").generatePublic(new X509EncodedKeySpec(c.getPublicKey().getEncoded()));
    }

    private static PrivateKey privateKey(SoftKey k) throws GeneralSecurityException {
        return Jca.keyFactory(k.algorithm == Km.ALG_EC ? "EC" : "RSA").generatePrivate(new PKCS8EncodedKeySpec(k.material));
    }

    // ------------------------------------------------------------------ operations

    /** One running operation (IKeystoreOperation). */
    public abstract static class Op {
        /** Parameters to return from createOperation (the nonce keystore made). */
        public final List<Km.Param> outParams = new ArrayList<>();
        private boolean done;

        public void updateAad(byte[] aad) throws Km.Error {
            check();
            throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "no AAD for this operation");
        }

        public abstract byte[] update(byte[] input) throws Km.Error;

        public abstract byte[] finish(byte[] input, byte[] signature) throws Km.Error;

        public void abort() throws Km.Error {
            check();
            done = true;
        }

        protected void check() throws Km.Error {
            if (done) throw new Km.Error(Km.ERR_INVALID_OPERATION_HANDLE, "operation finished");
        }

        protected void end() {
            done = true;
        }
    }

    public static Op begin(SoftKey key, List<Km.Param> op) throws Km.Error {
        Integer purpose = Km.intOf(op, Km.TAG_PURPOSE);
        if (purpose == null) throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "no purpose");
        if (!key.purposes().contains((long) purpose)) {
            // public-key operations of RSA/EC are allowed by KeyMint whatever the purposes
            boolean publicOp = (key.algorithm == Km.ALG_RSA || key.algorithm == Km.ALG_EC)
                    && (purpose == Km.PURPOSE_VERIFY || purpose == Km.PURPOSE_ENCRYPT);
            if (!publicOp) throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "purpose " + purpose);
        }
        try {
            switch (key.algorithm) {
                case Km.ALG_AES: return aes(key, op, purpose);
                case Km.ALG_HMAC: return hmac(key, op, purpose);
                case Km.ALG_RSA: return rsa(key, op, purpose);
                case Km.ALG_EC: return ec(key, op, purpose);
                default: throw new Km.Error(Km.ERR_UNSUPPORTED_ALGORITHM, "algorithm " + key.algorithm);
            }
        } catch (GeneralSecurityException e) {
            throw new Km.Error(Km.ERR_UNKNOWN, "begin: " + e);
        }
    }

    private static int pick(SoftKey key, List<Km.Param> op, int tag, int dflt, int incompatible) throws Km.Error {
        Integer v = Km.intOf(op, tag);
        List<Long> allowed = Km.all(key.authorizations, tag);
        if (v == null) {
            if (allowed.size() == 1) return allowed.get(0).intValue();
            if (dflt >= 0 && (allowed.isEmpty() || allowed.contains((long) dflt))) return dflt;
            throw new Km.Error(incompatible, "missing 0x" + Integer.toHexString(tag));
        }
        if (!allowed.isEmpty() && !allowed.contains((long) (int) v)) {
            throw new Km.Error(incompatible, "0x" + Integer.toHexString(tag) + "=" + v + " not authorized");
        }
        return v;
    }

    private static Op aes(SoftKey key, List<Km.Param> op, int purpose) throws Km.Error, GeneralSecurityException {
        if (purpose != Km.PURPOSE_ENCRYPT && purpose != Km.PURPOSE_DECRYPT) throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "AES " + purpose);
        boolean enc = purpose == Km.PURPOSE_ENCRYPT;
        int mode = pick(key, op, Km.TAG_BLOCK_MODE, -1, Km.ERR_INCOMPATIBLE_BLOCK_MODE);
        int pad = pick(key, op, Km.TAG_PADDING, Km.PAD_NONE, Km.ERR_INCOMPATIBLE_PADDING_MODE);
        Km.Param nonceP = Km.find(op, Km.TAG_NONCE);
        byte[] nonce = nonceP == null ? null : nonceP.blob;
        String t;
        switch (mode) {
            case Km.MODE_GCM: t = "AES/GCM/NoPadding"; break;
            case Km.MODE_CTR: t = "AES/CTR/NoPadding"; break;
            case Km.MODE_CBC: t = pad == Km.PAD_PKCS7 ? "AES/CBC/PKCS5Padding" : "AES/CBC/NoPadding"; break;
            case Km.MODE_ECB: t = pad == Km.PAD_PKCS7 ? "AES/ECB/PKCS5Padding" : "AES/ECB/NoPadding"; break;
            default: throw new Km.Error(Km.ERR_INCOMPATIBLE_BLOCK_MODE, "mode " + mode);
        }
        if ((mode == Km.MODE_GCM || mode == Km.MODE_CTR) && pad != Km.PAD_NONE) {
            throw new Km.Error(Km.ERR_INCOMPATIBLE_PADDING_MODE, "padding with " + mode);
        }
        if (pad != Km.PAD_NONE && pad != Km.PAD_PKCS7) throw new Km.Error(Km.ERR_INCOMPATIBLE_PADDING_MODE, "padding " + pad);
        SecretKeySpec k = new SecretKeySpec(key.material, "AES");
        Cipher c = Jca.cipher(t);
        Op result;
        if (mode == Km.MODE_ECB) {
            c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, k);
            result = new CipherOp(c, false);
        } else {
            int nonceLen = mode == Km.MODE_GCM ? 12 : 16;
            List<Km.Param> out = new ArrayList<>();
            if (nonce != null) {
                if (enc && !Km.has(key.authorizations, Km.TAG_CALLER_NONCE)) throw new Km.Error(Km.ERR_CALLER_NONCE_PROHIBITED, "caller nonce");
                if (nonce.length != nonceLen) throw new Km.Error(Km.ERR_INVALID_NONCE, "nonce " + nonce.length);
            } else if (enc) {
                nonce = random(nonceLen);
                out.add(Km.Param.bytes(Km.TAG_NONCE, nonce));
            } else {
                throw new Km.Error(Km.ERR_MISSING_NONCE, "nonce");
            }
            if (mode == Km.MODE_GCM) {
                Integer mac = Km.intOf(op, Km.TAG_MAC_LENGTH);
                if (mac == null) throw new Km.Error(Km.ERR_MISSING_MAC_LENGTH, "mac length");
                Integer min = Km.intOf(key.authorizations, Km.TAG_MIN_MAC_LENGTH);
                if (mac % 8 != 0 || mac > 128 || mac < 96) throw new Km.Error(Km.ERR_UNSUPPORTED_MAC_LENGTH, "mac " + mac);
                if (min != null && mac < min) throw new Km.Error(Km.ERR_INVALID_MAC_LENGTH, "mac " + mac + " < " + min);
                c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, k, new GCMParameterSpec(mac, nonce));
                Km.Param aad = Km.find(op, Km.TAG_ASSOCIATED_DATA);
                if (aad != null && aad.blob != null) c.updateAAD(aad.blob);
                result = new CipherOp(c, true);
            } else {
                c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, k, new IvParameterSpec(nonce));
                result = new CipherOp(c, false);
            }
            result.outParams.addAll(out);
        }
        return result;
    }

    /** A javax Cipher as a KeyMint operation. */
    private static final class CipherOp extends Op {
        private final Cipher c;
        private final boolean aead;
        private boolean dataSeen;

        CipherOp(Cipher c, boolean aead) {
            this.c = c;
            this.aead = aead;
        }

        @Override
        public void updateAad(byte[] aad) throws Km.Error {
            check();
            if (!aead) throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "AAD needs GCM");
            if (dataSeen) throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "AAD after data");
            if (aad != null) c.updateAAD(aad);
        }

        @Override
        public byte[] update(byte[] input) throws Km.Error {
            check();
            dataSeen = true;
            if (input == null || input.length == 0) return new byte[0];
            byte[] o = c.update(input);
            return o == null ? new byte[0] : o;
        }

        @Override
        public byte[] finish(byte[] input, byte[] signature) throws Km.Error {
            check();
            end();
            try {
                byte[] o = input == null ? c.doFinal() : c.doFinal(input);
                return o == null ? new byte[0] : o;
            } catch (AEADBadTagException e) {
                throw new Km.Error(Km.ERR_VERIFICATION_FAILED, "tag");
            } catch (IllegalBlockSizeException e) {
                throw new Km.Error(Km.ERR_INVALID_INPUT_LENGTH, String.valueOf(e.getMessage()));
            } catch (BadPaddingException e) {
                throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "padding");
            }
        }
    }

    static String digestName(int d) {
        switch (d) {
            case Km.DIGEST_MD5: return "MD5";
            case Km.DIGEST_SHA1: return "SHA1";
            case Km.DIGEST_SHA224: return "SHA224";
            case Km.DIGEST_SHA256: return "SHA256";
            case Km.DIGEST_SHA384: return "SHA384";
            case Km.DIGEST_SHA512: return "SHA512";
            default: return null;
        }
    }

    /** "SHA-256" style (OAEP, MGF1, PSS). */
    static String mdName(int d) {
        String n = digestName(d);
        if (n == null) return null;
        return n.equals("MD5") ? "MD5" : "SHA-" + n.substring(3);
    }

    private static Op hmac(SoftKey key, List<Km.Param> op, int purpose) throws Km.Error, GeneralSecurityException {
        if (purpose != Km.PURPOSE_SIGN && purpose != Km.PURPOSE_VERIFY) throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "HMAC " + purpose);
        int d = pick(key, op, Km.TAG_DIGEST, -1, Km.ERR_INCOMPATIBLE_DIGEST);
        String name = digestName(d);
        if (name == null || d == Km.DIGEST_MD5) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest " + d);
        final Mac m = Jca.mac("Hmac" + name);
        m.init(new SecretKeySpec(key.material, "Hmac" + name));
        Integer macBits = Km.intOf(op, Km.TAG_MAC_LENGTH);
        final int full = m.getMacLength();
        final int len = macBits == null ? full : macBits / 8;
        if (purpose == Km.PURPOSE_SIGN) {
            if (macBits != null && (macBits % 8 != 0 || len > full)) throw new Km.Error(Km.ERR_UNSUPPORTED_MAC_LENGTH, "mac " + macBits);
            Integer min = Km.intOf(key.authorizations, Km.TAG_MIN_MAC_LENGTH);
            if (macBits != null && min != null && macBits < min) throw new Km.Error(Km.ERR_INVALID_MAC_LENGTH, "mac " + macBits);
        }
        final boolean sign = purpose == Km.PURPOSE_SIGN;
        return new Op() {
            @Override
            public byte[] update(byte[] input) throws Km.Error {
                check();
                if (input != null) m.update(input);
                return new byte[0];
            }

            @Override
            public byte[] finish(byte[] input, byte[] signature) throws Km.Error {
                check();
                end();
                if (input != null) m.update(input);
                byte[] mac = m.doFinal();
                if (sign) return Arrays.copyOf(mac, len);
                if (signature == null || signature.length == 0 || signature.length > mac.length
                        || !MessageDigest.isEqual(Arrays.copyOf(mac, signature.length), signature)) {
                    throw new Km.Error(Km.ERR_VERIFICATION_FAILED, "mac");
                }
                return new byte[0];
            }
        };
    }

    /** Collects all input, then signs / verifies / decrypts at finish (RSA and EC take one block). */
    private abstract static class BufferedOp extends Op {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        @Override
        public byte[] update(byte[] input) throws Km.Error {
            check();
            if (input != null) buf.write(input, 0, input.length);
            return new byte[0];
        }

        @Override
        public byte[] finish(byte[] input, byte[] signature) throws Km.Error {
            check();
            end();
            if (input != null) buf.write(input, 0, input.length);
            try {
                return run(buf.toByteArray(), signature);
            } catch (Km.Error e) {
                throw e;
            } catch (BadPaddingException | IllegalBlockSizeException e) {
                throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "rsa: " + e.getMessage());
            } catch (GeneralSecurityException | RuntimeException e) {
                throw new Km.Error(Km.ERR_UNKNOWN, String.valueOf(e));
            }
        }

        abstract byte[] run(byte[] data, byte[] signature) throws GeneralSecurityException, Km.Error;
    }

    private static Op signatureOp(final Signature s, final boolean sign) {
        return new BufferedOp() {
            @Override
            byte[] run(byte[] data, byte[] signature) throws GeneralSecurityException, Km.Error {
                s.update(data);
                if (sign) return s.sign();
                if (signature == null || !s.verify(signature)) throw new Km.Error(Km.ERR_VERIFICATION_FAILED, "signature");
                return new byte[0];
            }
        };
    }

    private static Op rsa(final SoftKey key, List<Km.Param> op, int purpose) throws Km.Error, GeneralSecurityException {
        int pad = pick(key, op, Km.TAG_PADDING, Km.PAD_NONE, Km.ERR_INCOMPATIBLE_PADDING_MODE);
        boolean needsDigest = pad == Km.PAD_RSA_PSS || pad == Km.PAD_RSA_OAEP;
        int d = pick(key, op, Km.TAG_DIGEST, needsDigest ? -1 : Km.DIGEST_NONE, Km.ERR_INCOMPATIBLE_DIGEST);
        switch (purpose) {
            case Km.PURPOSE_SIGN:
            case Km.PURPOSE_VERIFY: {
                final boolean sign = purpose == Km.PURPOSE_SIGN;
                Key k = sign ? privateKey(key) : publicKey(key);
                if (pad == Km.PAD_NONE) {
                    if (d != Km.DIGEST_NONE) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest without padding");
                    final Key kk = k;
                    return new BufferedOp() {
                        @Override
                        byte[] run(byte[] data, byte[] signature) throws GeneralSecurityException, Km.Error {
                            if (sign) return rawRsa((RSAPrivateKey) kk, data);
                            Cipher c = Jca.cipher("RSA/ECB/NoPadding");
                            c.init(Cipher.ENCRYPT_MODE, kk);
                            byte[] m = c.doFinal(signature);
                            byte[] expect = leftPad(data, m.length);
                            if (!MessageDigest.isEqual(m, expect)) throw new Km.Error(Km.ERR_VERIFICATION_FAILED, "signature");
                            return new byte[0];
                        }
                    };
                }
                Signature s;
                if (pad == Km.PAD_RSA_PKCS1_SIGN) {
                    String dn = d == Km.DIGEST_NONE ? "NONE" : digestName(d);
                    if (dn == null) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest " + d);
                    s = Jca.signature(dn + "withRSA");
                } else if (pad == Km.PAD_RSA_PSS) {
                    String dn = digestName(d);
                    if (dn == null) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest " + d);
                    s = pss(dn, mdName(d));
                } else {
                    throw new Km.Error(Km.ERR_INCOMPATIBLE_PADDING_MODE, "padding " + pad);
                }
                if (sign) s.initSign((PrivateKey) k);
                else s.initVerify((PublicKey) k);
                return signatureOp(s, sign);
            }
            case Km.PURPOSE_DECRYPT:
            case Km.PURPOSE_ENCRYPT: {
                boolean dec = purpose == Km.PURPOSE_DECRYPT;
                Key k = dec ? privateKey(key) : publicKey(key);
                final Cipher c;
                if (pad == Km.PAD_RSA_OAEP) {
                    String md = mdName(d);
                    if (md == null) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest " + d);
                    Integer mgf = Km.intOf(op, Km.TAG_RSA_OAEP_MGF_DIGEST);
                    String mgfMd = mdName(mgf == null ? Km.DIGEST_SHA1 : mgf);
                    c = Jca.cipher("RSA/ECB/OAEPPadding");
                    c.init(dec ? Cipher.DECRYPT_MODE : Cipher.ENCRYPT_MODE, k,
                            new OAEPParameterSpec(md, "MGF1", new MGF1ParameterSpec(mgfMd), PSource.PSpecified.DEFAULT));
                } else if (pad == Km.PAD_RSA_PKCS1_ENCRYPT) {
                    c = Jca.cipher("RSA/ECB/PKCS1Padding");
                    c.init(dec ? Cipher.DECRYPT_MODE : Cipher.ENCRYPT_MODE, k);
                } else if (pad == Km.PAD_NONE) {
                    c = Jca.cipher("RSA/ECB/NoPadding");
                    c.init(dec ? Cipher.DECRYPT_MODE : Cipher.ENCRYPT_MODE, k);
                } else {
                    throw new Km.Error(Km.ERR_INCOMPATIBLE_PADDING_MODE, "padding " + pad);
                }
                return new BufferedOp() {
                    @Override
                    byte[] run(byte[] data, byte[] signature) throws GeneralSecurityException {
                        return c.doFinal(data);
                    }
                };
            }
            default:
                throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "RSA " + purpose);
        }
    }

    private static Signature pss(String dn, String md) throws GeneralSecurityException {
        PSSParameterSpec spec = new PSSParameterSpec(md, "MGF1", new MGF1ParameterSpec(md),
                MessageDigest.getInstance(md).getDigestLength(), 1);
        try {
            Signature s = Jca.signature(dn + "withRSA/PSS");
            s.setParameter(spec);
            return s;
        } catch (GeneralSecurityException | UnsupportedOperationException e) {
            Signature s = Jca.signature("RSASSA-PSS");
            s.setParameter(spec);
            return s;
        }
    }

    private static byte[] rawRsa(RSAPrivateKey k, byte[] data) throws Km.Error {
        BigInteger m = new BigInteger(1, data);
        if (m.compareTo(k.getModulus()) >= 0) throw new Km.Error(Km.ERR_INVALID_ARGUMENT, "input too large");
        return leftPad(m.modPow(k.getPrivateExponent(), k.getModulus()).toByteArray(), (k.getModulus().bitLength() + 7) / 8);
    }

    private static byte[] leftPad(byte[] b, int len) {
        int start = 0;
        while (start < b.length - 1 && b[start] == 0 && b.length - start > len) start++;
        byte[] t = Arrays.copyOfRange(b, start, b.length);
        if (t.length >= len) return t;
        byte[] o = new byte[len];
        System.arraycopy(t, 0, o, len - t.length, t.length);
        return o;
    }

    private static Op ec(SoftKey key, List<Km.Param> op, int purpose) throws Km.Error, GeneralSecurityException {
        if (purpose == Km.PURPOSE_AGREE_KEY) {
            final KeyAgreement a = Jca.keyAgreement("ECDH");
            a.init(privateKey(key));
            return new BufferedOp() {
                @Override
                byte[] run(byte[] peer, byte[] signature) throws GeneralSecurityException {
                    a.doPhase(Jca.keyFactory("EC").generatePublic(new X509EncodedKeySpec(peer)), true);
                    return a.generateSecret();
                }
            };
        }
        if (purpose != Km.PURPOSE_SIGN && purpose != Km.PURPOSE_VERIFY) throw new Km.Error(Km.ERR_INCOMPATIBLE_PURPOSE, "EC " + purpose);
        int d = pick(key, op, Km.TAG_DIGEST, Km.DIGEST_NONE, Km.ERR_INCOMPATIBLE_DIGEST);
        String dn = d == Km.DIGEST_NONE ? "NONE" : digestName(d);
        if (dn == null) throw new Km.Error(Km.ERR_INCOMPATIBLE_DIGEST, "digest " + d);
        Signature s = Jca.signature(dn + "withECDSA");
        boolean sign = purpose == Km.PURPOSE_SIGN;
        if (sign) s.initSign(privateKey(key));
        else s.initVerify(publicKey(key));
        return signatureOp(s, sign);
    }
}
