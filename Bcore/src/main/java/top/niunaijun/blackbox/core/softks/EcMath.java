package top.niunaijun.blackbox.core.softks;

import java.math.BigInteger;
import java.security.spec.ECField;
import java.security.spec.ECFieldFp;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;

/**
 * The public point s*G of an imported EC private key (PKCS#8 does not always carry it).
 * Plain affine double-and-add over a prime field; only used once per imported key.
 */
final class EcMath {
    private EcMath() {}

    static ECPoint publicPoint(BigInteger s, ECParameterSpec spec) {
        ECField field = spec.getCurve().getField();
        if (!(field instanceof ECFieldFp)) throw new IllegalArgumentException("binary curves not supported");
        BigInteger p = ((ECFieldFp) field).getP();
        BigInteger a = spec.getCurve().getA();
        ECPoint r = ECPoint.POINT_INFINITY;
        ECPoint q = spec.getGenerator();
        for (int i = s.bitLength() - 1; i >= 0; i--) {
            r = add(r, r, a, p);
            if (s.testBit(i)) r = add(r, q, a, p);
        }
        return r;
    }

    private static ECPoint add(ECPoint u, ECPoint v, BigInteger a, BigInteger p) {
        if (u.equals(ECPoint.POINT_INFINITY)) return v;
        if (v.equals(ECPoint.POINT_INFINITY)) return u;
        BigInteger x1 = u.getAffineX(), y1 = u.getAffineY(), x2 = v.getAffineX(), y2 = v.getAffineY();
        BigInteger l;
        if (x1.equals(x2)) {
            if (!y1.equals(y2) || y1.signum() == 0) return ECPoint.POINT_INFINITY;
            l = x1.pow(2).multiply(BigInteger.valueOf(3)).add(a).multiply(y1.shiftLeft(1).modInverse(p)).mod(p);
        } else {
            l = y2.subtract(y1).multiply(x2.subtract(x1).modInverse(p)).mod(p);
        }
        BigInteger x3 = l.pow(2).subtract(x1).subtract(x2).mod(p);
        BigInteger y3 = l.multiply(x1.subtract(x3)).subtract(y1).mod(p);
        return new ECPoint(x3, y3);
    }
}
