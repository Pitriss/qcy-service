package cz.pitriss.qcysrv;

import java.util.Arrays;
import java.util.Locale;

/** Strict, offline-verified 59-byte custom EQ transfer policy; never sends BLE. */
public final class QcyEqCopy {
    private QcyEqCopy() {}
    public static final int BYTES = 59;
    static final int MASTER_MIN = -3000, MASTER_MAX = 0;
    static final int FREQUENCY_MIN = 20, FREQUENCY_MAX = 22000;
    static final int GAIN_MIN = -2500, GAIN_MAX = 2500;
    static final int Q_MIN = 10, Q_MAX = 1200;

    public static final class Plan {
        public final String sourceMac, targetMac, sourceSha256, targetSha256, candidateSha256;
        public final int targetPreset;
        private final byte[] target, candidate;
        private Plan(String sourceMac, String targetMac, String sourceSha256,
                String targetSha256, byte[] target, byte[] candidate) {
            this.sourceMac = sourceMac;
            this.targetMac = targetMac;
            this.sourceSha256 = sourceSha256;
            this.targetSha256 = targetSha256;
            this.target = Arrays.copyOf(target, target.length);
            this.candidate = Arrays.copyOf(candidate, candidate.length);
            this.candidateSha256 = QcyProtocol.sha256Hex(candidate);
            this.targetPreset = QcyProtocol.u(target[0]);
        }
        public byte[] target() { return Arrays.copyOf(target, target.length); }
        public byte[] candidate() { return Arrays.copyOf(candidate, candidate.length); }
    }

    public static String mac(String value) {
        if (value == null || !value.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))
            throw new IllegalArgumentException("MAC must be 6 hexadecimal colon-separated bytes");
        return value.toUpperCase(Locale.ROOT);
    }

    public static String sha(String value) {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}"))
            throw new IllegalArgumentException("expected SHA-256 must contain exactly 64 hexadecimal digits");
        return value.toLowerCase(Locale.ROOT);
    }

    public static void requireCustom59(byte[] raw) {
        QcyProtocol.EqState eq = QcyProtocol.decodeEq(raw);
        if (eq == null || raw.length != BYTES || eq.filters.size() != 8
                || eq.presetIndex < 0x81 || eq.presetIndex > 0xFE)
            throw new IllegalArgumentException("requires an 8-filter 59-byte custom preset (0x81..0xFE)");
        if (eq.masterGainCentiDb < MASTER_MIN || eq.masterGainCentiDb > MASTER_MAX)
            throw new IllegalArgumentException("custom EQ preamp outside conservative -30..0 dB range");
        for (int i = 0; i < 8; i++) {
            QcyProtocol.EqFilter f = eq.filters.get(i);
            if (f.frequencyHz < FREQUENCY_MIN || f.frequencyHz > FREQUENCY_MAX
                    || f.gainCentiDb < GAIN_MIN || f.gainCentiDb > GAIN_MAX
                    || f.qHundredths < Q_MIN || f.qHundredths > Q_MAX)
                throw new IllegalArgumentException("custom EQ band " + (i + 1) + " outside tested safety envelope");
        }
        if (!Arrays.equals(QcyProtocol.encodeEq(eq), raw))
            throw new IllegalArgumentException("EQ payload is not losslessly round-trippable");
    }

    public static byte[] checkedSource(String sourceMac, String targetMac,
            String sourceHex, String expectedSourceSha256) {
        if (mac(sourceMac).equals(mac(targetMac)))
            throw new IllegalArgumentException("source and target must be different A30 MACs");
        if (sourceHex == null || !sourceHex.matches("(?i)[0-9a-f]{118}"))
            throw new IllegalArgumentException("source must be exactly 59 hexadecimal bytes");
        byte[] source = QcyProtocol.fromHex(sourceHex);
        requireCustom59(source);
        if (!QcyProtocol.sha256Hex(source).equals(sha(expectedSourceSha256)))
            throw new IllegalArgumentException("source snapshot SHA-256 mismatch");
        return source;
    }

    /** Keep target preset ID and copy only master gain + 8 complete filter records. */
    public static Plan plan(String sourceMac, String targetMac, String liveTargetMac,
            String sourceHex, String expectedSourceSha256, String expectedTargetSha256,
            byte[] freshTarget) {
        String src = mac(sourceMac), dst = mac(targetMac), live = mac(liveTargetMac);
        if (!dst.equals(live)) throw new IllegalArgumentException("connected target MAC mismatch");
        byte[] source = checkedSource(src, dst, sourceHex, expectedSourceSha256);
        requireCustom59(freshTarget);
        String dstSha = sha(expectedTargetSha256);
        if (!QcyProtocol.sha256Hex(freshTarget).equals(dstSha))
            throw new IllegalArgumentException("fresh target SHA-256 mismatch");
        for (int band = 0; band < 8; ++band) {
            int typeOffset = 3 + band * 7 + 6;
            if (source[typeOffset] != freshTarget[typeOffset])
                throw new IllegalArgumentException("band " + (band + 1) + " filter type mismatch; no write allowed");
        }
        byte[] candidate = Arrays.copyOf(source, source.length);
        candidate[0] = freshTarget[0]; // Never switch to the source device's custom-preset slot.
        requireCustom59(candidate);
        return new Plan(src, dst, sha(expectedSourceSha256), dstSha, freshTarget, candidate);
    }

    /** Re-check the prepared plan against a new live read and the immutable saved backup. */
    public static void verifyApply(Plan plan, String targetMac, String liveMac,
            String expectedTargetHash, String expectedCandidateHash,
            byte[] current, byte[] backup) {
        if (plan == null) throw new IllegalArgumentException("no prepared EQ copy plan");
        if (!plan.targetMac.equals(mac(targetMac)) || !plan.targetMac.equals(mac(liveMac)))
            throw new IllegalArgumentException("EQ copy target MAC differs from prepared target");
        requireCustom59(current);
        requireCustom59(backup);
        if (!Arrays.equals(current, plan.target()) || !Arrays.equals(backup, plan.target()))
            throw new IllegalArgumentException("fresh EQ or immutable backup differs from prepared target");
        if (!sha(expectedTargetHash).equals(plan.targetSha256)
                || !sha(expectedCandidateHash).equals(plan.candidateSha256))
            throw new IllegalArgumentException("approved target/candidate hash mismatch");
    }

    /** Strict guard for user-requested restore (works across service restarts). */
    public static void verifyManualRestore(String targetMac, String liveMac, int preset,
            String expectedCurrentHash, String expectedBackupHash,
            byte[] current, byte[] backup) {
        if (!mac(targetMac).equals(mac(liveMac)))
            throw new IllegalArgumentException("restore target MAC mismatch");
        requireCustom59(current);
        requireCustom59(backup);
        if (preset < 0x81 || preset > 0xFE || QcyProtocol.u(current[0]) != preset
                || QcyProtocol.u(backup[0]) != preset)
            throw new IllegalArgumentException("restore preset slot mismatch");
        if (!QcyProtocol.sha256Hex(current).equals(sha(expectedCurrentHash))
                || !QcyProtocol.sha256Hex(backup).equals(sha(expectedBackupHash)))
            throw new IllegalArgumentException("restore current or backup hash mismatch");
        for (int i = 0; i < 8; ++i) {
            int typeOffset = 3 + i * 7 + 6;
            if (current[typeOffset] != backup[typeOffset])
                throw new IllegalArgumentException("restore type mismatch at band " + (i + 1));
        }
    }

    /** Rollback is safe only while still on the same target, custom slot, and filter layout. */
    public static void verifyAutomaticRollback(String targetMac, String liveMac,
            byte[] observed, byte[] backup) {
        requireCustom59(observed);
        requireCustom59(backup);
        verifyManualRestore(targetMac, liveMac, QcyProtocol.u(backup[0]),
                QcyProtocol.sha256Hex(observed), QcyProtocol.sha256Hex(backup),
                observed, backup);
    }

    public static byte[] decodeSavedBackup(String hex, String expectedSha256) {
        byte[] backup = QcyProtocol.fromHex(hex);
        requireCustom59(backup);
        if (!QcyProtocol.sha256Hex(backup).equals(sha(expectedSha256)))
            throw new IllegalArgumentException("stored backup SHA-256 mismatch");
        return backup;
    }

    /** Never restore another preset, a stale snapshot or another bonded A30. */
    public static void verifyRestore(String targetMac, String liveTargetMac, int preset,
            String currentSha256, byte[] current, byte[] backup) {
        if (!mac(targetMac).equals(mac(liveTargetMac)))
            throw new IllegalArgumentException("restore target MAC mismatch");
        requireCustom59(current);
        requireCustom59(backup);
        if (QcyProtocol.u(current[0]) != preset || QcyProtocol.u(backup[0]) != preset)
            throw new IllegalArgumentException("restore preset slot mismatch");
        if (!QcyProtocol.sha256Hex(current).equals(sha(currentSha256)))
            throw new IllegalArgumentException("restore current EQ SHA-256 mismatch");
    }
}
