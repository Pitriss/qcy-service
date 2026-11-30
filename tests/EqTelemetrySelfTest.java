import cz.pitriss.qcysrv.QcyEqTelemetry;
import cz.pitriss.qcysrv.QcyProtocol;
import java.util.ArrayList;
import java.util.List;

public final class EqTelemetrySelfTest {
    private static int checks;
    private static void ok(boolean actual, String message) {
        ++checks;
        if (!actual) throw new AssertionError(message);
    }

    private static QcyProtocol.EqState state(int count, int preset, int specialBand) {
        List<QcyProtocol.EqFilter> filters = new ArrayList<>();
        for (int i = 0; i < count; ++i)
            filters.add(new QcyProtocol.EqFilter(80 + 120 * i, -100 + i * 50,
                    75 + i, i + 1 == specialBand ? 3 : 2));
        byte[] raw = QcyProtocol.encodeEq(preset, -1500, filters);
        ok(raw.length == 3 + count * 7, "EQ wire length");
        QcyProtocol.EqState decoded = QcyProtocol.decodeEq(raw);
        ok(decoded != null, "EQ layout decodes");
        return decoded;
    }

    public static void main(String[] args) {
        ok(QcyEqTelemetry.bands(null, true) == null, "unavailable is null, not empty");
        QcyProtocol.EqState seven = state(7, 1, 7);
        List<QcyEqTelemetry.Band> sevenBands = QcyEqTelemetry.bands(seven, true);
        ok(sevenBands.size() == 7, "seven-band UI size");
        ok(!sevenBands.get(0).editable, "seven-band filter editing stays disabled");
        ok(QcyEqTelemetry.masterEditable(seven, true), "verified seven-filter master allowed");
        ok(!QcyEqTelemetry.masterEditable(seven, false), "no guard, no master edit");
        QcyProtocol.EqState twelve = state(12, 1, 7);
        List<QcyEqTelemetry.Band> twelveBands = QcyEqTelemetry.bands(twelve, true);
        ok(twelveBands.size() == 12, "twelve-band UI size");
        ok(twelveBands.get(0).editable, "verified regular filter editable");
        ok(!twelveBands.get(6).editable, "unknown filter type is not editable");
        ok(twelveBands.get(0).frequencyHz == 80, "frequency exact");
        ok(twelveBands.get(0).gainCentiDb == -100 && twelveBands.get(0).gainDb() == -1.0,
                "signed gain in centi-dB and dB");
        ok(twelveBands.get(0).qHundredths == 75 && twelveBands.get(0).q() == 0.75,
                "Q exact and decimal");
        ok(!QcyEqTelemetry.masterEditable(twelve, true), "twelve-filter master not enabled");
        ok(!QcyEqTelemetry.bands(twelve, false).get(0).editable, "no guard, no filter edit");
        QcyProtocol.EqState custom = QcyProtocol.decodeEq(QcyProtocol.fromHex(
                "81B4F61400B4FB5000021F00A8FD4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005"));
        ok(custom != null && custom.presetIndex == 0x81, "measured custom EQ recognized");
        List<QcyEqTelemetry.Band> customBands = QcyEqTelemetry.bands(custom, true);
        ok(customBands.size() == 8, "custom EQ exposes all eight filters to GUI");
        ok(customBands.get(1).type == 0xFF && customBands.get(7).type == 5,
                "unknown custom EQ filter types visible verbatim");
        for (QcyEqTelemetry.Band band : customBands)
            ok(!band.editable, "custom EQ must remain read-only");
        ok(!QcyEqTelemetry.masterEditable(custom, true), "custom master stays read-only");
        QcyProtocol.EqState otherPreset = state(12, 4, -1);
        ok(!QcyEqTelemetry.bands(otherPreset, true).get(0).editable,
                "non-Default preset is not editable");
        ok(QcyEqTelemetry.observedSwitchMatches("AA:BB", "aa:bb", true, true, 110L, 100L),
                "late matching read is observable");
        ok(Boolean.FALSE.equals(QcyEqTelemetry.observedSwitchMatches(
                "AA:BB", "AA:BB", true, false, 110L, 100L)), "late mismatched read");
        ok(QcyEqTelemetry.observedSwitchMatches("AA:BB", "CC:DD", true, true, 110L, 100L) == null,
                "different pair cannot satisfy request");
        ok(QcyEqTelemetry.observedSwitchMatches("AA:BB", "AA:BB", true, true, 90L, 100L) == null,
                "old read cannot satisfy request");
        ok(QcyEqTelemetry.observedSwitchMatches("AA:BB", "AA:BB", true, null, 110L, 100L) == null,
                "unknown raw switch is not success");
        ok(QcyEqTelemetry.observedSwitchMatches("AA:BB", "AA:BB", true, true, null, 100L) == null,
                "no read time is not success");
        ok(QcyEqTelemetry.observedSwitchMatches(null, "AA:BB", true, true, 110L, 100L) == null,
                "unidentified source not trusted");
        System.out.println("EQ TELEMETRY SELFTEST OK (" + checks + " checks)");
    }
}
