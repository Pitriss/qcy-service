package cz.pitriss.qcysrv;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Policy for one measured Custom mm experiment on one bonded A30. */
final class QcyEqTune {
    static final String MODE = "mm_v2_tune";
    static final String MAC = "C4:33:96:15:0C:E3";
    static final int PRESET = 0x82;
    static final String BASE_SHA = "e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34";
    static final String CANDIDATE_SHA = "dfcf01d335d75668a9bfb6ed2793294a2a1680bc4aca5dbb8b08dd68248277a4";
    static final String ACK_APPLY = "APPLY_MM_V2_TO_MY_A30";
    static final String ACK_RESTORE = "RESTORE_MM_V1_TO_MY_A30";
    private static final byte[] BASE = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00088FA50000290010CFE5A0002EE02D4FE640002540BE204500002401FFA002C010210275802960005");
    private static final byte[] CANDIDATE = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00024FA50000290010CFE5A0002EE02D4FE640002540BE204500002401F2C012C010210275802960005");

    private boolean prepared;

    boolean isPrepared() { return prepared; }
    void clear() { prepared = false; }

    void prepare(byte[] fresh, Path backup) throws IOException {
        clear();
        requireBaseline(fresh);
        checkedCandidate();
        if (Files.notExists(backup)) {
            Path pending = Files.createTempFile(backup.getParent(), "eq-tune-mm-v1-", ".pending");
            try {
                try (FileOutputStream stream = new FileOutputStream(pending.toFile())) {
                    stream.write(fresh);
                    stream.getFD().sync();
                }
                Files.move(pending, backup);
            } finally {
                Files.deleteIfExists(pending);
            }
        }
        loadBackup(backup);
        prepared = true;
    }

    byte[] consume(String baselineSha, String candidateSha, String confirmation) {
        if (!prepared) throw new IllegalArgumentException("prepare on this connected target first");
        if (!BASE_SHA.equals(QcyEqCopy.sha(baselineSha))
                || !CANDIDATE_SHA.equals(QcyEqCopy.sha(candidateSha))
                || !ACK_APPLY.equals(confirmation))
            throw new IllegalArgumentException("exact baseline and candidate hashes and APPLY confirmation required");
        clear();
        return checkedCandidate();
    }

    static boolean identity(String bondedMac, Integer version, Integer vid, Integer pid, int mtu) {
        return MAC.equalsIgnoreCase(bondedMac) && Integer.valueOf(0x2007).equals(version)
                && Integer.valueOf(0x1C52).equals(vid) && Integer.valueOf(0x8076).equals(pid)
                && mtu == 247;
    }

    static void requireTarget(String target) {
        if (!MAC.equals(QcyEqCopy.mac(target)))
            throw new IllegalArgumentException("wrong explicit bonded target for mm tuning");
    }

    static void requireBaseline(byte[] fresh) {
        QcyEqCopy.requireCustom59(fresh);
        if (!Arrays.equals(fresh, BASE) || !BASE_SHA.equals(QcyProtocol.sha256Hex(fresh)))
            throw new IllegalArgumentException("fresh EQ is not the exact mm v1 baseline");
    }

    static byte[] loadBackup(Path path) throws IOException {
        if (Files.size(path) != QcyEqCopy.BYTES)
            throw new IllegalArgumentException("immutable tune backup has an unexpected length");
        byte[] backup = Files.readAllBytes(path);
        requireBaseline(backup);
        return backup;
    }

    static void verifyApplyBaseline(byte[] fresh, byte[] backup) {
        requireBaseline(backup);
        requireBaseline(fresh);
        if (!Arrays.equals(fresh, backup))
            throw new IllegalArgumentException("fresh EQ differs from immutable tune backup");
    }

    static byte[] checkedCandidate() {
        QcyEqCopy.requireCustom59(BASE);
        QcyEqCopy.requireCustom59(CANDIDATE);
        byte[] expected = BASE.clone();
        expected[19] = 0x24;
        expected[47] = 0x2C;
        expected[48] = 0x01;
        if (QcyProtocol.u(BASE[0]) != PRESET || !BASE_SHA.equals(QcyProtocol.sha256Hex(BASE))
                || !Arrays.equals(expected, CANDIDATE)
                || !CANDIDATE_SHA.equals(QcyProtocol.sha256Hex(CANDIDATE))
                || BASE[19] != (byte) 0x88 || BASE[47] != (byte) 0xFA || BASE[48] != 0)
            throw new IllegalStateException("invalid embedded mm tuning payloads");
        return CANDIDATE.clone();
    }

    static void requireReadPayload(byte[] items) {
        if (items == null || items.length != QcyEqCopy.BYTES + 2
                || QcyProtocol.u(items[0]) != QcyProtocol.ITEM_EQ
                || QcyProtocol.u(items[1]) != QcyEqCopy.BYTES)
            throw new IllegalArgumentException("expected exactly one complete 59-byte EQ response");
    }

    enum Readback { EXACT, UNCHANGED, PARTIAL }

    static Readback applyReadback(byte[] fresh) {
        QcyEqCopy.requireCustom59(fresh);
        if (Arrays.equals(fresh, CANDIDATE)) return Readback.EXACT;
        if (Arrays.equals(fresh, BASE)) return Readback.UNCHANGED;
        for (int i = 0; i < fresh.length; i++) {
            if (fresh[i] != BASE[i] && fresh[i] != CANDIDATE[i])
                throw new IllegalArgumentException("readback differs outside the approved mm tuning bytes");
        }
        return Readback.PARTIAL;
    }

    static void verifyRestore(String currentSha, byte[] fresh, byte[] backup) {
        requireBaseline(backup);
        applyReadback(fresh);
        if (!QcyEqCopy.sha(currentSha).equals(QcyProtocol.sha256Hex(fresh)))
            throw new IllegalArgumentException("fresh EQ hash differs from explicit restore approval");
    }
}
