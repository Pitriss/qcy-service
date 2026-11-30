import cz.pitriss.qcysrv.QcyEqChannelProbe;
import cz.pitriss.qcysrv.QcyProtocol;

public final class EqChannelProbeSelfTest {
    private static void check(boolean yes, String message) {
        if (!yes) throw new AssertionError(message);
    }
    private static void eq(String hex, byte[] actual) {
        check(hex.equals(QcyProtocol.hex(actual)), hex + " != " + QcyProtocol.hex(actual));
    }
    public static void main(String[] args) {
        // Both candidate channel reads are RCSP requestData (0xFE), not SET (0x46/0x47).
        eq("FEDCBAC0FF000431FE0146EF", QcyProtocol.request(QcyProtocol.ITEM_EQ_LEFT, true, 0x31));
        eq("FEDCBAC0FF000432FE0147EF", QcyProtocol.request(QcyProtocol.ITEM_EQ_RIGHT, true, 0x32));
        QcyProtocol.Frame query = new QcyProtocol.RcspParser().feed(
                QcyProtocol.request(QcyProtocol.ITEM_EQ_LEFT, true, 0x31)).get(0);
        check(query.command && query.serial == 0x31 && query.opcode == QcyProtocol.RCSP_CUSTOM
                && "FE0146".equals(QcyProtocol.hex(query.payload)), "left is GET-only");
        QcyEqChannelProbe p = new QcyEqChannelProbe();
        check(!p.busy() && "idle".equals(p.left.state), "initial state");
        long lt = p.begin(QcyProtocol.ITEM_EQ_LEFT, 0x31);
        check(p.busy() && "pending".equals(p.left.state), "left pending");
        check(!p.onReply(0x30, QcyProtocol.ITEM_EQ_LEFT, new byte[]{1}, 100), "wrong serial ignored");
        check(!p.onReply(0x31, QcyProtocol.ITEM_EQ_RIGHT, new byte[]{1}, 100), "wrong item ignored");
        check(!p.onError(0x30, 2) && !p.onError(0x31, 0), "non-error ignored");
        try { p.begin(QcyProtocol.ITEM_EQ_RIGHT, 0x32); throw new AssertionError("overlap accepted"); }
        catch (IllegalStateException expected) { /* serializes probes */ }
        byte[] response = new byte[]{(byte)0x82, (byte)0xFF, 0};
        check(p.onReply(0x31, QcyProtocol.ITEM_EQ_LEFT, response, 123), "valid left reply");
        response[0] = 0;
        eq("82FF00", p.left.raw);
        check(!p.busy() && "ready".equals(p.left.state) && p.left.readMs == 123, "left ready");
        check(!p.timeout(QcyProtocol.ITEM_EQ_LEFT, 0x31, lt), "completed timeout ignored");
        long rt = p.begin(QcyProtocol.ITEM_EQ_RIGHT, 0x32);
        check(p.onError(0x32, 3) && "rcsp_error".equals(p.right.state)
                && Integer.valueOf(3).equals(p.right.rcspStatus), "error belongs to right");
        check(!p.timeout(QcyProtocol.ITEM_EQ_RIGHT, 0x32, rt), "error timeout ignored");
        lt = p.begin(QcyProtocol.ITEM_EQ_LEFT, 0x33);
        check(p.left.raw == null && p.left.readMs == 0, "fresh probe clears stale raw");
        check(p.timeout(QcyProtocol.ITEM_EQ_LEFT, 0x33, lt), "valid timeout");
        check(!p.onReply(0x33, QcyProtocol.ITEM_EQ_LEFT, new byte[]{1}, 1), "late reply ignored");
        rt = p.begin(QcyProtocol.ITEM_EQ_RIGHT, 0x34);
        check(p.onReply(0x34, QcyProtocol.ITEM_EQ_RIGHT, new byte[0], 200)
                && "empty".equals(p.right.state), "zero-length reply tracked");
        rt = p.begin(QcyProtocol.ITEM_EQ_RIGHT, 0x35);
        p.reset(true);
        check(!p.busy() && "interrupted".equals(p.right.state)
                && "not_ready".equals(p.left.state), "disconnect interrupts pending only");
        check(!p.timeout(QcyProtocol.ITEM_EQ_RIGHT, 0x35, rt), "disconnect cancels timer");
        p.reset(false);
        check("idle".equals(p.left.state) && "idle".equals(p.right.state), "new pair reset");
        System.out.println("EQ CHANNEL READ-ONLY SELFTEST OK");
    }
}
