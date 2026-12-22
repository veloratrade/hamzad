package top.niunaijun.blackbox.core.softks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * KeyMint / keystore2 constants the software keystore needs (values from AOSP
 * hardware/interfaces/security/keymint/aidl: Tag, Algorithm, BlockMode, PaddingMode, Digest,
 * EcCurve, KeyOrigin, KeyPurpose, SecurityLevel, ErrorCode; system/hardware/interfaces/keystore2:
 * ResponseCode, Domain), and {@link Param}: one KeyParameter without any framework class, so the
 * store and the crypto are plain Java (unit tested on the JVM).
 */
public final class Km {
    private Km() {}

    // TagType
    public static final int ENUM = 1 << 28, ENUM_REP = 2 << 28, UINT = 3 << 28, UINT_REP = 4 << 28,
            ULONG = 5 << 28, DATE = 6 << 28, BOOL = 7 << 28, BIGNUM = 8 << 28, BYTES = 9 << 28, ULONG_REP = 10 << 28;

    // Tag
    public static final int TAG_PURPOSE = ENUM_REP | 1;
    public static final int TAG_ALGORITHM = ENUM | 2;
    public static final int TAG_KEY_SIZE = UINT | 3;
    public static final int TAG_BLOCK_MODE = ENUM_REP | 4;
    public static final int TAG_DIGEST = ENUM_REP | 5;
    public static final int TAG_PADDING = ENUM_REP | 6;
    public static final int TAG_CALLER_NONCE = BOOL | 7;
    public static final int TAG_MIN_MAC_LENGTH = UINT | 8;
    public static final int TAG_EC_CURVE = ENUM | 10;
    public static final int TAG_RSA_PUBLIC_EXPONENT = ULONG | 200;
    public static final int TAG_RSA_OAEP_MGF_DIGEST = ENUM_REP | 203;
    public static final int TAG_USER_SECURE_ID = ULONG_REP | 502;
    public static final int TAG_NO_AUTH_REQUIRED = BOOL | 503;
    public static final int TAG_USER_AUTH_TYPE = ENUM | 504;
    public static final int TAG_CREATION_DATETIME = DATE | 701;
    public static final int TAG_ORIGIN = ENUM | 702;
    public static final int TAG_ATTESTATION_CHALLENGE = BYTES | 708;
    public static final int TAG_ATTESTATION_APPLICATION_ID = BYTES | 709;
    public static final int TAG_DEVICE_UNIQUE_ATTESTATION = BOOL | 720;
    public static final int TAG_ASSOCIATED_DATA = BYTES | 1000;
    public static final int TAG_NONCE = BYTES | 1001;
    public static final int TAG_MAC_LENGTH = UINT | 1003;
    public static final int TAG_CERTIFICATE_SERIAL = BIGNUM | 1006;
    public static final int TAG_CERTIFICATE_SUBJECT = BYTES | 1007;
    public static final int TAG_CERTIFICATE_NOT_BEFORE = DATE | 1008;
    public static final int TAG_CERTIFICATE_NOT_AFTER = DATE | 1009;

    // Algorithm
    public static final int ALG_RSA = 1, ALG_EC = 3, ALG_AES = 32, ALG_3DES = 33, ALG_HMAC = 128;
    // BlockMode
    public static final int MODE_ECB = 1, MODE_CBC = 2, MODE_CTR = 3, MODE_GCM = 32;
    // PaddingMode
    public static final int PAD_NONE = 1, PAD_RSA_OAEP = 2, PAD_RSA_PSS = 3, PAD_RSA_PKCS1_ENCRYPT = 4,
            PAD_RSA_PKCS1_SIGN = 5, PAD_PKCS7 = 64;
    // Digest
    public static final int DIGEST_NONE = 0, DIGEST_MD5 = 1, DIGEST_SHA1 = 2, DIGEST_SHA224 = 3,
            DIGEST_SHA256 = 4, DIGEST_SHA384 = 5, DIGEST_SHA512 = 6;
    // EcCurve
    public static final int CURVE_P224 = 0, CURVE_P256 = 1, CURVE_P384 = 2, CURVE_P521 = 3, CURVE_25519 = 4;
    // KeyOrigin
    public static final int ORIGIN_GENERATED = 0, ORIGIN_IMPORTED = 2;
    // KeyPurpose
    public static final int PURPOSE_ENCRYPT = 0, PURPOSE_DECRYPT = 1, PURPOSE_SIGN = 2, PURPOSE_VERIFY = 3,
            PURPOSE_AGREE_KEY = 6;
    // SecurityLevel
    public static final int SL_SOFTWARE = 0, SL_TEE = 1, SL_STRONGBOX = 2, SL_KEYSTORE = 100;

    // keystore2 Domain
    public static final int DOMAIN_APP = 0, DOMAIN_KEY_ID = 4;
    // keystore2 ResponseCode (positive) and KeyMint ErrorCode (negative)
    public static final int RC_KEY_NOT_FOUND = 7, RC_SYSTEM_ERROR = 4, RC_INVALID_ARGUMENT = 20;
    public static final int ERR_INCOMPATIBLE_PURPOSE = -3, ERR_UNSUPPORTED_ALGORITHM = -4,
            ERR_UNSUPPORTED_KEY_SIZE = -6, ERR_INCOMPATIBLE_BLOCK_MODE = -8, ERR_UNSUPPORTED_MAC_LENGTH = -9,
            ERR_INCOMPATIBLE_PADDING_MODE = -11, ERR_INCOMPATIBLE_DIGEST = -13, ERR_UNSUPPORTED_KEY_FORMAT = -17,
            ERR_INVALID_INPUT_LENGTH = -21, ERR_INVALID_OPERATION_HANDLE = -28, ERR_VERIFICATION_FAILED = -30,
            ERR_INVALID_ARGUMENT = -38, ERR_UNKNOWN = -1000, ERR_MISSING_NONCE = -51, ERR_INVALID_NONCE = -52,
            ERR_MISSING_MAC_LENGTH = -53, ERR_CALLER_NONCE_PROHIBITED = -55, ERR_INVALID_MAC_LENGTH = -57;

    // KeyParameterValue union tags (field order of KeyParameterValue.aidl)
    public static final int K_INVALID = 0, K_ALGORITHM = 1, K_BLOCK_MODE = 2, K_PADDING = 3, K_DIGEST = 4,
            K_EC_CURVE = 5, K_ORIGIN = 6, K_PURPOSE = 7, K_AUTH_TYPE = 8, K_SECURITY_LEVEL = 9, K_BOOL = 10,
            K_INTEGER = 11, K_LONG = 12, K_DATE = 13, K_BLOB = 14;
    public static final int K_MAX = K_BLOB;

    /** The union member a value of this tag is carried in when we create one ourselves. */
    public static int kindFor(int tag) {
        switch (tag) {
            case TAG_ALGORITHM: return K_ALGORITHM;
            case TAG_BLOCK_MODE: return K_BLOCK_MODE;
            case TAG_PADDING: return K_PADDING;
            case TAG_DIGEST:
            case TAG_RSA_OAEP_MGF_DIGEST: return K_DIGEST;
            case TAG_EC_CURVE: return K_EC_CURVE;
            case TAG_ORIGIN: return K_ORIGIN;
            case TAG_PURPOSE: return K_PURPOSE;
            case TAG_USER_AUTH_TYPE: return K_AUTH_TYPE;
            default: break;
        }
        switch (tag & 0xF0000000) {
            case BOOL: return K_BOOL;
            case UINT:
            case UINT_REP:
            case ENUM:
            case ENUM_REP: return K_INTEGER;
            case ULONG:
            case ULONG_REP: return K_LONG;
            case DATE: return K_DATE;
            case BIGNUM:
            case BYTES: return K_BLOB;
            default: return K_INVALID;
        }
    }

    /** One KeyParameter: tag, union member, and its value (number or bytes). */
    public static final class Param {
        public final int tag;
        public final int kind;
        public final long num;
        public final byte[] blob;

        public Param(int tag, int kind, long num, byte[] blob) {
            this.tag = tag;
            this.kind = kind;
            this.num = num;
            this.blob = blob;
        }

        public static Param of(int tag, long value) {
            return new Param(tag, kindFor(tag), kindFor(tag) == K_BOOL ? 1 : value, null);
        }

        public static Param bytes(int tag, byte[] value) {
            return new Param(tag, K_BLOB, 0, value);
        }

        public static Param bool(int tag) {
            return new Param(tag, K_BOOL, 1, null);
        }

        public int asInt() {
            return (int) num;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Param)) return false;
            Param p = (Param) o;
            return p.tag == tag && p.kind == kind && p.num == num && Arrays.equals(p.blob, blob);
        }

        @Override
        public int hashCode() {
            return tag * 31 + kind * 7 + (int) num + Arrays.hashCode(blob);
        }

        @Override
        public String toString() {
            return "0x" + Integer.toHexString(tag) + "=" + (blob != null ? "[" + blob.length + "B]" : String.valueOf(num));
        }
    }

    public static Param find(List<Param> params, int tag) {
        if (params == null) return null;
        for (Param p : params) if (p.tag == tag) return p;
        return null;
    }

    public static boolean has(List<Param> params, int tag) {
        return find(params, tag) != null;
    }

    /** Every value of a repeatable tag. */
    public static List<Long> all(List<Param> params, int tag) {
        List<Long> out = new ArrayList<>();
        if (params != null) for (Param p : params) if (p.tag == tag) out.add(p.num);
        return out;
    }

    public static Integer intOf(List<Param> params, int tag) {
        Param p = find(params, tag);
        return p == null ? null : p.asInt();
    }

    /** A keystore / KeyMint error as the framework expects it (ServiceSpecificException code). */
    public static final class Error extends Exception {
        public final int code;

        public Error(int code, String message) {
            super(message);
            this.code = code;
        }
    }
}
