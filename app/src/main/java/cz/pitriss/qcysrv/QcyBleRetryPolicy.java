package cz.pitriss.qcysrv;

/** Bounded reconnect backoff. Pure Java so intervals can be tested without Android. */
public final class QcyBleRetryPolicy {
    private QcyBleRetryPolicy() { }

    // Keep the first scan fast even before the A2DP profile proxy is available.
    // Repeated scans while the earbuds are in their case are less power intensive.
    public static boolean lowLatencyScan(boolean targetA2dpConnected, int previousMisses) {
        return targetA2dpConnected || previousMisses == 0;
    }

    public static long scanDelayMillis(boolean targetA2dpConnected, int misses) {
        if (targetA2dpConnected) {
            if (misses <= 1) return 2000;
            if (misses == 2) return 4000;
            if (misses == 3) return 8000;
            return 15000;
        }
        if (misses <= 1) return 15000;
        if (misses == 2) return 30000;
        if (misses == 3) return 60000;
        return 120000;
    }

    public static long connectionDelayMillis(boolean targetA2dpConnected, int failures) {
        if (targetA2dpConnected) {
            // Exactly one fast retry, then increasing delays to avoid GATT storms.
            if (failures <= 1) return 2000;
            if (failures == 2) return 8000;
            if (failures == 3) return 15000;
            return 30000;
        }
        if (failures <= 1) return 8000;
        if (failures == 2) return 15000;
        if (failures == 3) return 30000;
        return 60000;
    }
}
