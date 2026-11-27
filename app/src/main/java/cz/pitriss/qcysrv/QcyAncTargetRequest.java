package cz.pitriss.qcysrv;

import java.util.Arrays;
import java.util.Locale;

/** Immutable, strictly MAC-bound ANC command; no Android dependencies. */
public final class QcyAncTargetRequest {
    public final String mac;
    public final String mode;
    public final String scene;
    public final int strength;
    public final byte[] payload;

    public QcyAncTargetRequest(String targetMac, String requestedMode, String requestedScene,
                               int requestedStrength) {
        mac = normalizeMac(targetMac);
        if (mac == null) throw new IllegalArgumentException("target_mac must be a full Bluetooth MAC");
        byte[] encoded = QcyProtocol.anc(requestedMode, requestedScene, requestedStrength);
        payload = Arrays.copyOf(encoded, encoded.length);
        switch (QcyProtocol.u(encoded[0])) {
            case 1:
                mode = "anc";
                switch (QcyProtocol.u(encoded[1])) {
                    case 1: scene = "noisy"; break;
                    case 2: scene = "commuting"; break;
                    case 3: scene = "indoor"; break;
                    case 4: scene = "anti_wind"; break;
                    case 5: scene = "adaptive"; break;
                    default: throw new IllegalArgumentException("unsupported ANC scene");
                }
                break;
            case 2: mode = "off"; scene = "none"; break;
            case 3: mode = "transparency"; scene = "none"; break;
            default: throw new IllegalArgumentException("unsupported ANC mode");
        }
        strength = QcyProtocol.u(encoded[2]);
    }

    public static String normalizeMac(String raw) {
        if (raw == null) return null;
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}") ? normalized : null;
    }

    public boolean isFor(String currentMac) {
        return mac.equals(normalizeMac(currentMac));
    }

    /** A30 may append response data; only the three measured ANC bytes are compared. */
    public boolean matchesReadback(byte[] value) {
        return value != null && value.length >= 3 && value[0] == payload[0]
                && value[1] == payload[1] && value[2] == payload[2];
    }
}
