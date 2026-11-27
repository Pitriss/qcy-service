package cz.pitriss.qcysrv;

import java.util.Locale;

/** Stable BR/EDR bonded address obtained by matching QCY advertisement metadata.
 * Do not substitute the often-changing BLE advertisement address.
 */
public final class QcyDeviceIdentity {
    private String rememberedMac;

    public QcyDeviceIdentity() {}

    public QcyDeviceIdentity(String lastKnownMac) {
        rememberBonded(lastKnownMac);
    }

    /** Canonical MAC, or null for unknown/malformed values. */
    public static String normalize(String mac) {
        if (mac == null || !mac.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")) return null;
        return mac.toUpperCase(Locale.ROOT);
    }

    /** Only accept a MAC already matched against Android bonded devices.
     * Returns true if the identified pair changed (including first identification).
     * The remembered identity deliberately survives BLE disconnects.
     */
    public boolean rememberBonded(String bondedMac) {
        String normalized = normalize(bondedMac);
        if (normalized == null) return false;
        boolean changed = !normalized.equals(rememberedMac);
        rememberedMac = normalized;
        return changed;
    }

    public String mac() { return rememberedMac; }
}
