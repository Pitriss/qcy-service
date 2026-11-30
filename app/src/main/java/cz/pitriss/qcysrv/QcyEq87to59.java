package cz.pitriss.qcysrv;

import java.util.Arrays;

/** Verified A30 Default(87B) -> Custom(59B) adaptation, with NO BLE actions. */
public final class QcyEq87to59 {
    private QcyEq87to59() {}

    // This first controlled experiment is restricted to the two actually captured A30s.
    private static final String SOURCE_MAC = "C4:33:96:17:CF:B5";
    private static final String TARGET_MAC = "C4:33:96:15:0C:E3";
    private static final String SOURCE_SHA = "b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1";
    private static final String TARGET_SHA = "662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a";

    private static final int[] SOURCE_FREQ = {20,160,750,400,2900,8000,10000,12275,6000,21600,40,18000};
    private static final int[] SOURCE_TYPES = {2,2,2,2,2,2,3,2,2,2,7,8};
    private static final int[] TARGET_TYPES = {2,255,2,2,2,2,2,5};
    private static final int[] SOURCE_BANDS = {0,1,3,2,4,5};
    private static final int[] TARGET_BANDS = {0,2,3,4,5,6};
    private static final int[] TARGET_ANCHORS = {20,31,160,350,750,2900,8000,10000};

    public static byte[] checkedSource(String sourceMac, String targetMac,
            String sourceHex, String sourceSha256) {
        if (!SOURCE_MAC.equals(QcyEqCopy.mac(sourceMac))
                || !TARGET_MAC.equals(QcyEqCopy.mac(targetMac)))
            throw new IllegalArgumentException("87B transfer is locked to the two recorded A30 MACs");
        if (sourceHex == null || !sourceHex.matches("(?i)[0-9a-f]{174}"))
            throw new IllegalArgumentException("source must contain exactly 87 hexadecimal bytes");
        byte[] source = QcyProtocol.fromHex(sourceHex);
        if (!SOURCE_SHA.equals(QcyEqCopy.sha(sourceSha256))
                || !SOURCE_SHA.equals(QcyProtocol.sha256Hex(source)))
            throw new IllegalArgumentException("87B source SHA-256 is not the recorded A30 capture");
        QcyProtocol.EqState eq = QcyProtocol.decodeEq(source);
        if (eq == null || eq.presetIndex != 1 || eq.filters.size() != SOURCE_FREQ.length)
            throw new IllegalArgumentException("source must be 87-byte Default preset 1 with 12 filters");
        for (int i = 0; i < SOURCE_FREQ.length; ++i) {
            QcyProtocol.EqFilter f = eq.filters.get(i);
            if (f.frequencyHz != SOURCE_FREQ[i] || f.type != SOURCE_TYPES[i])
                throw new IllegalArgumentException("87B source band " + (i + 1) + " layout differs from A30 capture");
        }
        if (!Arrays.equals(QcyProtocol.encodeEq(eq), source))
            throw new IllegalArgumentException("87B source cannot be losslessly encoded");
        return source;
    }

    public static byte[] preview(String sourceMac, String targetMac, String liveTargetMac,
            String sourceHex, String sourceSha256, String targetSha256, byte[] freshTarget) {
        String dst = QcyEqCopy.mac(targetMac);
        if (!dst.equals(QcyEqCopy.mac(liveTargetMac)))
            throw new IllegalArgumentException("connected target MAC mismatch");
        byte[] src = checkedSource(sourceMac, dst, sourceHex, sourceSha256);
        QcyEqCopy.requireCustom59(freshTarget);
        if (!TARGET_SHA.equals(QcyEqCopy.sha(targetSha256))
                || !TARGET_SHA.equals(QcyProtocol.sha256Hex(freshTarget)))
            throw new IllegalArgumentException("59B target differs from the recorded preset 0x82 snapshot");
        QcyProtocol.EqState targetEq = QcyProtocol.decodeEq(freshTarget);
        for (int i = 0; i < 8; ++i) {
            QcyProtocol.EqFilter f = targetEq.filters.get(i);
            if (f.type != TARGET_TYPES[i] || f.frequencyHz != TARGET_ANCHORS[i])
                throw new IllegalArgumentException("59B target band " + (i+1) + " not an approved layout");
        }
        byte[] candidate = Arrays.copyOf(freshTarget, freshTarget.length);
        System.arraycopy(src, 1, candidate, 1, 2); // master gain from Default
        for (int i = 0; i < SOURCE_BANDS.length; ++i) {
            int srcOff = 3 + SOURCE_BANDS[i] * 7;
            int dstOff = 3 + TARGET_BANDS[i] * 7;
            System.arraycopy(src, srcOff, candidate, dstOff, 6); // preserve target type byte
        }
        QcyEqCopy.requireCustom59(candidate);
        if (candidate[0] != freshTarget[0]
                || !Arrays.equals(Arrays.copyOfRange(candidate, 10, 17),
                        Arrays.copyOfRange(freshTarget, 10, 17))
                || !Arrays.equals(Arrays.copyOfRange(candidate, 52, 59),
                        Arrays.copyOfRange(freshTarget, 52, 59)))
            throw new IllegalArgumentException("target preset/opaque/shelf changed");
        return candidate;
    }

    /** Shares only the immutable 59B backup and verified-write engine; never spoofs a raw 59B source. */
    public static QcyEqCopy.Plan plan(String sourceMac, String targetMac, String liveTargetMac,
            String sourceHex, String sourceSha256, String targetSha256, byte[] freshTarget) {
        byte[] candidate = preview(sourceMac, targetMac, liveTargetMac,
                sourceHex, sourceSha256, targetSha256, freshTarget);
        return QcyEqCopy.plan(sourceMac, targetMac, liveTargetMac,
                QcyProtocol.hex(candidate), QcyProtocol.sha256Hex(candidate),
                targetSha256, freshTarget);
    }
}
