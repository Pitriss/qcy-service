package cz.pitriss.qcysrv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class EqTuneSelfTest {
    private static final String MAC = "C4:33:96:15:0C:E3";
    private static final String OTHER = "C4:33:96:17:CF:B5";
    private static final String BASE_SHA = "e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34";
    private static final String V2_SHA = "dfcf01d335d75668a9bfb6ed2793294a2a1680bc4aca5dbb8b08dd68248277a4";
    private static final byte[] BASE = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00088FA50000290010CFE5A0002EE02D4FE640002540BE204500002401FFA002C010210275802960005");
    private static final byte[] V2 = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00024FA50000290010CFE5A0002EE02D4FE640002540BE204500002401F2C012C010210275802960005");

    private interface CheckedAction { void run() throws IOException; }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static void rejects(CheckedAction action, String detail) throws IOException {
        try {
            action.run();
            throw new AssertionError(detail);
        } catch (IllegalArgumentException expected) {
            // Expected guard failure.
        }
    }

    private static byte[] modified(byte[] source, int offset, int value) {
        byte[] result = source.clone();
        result[offset] = (byte) value;
        return result;
    }

    private static void verifyPayloads() {
        check(BASE.length == 59 && V2.length == 59, "two 59B snapshots");
        check(BASE_SHA.equals(QcyProtocol.sha256Hex(BASE)), "baseline digest");
        check(V2_SHA.equals(QcyProtocol.sha256Hex(V2)), "candidate digest");
        check(Arrays.equals(V2, QcyEqTune.checkedCandidate()), "candidate exact bytes");
        List<Integer> changedOffsets = new ArrayList<>();
        for (int i = 0; i < BASE.length; i++) {
            if (BASE[i] != V2[i]) changedOffsets.add(i);
        }
        check(changedOffsets.equals(Arrays.asList(19, 47, 48)), "exact changed offsets");
        QcyProtocol.EqState before = QcyProtocol.decodeEq(BASE);
        QcyProtocol.EqState after = QcyProtocol.decodeEq(V2);
        check(before.presetIndex == 130 && after.presetIndex == 130, "preset retained");
        check(before.masterGainCentiDb == -1500 && after.masterGainCentiDb == -1500, "preamp retained");
        check(before.filters.size() == 8 && after.filters.size() == 8, "eight filters");
        int[] types = {2, 255, 2, 2, 2, 2, 2, 5};
        for (int i = 0; i < 8; i++) {
            QcyProtocol.EqFilter old = before.filters.get(i);
            QcyProtocol.EqFilter tuned = after.filters.get(i);
            check(old.frequencyHz == tuned.frequencyHz && old.qHundredths == tuned.qHundredths
                    && old.type == types[i] && tuned.type == types[i], "filter layout retained");
            if (i == 2) {
                check(old.frequencyHz == 160 && old.gainCentiDb == -1400
                        && tuned.gainCentiDb == -1500, "160 Hz change");
            } else if (i == 6) {
                check(old.frequencyHz == 8000 && old.gainCentiDb == 250
                        && tuned.gainCentiDb == 300, "8000 Hz change");
            } else {
                check(old.gainCentiDb == tuned.gainCentiDb, "unrelated gains retained");
            }
        }
        byte[] packet = QcyProtocol.eqWritePreview(after, true, 0x35);
        check(java.util.HexFormat.of().formatHex(packet).contains(
                java.util.HexFormat.of().formatHex(V2)), "write frame retains exact payload");
    }

    public static void main(String[] args) throws IOException {
        verifyPayloads();
        QcyEqTune.requireTarget(MAC);
        rejects(() -> QcyEqTune.requireTarget(OTHER), "wrong explicit MAC");
        rejects(() -> QcyEqTune.requireTarget(null), "missing explicit MAC");
        check(QcyEqTune.identity(MAC, 0x2007, 0x1C52, 0x8076, 247), "verified target");
        check(!QcyEqTune.identity(OTHER, 0x2007, 0x1C52, 0x8076, 247), "wrong live MAC");
        check(!QcyEqTune.identity(MAC, 0x2008, 0x1C52, 0x8076, 247), "wrong firmware");
        check(!QcyEqTune.identity(MAC, null, 0x1C52, 0x8076, 247), "unknown firmware");
        check(!QcyEqTune.identity(MAC, 0x2007, 0x1C53, 0x8076, 247), "wrong VID");
        check(!QcyEqTune.identity(MAC, 0x2007, 0x1C52, 0x8077, 247), "wrong PID");
        check(!QcyEqTune.identity(MAC, 0x2007, 0x1C52, 0x8076, 246), "wrong MTU");

        Path backup = Path.of(args[0], "mm-v1.bin");
        QcyEqTune tune = new QcyEqTune();
        rejects(() -> tune.prepare(V2, backup), "stale baseline after v2");
        rejects(() -> tune.prepare(modified(BASE, 0, 0x83), backup), "different Custom preset");
        rejects(() -> tune.prepare(Arrays.copyOf(BASE, 52), backup), "wrong layout");
        check(!Files.exists(backup) && !tune.isPrepared(), "rejections leave no backup or plan");
        Files.write(backup, V2);
        rejects(() -> tune.prepare(BASE, backup), "existing backup conflict");
        check(!tune.isPrepared() && Arrays.equals(Files.readAllBytes(backup), V2),
                "conflicting backup retained");
        Files.delete(backup);

        tune.prepare(BASE, backup);
        tune.prepare(BASE, backup); // Exact existing backup may be reused.
        check(tune.isPrepared() && Arrays.equals(BASE, QcyEqTune.loadBackup(backup)), "immutable v1");
        rejects(() -> tune.consume(BASE_SHA, V2_SHA, null), "missing explicit write confirmation");
        rejects(() -> tune.consume(V2_SHA, V2_SHA, QcyEqTune.ACK_APPLY), "wrong approval hash");
        check(Arrays.equals(V2, tune.consume(BASE_SHA, V2_SHA, QcyEqTune.ACK_APPLY)), "approved write bytes");
        rejects(() -> tune.consume(BASE_SHA, V2_SHA, QcyEqTune.ACK_APPLY), "repeat apply");
        QcyEqTune.verifyApplyBaseline(BASE, QcyEqTune.loadBackup(backup));
        rejects(() -> QcyEqTune.verifyApplyBaseline(V2, QcyEqTune.loadBackup(backup)), "stale APPLY");
        tune.prepare(BASE, backup);
        tune.clear(); // GATT teardown invalidates the plan.
        rejects(() -> tune.consume(BASE_SHA, V2_SHA, QcyEqTune.ACK_APPLY), "apply after disconnect");
        check(Arrays.equals(BASE, QcyEqTune.loadBackup(backup)), "backup survives disconnect");

        byte[] reply = new byte[61];
        reply[0] = QcyProtocol.ITEM_EQ;
        reply[1] = 59;
        System.arraycopy(V2, 0, reply, 2, V2.length);
        QcyEqTune.requireReadPayload(reply);
        rejects(() -> QcyEqTune.requireReadPayload(null), "missing readback");
        rejects(() -> QcyEqTune.requireReadPayload(Arrays.copyOf(reply, 60)), "truncated readback");
        rejects(() -> QcyEqTune.requireReadPayload(Arrays.copyOf(reply, 122)), "ambiguous readback");

        byte[] saved = QcyEqTune.loadBackup(backup);
        byte[] partial = modified(BASE, 19, 0x24);
        check(QcyEqTune.applyReadback(V2) == QcyEqTune.Readback.EXACT, "simulated exact write");
        check(QcyEqTune.applyReadback(BASE) == QcyEqTune.Readback.UNCHANGED, "simulated no effect");
        check(QcyEqTune.applyReadback(partial) == QcyEqTune.Readback.PARTIAL, "simulated partial write");
        QcyEqCopy.verifyAutomaticRollback(MAC, MAC, partial, saved);
        check(Arrays.equals(BASE, saved), "simulated rollback reuses exact v1");
        rejects(() -> QcyEqTune.applyReadback(modified(partial, 16, 2)), "opaque type changed");
        rejects(() -> QcyEqTune.applyReadback(modified(partial, 26, 0x20)), "unrelated EQ change");
        QcyEqTune.verifyRestore(V2_SHA, V2, saved);
        QcyEqTune.verifyRestore(QcyProtocol.sha256Hex(partial), partial, saved);
        rejects(() -> QcyEqTune.verifyRestore(BASE_SHA, V2, saved), "stale RESTORE");
        rejects(() -> QcyEqTune.verifyRestore(V2_SHA, V2, V2), "unexpected RESTORE backup");
        check(Arrays.equals(BASE, saved), "simulated verified v2 to v1 restore");
        System.out.println("EqTuneSelfTest OK");
    }
}
