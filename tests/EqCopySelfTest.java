import cz.pitriss.qcysrv.QcyEqCopy;
import cz.pitriss.qcysrv.QcyProtocol;
import java.util.Arrays;

public final class EqCopySelfTest {
    static void yes(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
    static void reject(Runnable block, String reason) {
        try { block.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("failed to reject: " + reason);
    }
    public static void main(String[] args) {
        String mmm = "81B4F61400B4FB5000021F00A8FD4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005";
        String mm  = "82B4F61400B4FB5000021F000CFE4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005";
        String left = "C4:33:96:17:CF:B5", right = "C4:33:96:15:0C:E3";
        byte[] src = QcyProtocol.fromHex(mmm), dst = QcyProtocol.fromHex(mm);
        String srcSha = QcyProtocol.sha256Hex(src), dstSha = QcyProtocol.sha256Hex(dst);
        QcyEqCopy.Plan plan = QcyEqCopy.plan(left, right, right.toLowerCase(), mmm, srcSha, dstSha, dst);
        byte[] candidate = plan.candidate();
        yes(candidate.length == 59 && candidate[0] == dst[0], "target preset id retained");
        yes(Arrays.equals(Arrays.copyOfRange(candidate, 1, 59), Arrays.copyOfRange(src, 1, 59)),
                "all master/filters copied losslessly");
        yes(!Arrays.equals(candidate, src) && !Arrays.equals(candidate, dst), "preview differs from both states");
        yes(plan.candidateSha256.equals(QcyProtocol.sha256Hex(candidate)), "candidate SHA");
        yes(plan.targetSha256.equals(dstSha) && plan.sourceSha256.equals(srcSha), "source/target SHA");
        yes(QcyProtocol.u(candidate[16]) == 255, "unknown band type FF stays untouched");
        yes(QcyProtocol.u(candidate[58]) == 5, "high-shelf Q type 05 stays untouched");
        reject(() -> QcyEqCopy.plan(left, right, left, mmm, srcSha, dstSha, dst), "wrong bonded device");
        reject(() -> QcyEqCopy.plan(right, right, right, mmm, srcSha, dstSha, dst), "same source and target");
        reject(() -> QcyEqCopy.plan(left, right, right, mmm, dstSha, dstSha, dst), "wrong source hash");
        reject(() -> QcyEqCopy.plan(left, right, right, mmm, srcSha, srcSha, dst), "wrong target hash");
        byte[] brokenType = Arrays.copyOf(dst, dst.length); brokenType[16] = 2;
        reject(() -> QcyEqCopy.plan(left, right, right, mmm, srcSha,
                QcyProtocol.sha256Hex(brokenType), brokenType), "mismatched type");
        reject(() -> QcyEqCopy.requireCustom59(new byte[52]), "52-byte default denied");
        reject(() -> QcyEqCopy.requireCustom59(new byte[87]), "87-byte default denied");
        reject(() -> QcyEqCopy.plan(left, right, right, "", srcSha, dstSha, dst), "missing source");
        yes(Arrays.equals(QcyEqCopy.decodeSavedBackup(mm, dstSha), dst), "saved backup exact");
        reject(() -> QcyEqCopy.decodeSavedBackup(mm, srcSha), "tampered backup digest");
        QcyEqCopy.verifyRestore(right, right, 130, plan.candidateSha256, candidate, dst);
        reject(() -> QcyEqCopy.verifyRestore(right, left, 130,
                plan.candidateSha256, candidate, dst), "restore MAC");
        reject(() -> QcyEqCopy.verifyRestore(right, right, 129,
                plan.candidateSha256, candidate, dst), "restore slot");
        reject(() -> QcyEqCopy.verifyRestore(right, right, 130,
                dstSha, candidate, dst), "restore stale hash");
        System.out.println("EQ COPY 59-BYTE POLICY SELFTEST OK");
    }
}
