package cz.pitriss.qcysrv;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

public final class EqEditSelfTest {
    private static final String MAC = "02:00:00:00:00:01";
    private static final String OTHER = "02:00:00:00:00:02";
    private static final String V2_SHA = "dfcf01d335d75668a9bfb6ed2793294a2a1680bc4aca5dbb8b08dd68248277a4";
    private static final String V3_SHA = "685a3dc7d89df6a210ec107224017085ae72a6c93d66c44ac40748c7a26e7dc1";
    private static final byte[] A = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00024FA50000290010CFE5A0002EE02D4FE640002540BE204500002401F2C012C010210275802960005");
    private static final byte[] V3 = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00024FA50000290010CFE5A0002EE02D4FE640002540BE204500002401F2C012C01021027BC02960005");
    private static final QcyEqEdit.Identity DEVICE = identity(MAC);

    public static void main(String[] args) throws Exception {
        check(V2_SHA.equals(sha(A)) && V3_SHA.equals(sha(V3)), "both original fixture hashes");
        QcyEqEdit.Plan tune = plan(A, "8:gain:700");
        check(Arrays.equals(tune.candidate(), V3) && tune.changedOffsets.equals(List.of(54))
                && tune.changes.get(0).before == 600 && tune.changes.get(0).after == 700,
                "mm-v2 to mm-v3 changes exactly one byte at offset 54");
        byte[] arbitrary = A.clone();
        arbitrary[0] = (byte) 0xFE;
        QcyEqEdit.Plan multi = plan(arbitrary, "1:freq:150 1:gain:-2100 3:q:1200 0:master:-2700 8:gain:-934");
        QcyProtocol.EqState decoded = QcyProtocol.decodeEq(multi.candidate());
        check(decoded.presetIndex == 0xFE && decoded.masterGainCentiDb == -2700
                && decoded.filters.get(0).frequencyHz == 150 && decoded.filters.get(0).gainCentiDb == -2100
                && decoded.filters.get(2).qHundredths == 1200 && decoded.filters.get(7).gainCentiDb == -934,
                "arbitrary same-layout slot and multiple absolute edits");
        check(multi.changedOffsets.equals(List.of(1, 2, 3, 5, 6, 21, 22, 54, 55)), "exact multi-edit offsets");
        for (String edits : List.of("", "8:gain:600", "2:gain:1", "8:freq:5000", "8:q:140",
                "9:gain:1", "1:slot:129", "1:type:5", "1:master:-1400", "0:gain:-1400",
                "1:gain:2501", "1:freq:19", "1:q:1201", "0:master:1", "1:gain:2147483648",
                "1:gain:200 1:gain:200", "8:gain:700 8:GAIN:701"))
            rejects(() -> plan(A, edits), edits);
        byte[] unknown = A.clone();
        unknown[9] = 4;
        rejects(() -> plan(unknown, "1:gain:20"), "unknown type");
        check(plan(unknown, "8:gain:701").candidate()[9] == 4, "keep an unrelated unknown filter");
        rejects(() -> QcyEqEdit.plan(DEVICE, V3_SHA, A, "8:gain:700"), "stale hash");
        rejects(() -> plan(Arrays.copyOf(A, 52), "1:freq:140"), "52-byte layout");
        rejects(() -> plan(Arrays.copyOf(A, 87), "1:freq:140"), "87-byte layout");
        byte[] defaultSlot = A.clone();
        defaultSlot[0] = 1;
        rejects(() -> plan(defaultSlot, "1:freq:140"), "default slot");
        rejects(() -> DEVICE.requireTarget(OTHER), "wrong bonded MAC");
        rejects(() -> new QcyEqEdit.Identity(MAC, 0x2008, 0x1C52, 0x8076, 247, true), "firmware");
        rejects(() -> new QcyEqEdit.Identity(MAC, 0x2007, 0x1C51, 0x8076, 247, true), "vendor");
        rejects(() -> new QcyEqEdit.Identity(MAC, 0x2007, 0x1C52, 0x807D, 247, true), "product");
        rejects(() -> new QcyEqEdit.Identity(MAC, 0x2007, 0x1C52, 0x8076, 185, true), "MTU");
        rejects(() -> new QcyEqEdit.Identity(MAC, 0x2007, 0x1C52, 0x8076, 247, false), "Jieli");
        session(tune);
        history(Path.of(args[0]), tune);
        readback(multi, arbitrary);
        System.out.println("EQ Edit PASS");
    }

    private static void session(QcyEqEdit.Plan tune) throws Exception {
        QcyEqEdit.Session session = new QcyEqEdit.Session();
        session.prepare(tune);
        check(!session.admit(true, true) && !session.admit(true, false)
                && session.pending() == tune, "busy admission leaves the current plan intact");
        check(session.admit(false, true) && session.pending() == tune, "apply admission preserves the plan");
        rejects(() -> session.consume(identity(OTHER), V2_SHA, V3_SHA, QcyEqEdit.CONFIRM_APPLY), "wrong apply device");
        rejects(() -> session.consume(DEVICE, V2_SHA, V2_SHA, QcyEqEdit.CONFIRM_APPLY), "wrong candidate hash");
        rejects(() -> session.consume(DEVICE, V2_SHA, V3_SHA, "yes"), "missing confirmation");
        session.observe(A.clone());
        check(session.consume(DEVICE, V2_SHA, V3_SHA, QcyEqEdit.CONFIRM_APPLY) == tune, "authorize once");
        rejects(() -> session.consume(DEVICE, V2_SHA, V3_SHA, QcyEqEdit.CONFIRM_APPLY), "repeat apply");
        rejects(() -> tune.requireFresh(V3), "changed fresh read");
        session.prepare(tune);
        session.observe(V3);
        check(session.pending() == null, "changed observation invalidates");
        session.prepare(tune);
        check(session.admit(false, false) && session.pending() == null, "new plan or restore supersedes old plan");
        session.prepare(tune);
        session.clear();
        rejects(() -> session.consume(DEVICE, V2_SHA, V3_SHA, QcyEqEdit.CONFIRM_APPLY), "disconnect/restart clears");
    }

    private static void history(Path directory, QcyEqEdit.Plan tune) throws Exception {
        QcyEqEdit.History history = new QcyEqEdit.History(directory);
        byte[] b = tune.candidate();
        byte[] c = plan(b, "3:gain:-1300 0:master:-1450").candidate();
        history.save(DEVICE, A);
        history.save(DEVICE, b);
        history.save(DEVICE, A);
        QcyEqEdit.History restarted = new QcyEqEdit.History(directory);
        check(restarted.list(MAC).size() == 2 && restarted.list(OTHER).isEmpty(), "A to B to C history");
        rejects(() -> restarted.load(identity(OTHER), 0x82, sha(b)), "restore wrong identity");
        rejects(() -> restarted.load(DEVICE, 0x83, sha(b)), "restore wrong slot");
        rejects(() -> restarted.restoreCandidate(DEVICE, sha(b), sha(A), c), "restore with stale current SHA");
        byte[] restoreB = restarted.restoreCandidate(DEVICE, sha(c), sha(b), c);
        restarted.save(DEVICE, c);
        check(Arrays.equals(restoreB, b), "restore B after restart");
        byte[] restoreA = restarted.restoreCandidate(DEVICE, sha(restoreB), sha(A), restoreB);
        restarted.save(DEVICE, restoreB);
        check(Arrays.equals(restoreA, A) && restarted.list(MAC).size() == 3, "restore A with all history retained");
        check(Arrays.equals(restarted.rollbackBaseline(DEVICE, c), c), "rollback uses the immediate saved baseline C");
        byte[] changedOpaque = b.clone();
        changedOpaque[10]++;
        rejects(() -> QcyEqEdit.verifyCompatible(A, changedOpaque), "restore changed opaque field");
        byte[] changedType = b.clone();
        changedType[9] = 5;
        rejects(() -> QcyEqEdit.verifyCompatible(A, changedType), "restore changed type");
        Path corrupt = directory.resolve(DEVICE.filePrefix() + "82." + sha(A) + ".bin");
        Files.write(corrupt, b);
        rejects(() -> restarted.save(DEVICE, A), "existing corrupted snapshot");
        check(Arrays.equals(b, Files.readAllBytes(corrupt)), "conflicting snapshot remains untouched");
        check(restarted.list(MAC).stream().anyMatch(s -> s.sha.equals(sha(A)) && !s.valid),
                "history identifies corrupt digest");
    }

    private static void readback(QcyEqEdit.Plan plan, byte[] original) {
        byte[] candidate = plan.candidate();
        check(QcyEqEdit.readback(candidate, original, candidate) == QcyEqEdit.Readback.EXACT, "exact readback");
        check(QcyEqEdit.readback(original, original, candidate) == QcyEqEdit.Readback.UNCHANGED, "unchanged readback");
        int offset = plan.changedOffsets.get(0);
        byte[] partial = original.clone();
        partial[offset] = candidate[offset];
        check(QcyEqEdit.readback(partial, original, candidate) == QcyEqEdit.Readback.PARTIAL, "partial allows rollback");
        check(Arrays.equals(original, plan.baseline()), "rollback target is the immediate baseline");
        partial[17] ^= 1;
        check(QcyEqEdit.readback(partial, original, candidate) == QcyEqEdit.Readback.FOREIGN, "foreign bytes");
        check(QcyEqEdit.readback(null, original, candidate) == QcyEqEdit.Readback.FOREIGN, "missing readback");
    }

    private static QcyEqEdit.Identity identity(String mac) {
        return new QcyEqEdit.Identity(mac, 0x2007, 0x1C52, 0x8076, 247, true);
    }

    private static QcyEqEdit.Plan plan(byte[] raw, String edits) { return QcyEqEdit.plan(DEVICE, sha(raw), raw, edits); }
    private static String sha(byte[] bytes) { return QcyProtocol.sha256Hex(bytes); }

    private static void check(boolean value, String clue) {
        if (!value) throw new AssertionError(clue);
    }

    private interface CheckedAction { void run() throws Exception; }

    private static void rejects(CheckedAction action, String clue) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("accepted " + clue);
    }
}
