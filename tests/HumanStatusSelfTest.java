import cz.pitriss.qcysrv.QcyHumanStatus;

/** Offline, pure Java: exact indices from QCY HT22 asset; no Android required. */
public final class HumanStatusSelfTest {
    private static int checks;
    private static void eq(String expected, boolean ready, Integer index) {
        String actual = QcyHumanStatus.eqText(ready, index);
        if (!expected.equals(actual)) throw new AssertionError("EQ expected '" + expected
                + "' but got '" + actual + "'");
        checks++;
    }
    private static void bat(String expected, boolean ready, boolean fresh, int left, int right) {
        String actual = QcyHumanStatus.batteryText(ready, fresh, left, right);
        if (!expected.equals(actual)) throw new AssertionError("Battery expected '" + expected
                + "' but got '" + actual + "'");
        checks++;
    }
    private static void avail(boolean expected, boolean actual) {
        if (expected != actual) throw new AssertionError("Availability mismatch");
        checks++;
    }
    public static void main(String[] args) {
        eq("Default", true, 1);
        eq("Pop", true, 2);
        eq("Bass Boost", true, 3);
        eq("Rock", true, 4);
        eq("Soft", true, 5);
        eq("Classical", true, 6);
        eq("Spatial Audio", true, 10);
        eq("Gaming", true, 13);
        eq("Soft Immersion", true, 15);
        eq("Original Sound Enhancement", true, 16);
        eq("Clear Vocals", true, 17);
        eq("Custom EQ (0x81)", true, 0x81);
        eq("Custom EQ (0x82)", true, 0x82);
        avail(true, QcyHumanStatus.eqAvailable(true, 0x81));
        avail(true, QcyHumanStatus.eqAvailable(true, 0x82));
        avail(false, QcyHumanStatus.eqAvailable(false, 0x81));
        eq("Unknown (index 0)", true, 0);
        eq("Unknown (index 7)", true, 7);
        eq("Unknown (index 42)", true, 42);
        eq("Unknown", true, null);
        eq("Unavailable", false, 1);
        eq("Unavailable", false, null);
        avail(true, QcyHumanStatus.eqAvailable(true, 1));
        avail(false, QcyHumanStatus.eqAvailable(false, 1));
        avail(false, QcyHumanStatus.eqAvailable(true, 0));
        avail(false, QcyHumanStatus.eqAvailable(true, null));
        bat("30% | 50%", true, true, 30, 50);
        bat("0% | 100%", true, true, 0, 100);
        bat("100% | 100%", true, true, 100, 100);
        bat("Unavailable", false, true, 30, 50);
        bat("Unknown", true, false, 30, 50);
        bat("Unknown", true, true, -1, 50);
        bat("Unknown", true, true, 40, -1);
        bat("Unknown", true, true, 101, 50);
        bat("Unknown", true, true, 30, 101);
        avail(true, QcyHumanStatus.batteryAvailable(true, true, 30, 50));
        avail(false, QcyHumanStatus.batteryAvailable(true, false, 30, 50));
        avail(false, QcyHumanStatus.batteryAvailable(false, true, 30, 50));
        avail(false, QcyHumanStatus.batteryAvailable(true, true, 101, 50));
        System.out.println("HUMAN STATUS PASS: " + checks + " cases");
    }
}
