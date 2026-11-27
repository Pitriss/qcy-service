import cz.pitriss.qcysrv.QcyAncText;

/** Standalone offline test: does not require Android, ADB, or connected A30. */
public final class AncTextSelfTest {
    private static int checks;

    private static void eq(String expected, boolean connected, boolean fresh,
            String mode, String scene, int strength) {
        String actual = QcyAncText.format(connected, fresh, mode, scene, strength);
        if (!expected.equals(actual)) throw new AssertionError("Expected '" + expected
                + "', got '" + actual + "'");
        checks++;
    }

    public static void main(String[] args) {
        for (String scene : new String[]{"noisy", "commuting", "indoor"}) {
            String name = Character.toUpperCase(scene.charAt(0)) + scene.substring(1);
            eq(name + " low", true, true, "anc", scene, 0);
            eq(name + " med", true, true, "anc", scene, 1);
            eq(name + " high", true, true, "anc", scene, 2);
        }
        eq("Adaptive", true, true, "anc", "adaptive", 0);
        eq("Anti-wind", true, true, "anc", "anti_wind", 0);
        eq("Off", true, true, "off", "none", 0);
        for (int level = 0; level <= 6; level++) {
            String group = level <= 1 ? "low" : level <= 4 ? "med" : "high";
            eq("Transp " + group + " (" + level + "/6)",
                    true, true, "transparency", "none", level);
        }
        eq("Unknown", true, false, "anc", "noisy", 2);
        eq("Unavailable", false, false, "anc", "noisy", 2);
        eq("Unavailable", false, true, "anc", "noisy", 2);
        eq("Unknown", true, true, "anc", "noisy", -1);
        eq("Unknown", true, true, "anc", "indoor", 3);
        eq("Unknown", true, true, "anc", "noisy", 255);
        eq("Unknown", true, true, "anc", "unknown_255", 0);
        eq("Unknown", true, true, "transparency", "none", -1);
        eq("Unknown", true, true, "transparency", "none", 7);
        eq("Unknown", true, true, "what", "noisy", 2);
        eq("Unknown", true, true, "anc", null, 1);
        eq("Unknown", true, true, null, "noisy", 2);
        System.out.println("ANC TEXT PASS: " + checks + " cases");
    }
}
