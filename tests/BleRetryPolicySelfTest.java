import cz.pitriss.qcysrv.QcyBleRetryPolicy;

public final class BleRetryPolicySelfTest {
    private static int checks;
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    public static void main(String[] args) {
        check(QcyBleRetryPolicy.lowLatencyScan(false, 0), "first scan always fast");
        check(QcyBleRetryPolicy.lowLatencyScan(true, 50), "A2DP scan always fast");
        check(!QcyBleRetryPolicy.lowLatencyScan(false, 1), "idle subsequent scan balanced");
        long[] activeScans = {2000, 4000, 8000, 15000, 15000};
        long[] idleScans = {15000, 30000, 60000, 120000, 120000};
        long[] activeConn = {2000, 8000, 15000, 30000, 30000};
        long[] idleConn = {8000, 15000, 30000, 60000, 60000};
        for (int i = 0; i < activeScans.length; i++) {
            int n = i + 1;
            check(QcyBleRetryPolicy.scanDelayMillis(true, n) == activeScans[i], "active scan " + n);
            check(QcyBleRetryPolicy.scanDelayMillis(false, n) == idleScans[i], "idle scan " + n);
            check(QcyBleRetryPolicy.connectionDelayMillis(true, n) == activeConn[i], "active conn " + n);
            check(QcyBleRetryPolicy.connectionDelayMillis(false, n) == idleConn[i], "idle conn " + n);
        }
        check(QcyBleRetryPolicy.scanDelayMillis(true, 100) == 15000, "active scan bounded");
        check(QcyBleRetryPolicy.scanDelayMillis(false, 100) == 120000, "idle scan bounded");
        check(QcyBleRetryPolicy.connectionDelayMillis(true, 100) == 30000, "active conn bounded");
        check(QcyBleRetryPolicy.connectionDelayMillis(false, 100) == 60000, "idle conn bounded");
        System.out.println("PASS: BLE retry policy " + checks + " checks");
    }
}
