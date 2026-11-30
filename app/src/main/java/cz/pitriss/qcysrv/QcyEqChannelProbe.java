package cz.pitriss.qcysrv;

import java.util.Arrays;

/**
 * One outstanding read-only JieLi EQ-side query at a time.
 * Does not encode, send, decode, or write EQ; retains exact reply bytes only.
 * Separate pure-Java state machine to test serial matching, timeouts and reset.
 */
public final class QcyEqChannelProbe {
    public static final class Slot {
        public final int itemId;
        public String state = "idle";
        public int serial = -1;
        public long token;
        public long readMs;
        public byte[] raw;
        public Integer rcspStatus;

        private Slot(int itemId) { this.itemId = itemId; }
    }

    public final Slot left = new Slot(QcyProtocol.ITEM_EQ_LEFT);
    public final Slot right = new Slot(QcyProtocol.ITEM_EQ_RIGHT);

    public Slot slot(int itemId) {
        if (itemId == QcyProtocol.ITEM_EQ_LEFT) return left;
        if (itemId == QcyProtocol.ITEM_EQ_RIGHT) return right;
        throw new IllegalArgumentException("Not a channel-EQ item: " + itemId);
    }

    public boolean busy() { return left.serial >= 0 || right.serial >= 0; }

    public long begin(int itemId, int serial) {
        if (serial < 0 || serial > 255 || busy())
            throw new IllegalStateException("Probe already running or serial out of range");
        Slot s = slot(itemId);
        s.raw = null;
        s.readMs = 0;
        s.rcspStatus = null;
        s.serial = serial;
        s.state = "pending";
        return ++s.token;
    }

    public boolean onError(int serial, int rcspStatus) {
        if (rcspStatus == 0) return false;
        Slot s = pendingBySerial(serial);
        if (s == null) return false;
        s.rcspStatus = rcspStatus;
        s.serial = -1;
        s.state = "rcsp_error";
        return true;
    }

    /** Accept only an expected item with a matching RCSP serial. */
    public boolean onReply(int serial, int itemId, byte[] raw, long nowMs) {
        if (raw == null) return false;
        Slot s = slot(itemId);
        if (s.serial < 0 || s.serial != serial || !"pending".equals(s.state)) return false;
        s.raw = Arrays.copyOf(raw, raw.length);
        s.readMs = nowMs;
        s.serial = -1;
        s.state = raw.length == 0 ? "empty" : "ready";
        return true;
    }

    public boolean timeout(int itemId, int serial, long token) {
        Slot s = slot(itemId);
        if (s.serial != serial || s.token != token || !"pending".equals(s.state))
            return false;
        s.serial = -1;
        s.state = "timeout";
        return true;
    }

    /** Discard replies when a pair changes, BLE disconnects, or service stops. */
    public void reset(boolean disconnected) {
        resetSlot(left, disconnected);
        resetSlot(right, disconnected);
    }

    private Slot pendingBySerial(int serial) {
        if (left.serial == serial && "pending".equals(left.state)) return left;
        if (right.serial == serial && "pending".equals(right.state)) return right;
        return null;
    }

    private static void resetSlot(Slot s, boolean disconnected) {
        s.state = s.serial >= 0 ? "interrupted" : (disconnected ? "not_ready" : "idle");
        s.serial = -1;
        ++s.token;
        s.raw = null;
        s.readMs = 0;
        s.rcspStatus = null;
    }
}
