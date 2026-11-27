import cz.pitriss.qcysrv.QcyAncTargetRequest;
import java.util.Arrays;

public final class AncTargetRequestSelfTest {
    private static int checks;
    private static void check(boolean value, String name) {
        checks++;
        if (!value) throw new AssertionError(name);
    }
    private static void reject(String mac, String mode, String scene, int strength) {
        try { new QcyAncTargetRequest(mac, mode, scene, strength); }
        catch (IllegalArgumentException ok) { checks++; return; }
        throw new AssertionError("invalid request accepted");
    }
    public static void main(String[] args) {
        QcyAncTargetRequest anc = new QcyAncTargetRequest("c4:33:96:15:0c:e3", "anc", "noisy", 2);
        check(anc.mac.equals("C4:33:96:15:0C:E3"), "canonical target MAC");
        check(anc.isFor("C4:33:96:15:0C:E3"), "target matches");
        check(!anc.isFor("C4:33:96:17:CF:B5"), "second pair must not match");
        check(!anc.isFor(null), "null is not target");
        check(anc.mode.equals("anc") && anc.scene.equals("noisy") && anc.strength == 2,
                "noisy high request");
        check(Arrays.equals(anc.payload, new byte[]{1,1,2}), "measured noisy high bytes");
        check(anc.matchesReadback(new byte[]{1,1,2}), "fresh ANC readback matches");
        check(!anc.matchesReadback(new byte[]{3,1,3}), "transparency is not ANC");
        check(!anc.matchesReadback(null) && !anc.matchesReadback(new byte[]{1,1}),
                "missing response cannot verify");
        QcyAncTargetRequest transparent = new QcyAncTargetRequest("C4:33:96:17:CF:B5",
                "transparency", null, 3);
        check(Arrays.equals(transparent.payload, new byte[]{3,1,3}), "transparency level 3 bytes");
        check(transparent.matchesReadback(new byte[]{3,1,3,7}), "readback trailing bytes allowed");
        check(!transparent.isFor(anc.mac), "target device isolation");
        QcyAncTargetRequest off = new QcyAncTargetRequest(anc.mac, "off", null, 2);
        check(Arrays.equals(off.payload, new byte[]{2,0,0}), "off bytes canonicalized");
        reject(null,"anc","noisy",2);
        reject("C4:33:96:15:0C", "anc", "noisy", 2);
        reject("C4:33:96:15:0C:ZZ", "anc", "noisy", 2);
        reject("C4:33:96:15:0C:E3", "anc", "invalid", 2);
        reject("C4:33:96:15:0C:E3", "transparency", null, 7);
        reject("C4:33:96:15:0C:E3", "anc", "noisy", 3);
        System.out.println("PASS: ANC targeted request " + checks + " checks");
    }
}
