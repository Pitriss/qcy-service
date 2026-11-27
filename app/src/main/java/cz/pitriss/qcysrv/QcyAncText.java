package cz.pitriss.qcysrv;

/** Human-readable labels for A30 ANC state, without Bluetooth operations. */
public final class QcyAncText {
    private QcyAncText() {}

    /**
     * The A30 reports ANC strength 0..2 and transparency 0..6. The English
     * low/med/high labels are presentation groups, not firmware enum names.
     * Return an explicit unknown/unavailable result rather than stale state.
     */
    public static String format(boolean connected, boolean fresh,
            String mode, String scene, int strength) {
        if (!connected) return "Unavailable";
        if (!fresh || mode == null) return "Unknown";
        switch (mode) {
            case "off":
                return "Off";
            case "transparency":
                if (strength < 0 || strength > 6) return "Unknown";
                return "Transp " + (strength <= 1 ? "low" : strength <= 4 ? "med" : "high")
                        + " (" + strength + "/6)";
            case "anc":
                if (scene == null) return "Unknown";
                switch (scene) {
                    case "adaptive": return "Adaptive";
                    case "anti_wind": return "Anti-wind";
                    case "noisy":
                    case "commuting":
                    case "indoor":
                        if (strength < 0 || strength > 2) return "Unknown";
                        String title = Character.toUpperCase(scene.charAt(0)) + scene.substring(1);
                        return title + " " + (strength == 0 ? "low" : strength == 1 ? "med" : "high");
                    default: return "Unknown";
                }
            default:
                return "Unknown";
        }
    }
}
