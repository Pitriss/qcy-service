import cz.pitriss.qcysrv.QcyDeviceIdentity;

/** Offline identity tests, no Android SDK or Bluetooth hardware required. */
public final class DeviceIdentitySelfTest {
    private static int tests;

    private static void check(boolean condition, String what) {
        ++tests;
        if (!condition) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        QcyDeviceIdentity identity = new QcyDeviceIdentity();
        check(identity.mac() == null, "initial identity unknown");
        check(QcyDeviceIdentity.normalize(null) == null, "null MAC rejected");
        check(QcyDeviceIdentity.normalize("AA:BB:CC:DD:EE") == null, "short MAC rejected");
        check(QcyDeviceIdentity.normalize("AA:BB:CC:DD:EE:GG") == null, "nonhex MAC rejected");
        check(QcyDeviceIdentity.normalize("random BLE address") == null, "non-MAC rejected");
        check(!identity.rememberBonded("unknown"), "invalid MAC not accepted");
        check(identity.mac() == null, "invalid MAC cannot set identity");
        check(identity.rememberBonded("aa:bb:cc:dd:ee:ff"), "first bonded pair recognized");
        check("AA:BB:CC:DD:EE:FF".equals(identity.mac()), "canonical uppercase MAC");
        check(!identity.rememberBonded("AA:BB:CC:DD:EE:FF"), "same pair reconnect does not change identity");
        check("AA:BB:CC:DD:EE:FF".equals(identity.mac()), "last identity retained while disconnected");
        check(identity.rememberBonded("00:11:22:33:44:55"), "second bonded pair changes identity");
        check("00:11:22:33:44:55".equals(identity.mac()), "second pair correctly identified");
        check(!identity.rememberBonded("wrong"), "bad input cannot overwrite second pair");
        check("00:11:22:33:44:55".equals(identity.mac()), "last good identity still present");
        QcyDeviceIdentity restored = new QcyDeviceIdentity("00:11:22:33:44:55");
        check("00:11:22:33:44:55".equals(restored.mac()), "last known MAC restored across service restart");
        check(!restored.rememberBonded("00:11:22:33:44:55"), "same pair after restart");
        check(restored.rememberBonded("AA:BB:CC:DD:EE:FF"), "pair switch after restart");
        System.out.println("QCY DEVICE IDENTITY SELFTEST OK (" + tests + " checks)");
    }
}
