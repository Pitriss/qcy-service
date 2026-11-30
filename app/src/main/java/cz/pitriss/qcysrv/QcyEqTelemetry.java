package cz.pitriss.qcysrv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Read-only EQ and switch telemetry shared by Android status and JVM tests. */
public final class QcyEqTelemetry {
    private QcyEqTelemetry() {}

    public static final class Band {
        public final int index, frequencyHz, gainCentiDb, qHundredths, type;
        public final boolean editable;

        private Band(int index, QcyProtocol.EqFilter filter, boolean editable) {
            this.index = index;
            this.frequencyHz = filter.frequencyHz;
            this.gainCentiDb = filter.gainCentiDb;
            this.qHundredths = filter.qHundredths;
            this.type = filter.type;
            this.editable = editable;
        }

        public double gainDb() { return gainCentiDb / 100.0; }
        public double q() { return qHundredths / 100.0; }
    }

    /** Null means EQ is not available; never assume a fixed number of filters. */
    public static List<Band> bands(QcyProtocol.EqState state, boolean writeGuardPassed) {
        if (state == null) return null;
        boolean fullEdit = writeGuardPassed && state.presetIndex == 1 && state.filters.size() == 12;
        List<Band> result = new ArrayList<>();
        int index = 1;
        for (QcyProtocol.EqFilter filter : state.filters) {
            result.add(new Band(index++, filter, fullEdit && filter.type == 2));
        }
        return Collections.unmodifiableList(result);
    }

    /** Presently only the measured seven-filter preset-1 layout supports master editing. */
    public static boolean masterEditable(QcyProtocol.EqState state, boolean writeGuardPassed) {
        return writeGuardPassed && state != null && state.presetIndex == 1
                && state.filters.size() == 7;
    }

    /** A later read is an observation, not proof that the preceding write succeeded. */
    public static boolean hasCurrentSwitchObservation(String requestedMac, String connectedMac,
            Boolean currentValue, Long readAtMs, long requestedAtMs) {
        return requestedMac != null && connectedMac != null
                && requestedMac.equalsIgnoreCase(connectedMac)
                && currentValue != null && readAtMs != null && requestedAtMs > 0
                && readAtMs >= requestedAtMs;
    }

    public static Boolean observedSwitchMatches(String requestedMac, String connectedMac,
            Boolean requestedValue, Boolean currentValue, Long readAtMs, long requestedAtMs) {
        if (requestedValue == null || !hasCurrentSwitchObservation(requestedMac,
                connectedMac, currentValue, readAtMs, requestedAtMs)) return null;
        return requestedValue.equals(currentValue);
    }
}
