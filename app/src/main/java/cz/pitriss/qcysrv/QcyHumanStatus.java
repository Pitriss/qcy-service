package cz.pitriss.qcysrv;

/** Human-readable A30 EQ and battery values; no Bluetooth or Android dependencies. */
public final class QcyHumanStatus {
    private QcyHumanStatus() {}

    /**
     * EQ indices from the original QCY Audio APK for HT22 / MeloBuds A30:
     * res/raw/function_ht22_32886.json, eqModel.sysEQ[].eqIndex/name.
     * English labels translate the Chinese names; custom EQ parameters are not
     * compared to the manufacturer's filters. Unknown indices are NOT guessed.
     */
    public static String presetName(int index) {
        switch (index) {
            case 1: return "Default";
            case 2: return "Pop";
            case 3: return "Bass Boost";
            case 4: return "Rock";
            case 5: return "Soft";
            case 6: return "Classical";
            case 10: return "Spatial Audio";
            case 13: return "Gaming";
            case 15: return "Soft Immersion";
            case 16: return "Original Sound Enhancement";
            case 17: return "Clear Vocals";
            default: return null;
        }
    }

    /** Display-only classification; the custom preset's name is not in item 0x22. */
    private static boolean customIndex(int index) {
        return index >= 0x80 && index <= 0xFF;
    }

    public static boolean eqAvailable(boolean ready, Integer index) {
        return ready && index != null && (presetName(index) != null || customIndex(index));
    }

    public static String eqText(boolean ready, Integer index) {
        if (!ready) return "Unavailable";
        if (index == null) return "Unknown";
        String label = presetName(index);
        if (label != null) return label;
        if (customIndex(index))
            return String.format(java.util.Locale.ROOT, "Custom EQ (0x%02X)", index);
        return "Unknown (index " + index + ")";
    }

    private static boolean validBattery(int level) { return level >= 0 && level <= 100; }

    public static boolean batteryAvailable(boolean ready, boolean fresh, int left, int right) {
        return ready && fresh && validBattery(left) && validBattery(right);
    }

    /** Format strictly as requested: LEFT% | RIGHT%. The case is excluded. */
    public static String batteryText(boolean ready, boolean fresh, int left, int right) {
        if (!ready) return "Unavailable";
        if (!batteryAvailable(ready, fresh, left, right)) return "Unknown";
        return left + "% | " + right + "%";
    }
}
