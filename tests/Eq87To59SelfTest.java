import cz.pitriss.qcysrv.QcyEq87to59;
import cz.pitriss.qcysrv.QcyEqCopy;
import cz.pitriss.qcysrv.QcyProtocol;
import java.util.Arrays;

public final class Eq87To59SelfTest {
    private static final String SRC_MAC="C4:33:96:17:CF:B5", DST_MAC="C4:33:96:15:0C:E3";
    private static final String SRC="0124FA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960003F32F9001C800027017C800640002605400004600022800000046000750460000460008";
    private static final String DST="82B4F61400B4FB5000021F000CFE4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005";
    private static final String SRC_SHA="b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1";
    private static final String DST_SHA="662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a";
    private static final String RESULT_SHA="e73178ba3d1e782e11da5677640a6558aec038fef2eb53a6fc332eeb92050b34";
    private static void ok(boolean b, String msg) { if(!b)throw new AssertionError(msg); }
    private static void rejects(Runnable r, String msg){try{r.run();}catch(IllegalArgumentException ex){return;}throw new AssertionError("accepted " + msg);}
    public static void main(String[] args) {
        byte[] target = QcyProtocol.fromHex(DST);
        byte[] src = QcyProtocol.fromHex(SRC);
        byte[] candidate=QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,DST_SHA,target);
        ok(QcyProtocol.sha256Hex(candidate).equals(RESULT_SHA), "known 87-to-59 candidate hash");
        ok(QcyProtocol.u(candidate[0])==130 && candidate.length==59, "preset and length");
        ok(Arrays.equals(Arrays.copyOfRange(target,10,17),Arrays.copyOfRange(candidate,10,17)),"opaque retained");
        ok(Arrays.equals(Arrays.copyOfRange(target,52,59),Arrays.copyOfRange(candidate,52,59)),"high shelf retained");
        ok(!Arrays.equals(candidate,target),"changed EQ");
        QcyEqCopy.Plan plan=QcyEq87to59.plan(SRC_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,DST_SHA,target);
        ok(Arrays.equals(candidate,plan.candidate()),"plan candidate exact");
        ok(plan.targetSha256.equals(DST_SHA) && plan.candidateSha256.equals(RESULT_SHA),"approved hashes");
        QcyEqCopy.verifyApply(plan,DST_MAC,DST_MAC,DST_SHA,RESULT_SHA,target,target);
        rejects(()->QcyEq87to59.preview(DST_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,DST_SHA,target),"identical source/target");
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,SRC_MAC,SRC,SRC_SHA,DST_SHA,target),"wrong connected MAC");
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC,DST_SHA,DST_SHA,target),"source hash mismatch");
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,SRC_SHA,target),"target hash mismatch");
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC.substring(0,104),SRC_SHA,DST_SHA,target),"short 87B");
        byte[] brokenSource=Arrays.copyOf(src,src.length); brokenSource[0]=(byte)0x82;
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,QcyProtocol.hex(brokenSource),QcyProtocol.sha256Hex(brokenSource),DST_SHA,target),"wrong source preset");
        byte[] brokenTarget=Arrays.copyOf(target,target.length);brokenTarget[16]=2;
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,QcyProtocol.sha256Hex(brokenTarget),brokenTarget),"opaque type changed");
        byte[] stale=Arrays.copyOf(target,target.length);stale[0]=(byte)0x81;
        rejects(()->QcyEq87to59.preview(SRC_MAC,DST_MAC,DST_MAC,SRC,SRC_SHA,DST_SHA,stale),"stale target hash");
        rejects(()->QcyEqCopy.verifyApply(plan,SRC_MAC,DST_MAC,DST_SHA,RESULT_SHA,target,target),"apply MAC mismatch");
        rejects(()->QcyEqCopy.verifyApply(plan,DST_MAC,DST_MAC,DST_SHA,SRC_SHA,target,target),"apply candidate hash mismatch");
        ok(Arrays.equals(src,QcyProtocol.fromHex(SRC)),"source not modified");
        System.out.println("EQ 87-TO-59 GUARDED PLAN SELFTEST OK");
    }
}
