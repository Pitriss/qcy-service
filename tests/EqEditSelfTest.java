package cz.pitriss.qcysrv;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
        historyPublication(Path.of(args[0]));
        concurrentHistory(Path.of(args[0]));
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
        QcyEqEdit.History history = new QcyEqEdit.History(directory, EqEditSelfTest::syncDirectory);
        byte[] b = tune.candidate();
        byte[] c = plan(b, "3:gain:-1300 0:master:-1450").candidate();
        history.save(DEVICE, A);
        history.save(DEVICE, b);
        history.save(DEVICE, A);
        QcyEqEdit.History restarted = new QcyEqEdit.History(directory, EqEditSelfTest::syncDirectory);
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

    private static void historyPublication(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("edit-publication"));
        Path target = directory.resolve(DEVICE.filePrefix() + "82." + sha(A) + ".bin");
        Path incomplete = Files.write(directory.resolve("eq-edit-interrupted.pending"), new byte[]{A[0]});
        AtomicInteger syncs = new AtomicInteger();
        QcyEqEdit.History normal = new QcyEqEdit.History(directory, dir -> {
            check(Arrays.equals(A, Files.readAllBytes(target)), "directory sync follows full publication");
            if (syncs.incrementAndGet() == 1) throw new IOException("injected snapshot directory sync");
            syncDirectory(dir);
        });
        check(normal.list(MAC).isEmpty(), "incomplete pending is excluded from history");
        rejects(() -> normal.load(DEVICE, 0x82, sha(A)), "pending cannot be restored");

        QcyEqEdit.History brokenMove = new QcyEqEdit.History(directory, (pending, destination) -> {
            check(target.equals(destination) && directory.equals(pending.getParent())
                    && Files.notExists(destination) && Arrays.equals(A, Files.readAllBytes(pending)),
                    "move receives full bytes in the target directory");
            throw new AtomicMoveNotSupportedException("private source", "private target", "injected");
        }, dir -> { throw new AssertionError("directory sync after failed move"); });
        ioRejects(() -> brokenMove.save(DEVICE, A), "publish snapshot: AtomicMoveNotSupportedException");
        check(normal.list(MAC).isEmpty(), "failed publication leaves no snapshot");
        try (var entries = Files.list(directory)) {
            check(entries.toList().equals(List.of(incomplete)), "failed publication cleans only its pending file");
        }

        Files.write(target, new byte[]{A[0]});
        rejects(() -> normal.save(DEVICE, A), "truncated snapshot");
        check(Files.size(target) == 1, "truncated target remains untouched");
        Files.delete(target);

        Path linkSource = directory.resolve("link-source");
        Files.createSymbolicLink(target, linkSource.getFileName());
        rejects(() -> normal.save(DEVICE, A), "dangling snapshot symlink");
        check(Files.isSymbolicLink(target) && Files.notExists(linkSource), "dangling symlink remains untouched");
        Files.write(linkSource, A);
        rejects(() -> normal.save(DEVICE, A), "snapshot symlink to exact bytes");
        check(Files.isSymbolicLink(target) && Arrays.equals(A, Files.readAllBytes(linkSource)),
                "valid symlink referent remains untouched");
        check(syncs.get() == 0, "invalid snapshots never reach directory sync");
        Files.delete(target);

        ioRejects(() -> normal.save(DEVICE, A), "injected snapshot directory sync");
        Object publishedKey = Files.readAttributes(target, BasicFileAttributes.class).fileKey();
        normal.save(DEVICE, A);
        check(syncs.get() == 2 && publishedKey.equals(Files.readAttributes(target, BasicFileAttributes.class).fileKey()),
                "retry syncs the already published snapshot without replacing it");
        try (var entries = Files.newDirectoryStream(directory, "eq-edit-*.pending")) {
            check(entries.iterator().next().equals(incomplete), "unrelated pending survives");
        }
    }

    private static void concurrentHistory(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("edit-concurrent"));
        AtomicInteger moves = new AtomicInteger();
        QcyEqEdit.History.MoveSnapshot move = (pending, target) -> {
            check(moves.incrementAndGet() == 1, "only one writer may publish the same snapshot");
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE);
            check(Files.notExists(pending, LinkOption.NOFOLLOW_LINKS), "rename consumed the pending name");
        };
        QcyEqEdit.History first = new QcyEqEdit.History(directory, move, EqEditSelfTest::syncDirectory);
        QcyEqEdit.History second = new QcyEqEdit.History(directory, move, EqEditSelfTest::syncDirectory);
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> { start.await(); first.save(DEVICE, A); return null; });
            var two = executor.submit(() -> { start.await(); second.save(DEVICE, A); return null; });
            start.countDown();
            one.get(10, TimeUnit.SECONDS);
            two.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        check(moves.get() == 1 && first.list(MAC).size() == 1, "concurrent saves share one valid snapshot");
    }

    private static void syncDirectory(Path directory) throws IOException {
        try (FileChannel dir = FileChannel.open(directory, StandardOpenOption.READ)) {
            dir.force(true);
        }
    }

    private static void ioRejects(CheckedAction action, String message) throws Exception {
        try {
            action.run();
        } catch (IOException expected) {
            check(message.equals(expected.getMessage()), "expected diagnostic: " + message);
            return;
        }
        throw new AssertionError("I/O failure was not propagated: " + message);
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
