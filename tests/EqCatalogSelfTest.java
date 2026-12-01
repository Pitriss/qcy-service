package cz.pitriss.qcysrv;

import android.content.Context;
import android.content.Intent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class EqCatalogSelfTest {
    private static final String MAC = "C4:33:96:15:0C:E3";
    private static final String OTHER = "C4:33:96:17:CF:B5";
    private static final String HEX = "8224fa" + "64000000640002".repeat(6)
            + "c8009cff6400ff" + "90012c01640005";
    private static final String SHA = QcyProtocol.sha256Hex(QcyProtocol.fromHex(HEX));

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }

    private interface Operation { void run() throws Exception; }

    private static void rejects(String why, Operation attempt) throws Exception {
        try {
            attempt.run();
            throw new AssertionError("expected " + why);
        } catch (IllegalArgumentException | IOException error) {
            check(why.equals(error.getMessage()), "expected " + why + ", got " + error);
        }
    }

    private static Map<String, Object> command(QcyEqCatalog store, String operation, String mac,
                                                String id, String name, String revision, String sha,
                                                String origin, String archive) throws IOException {
        return store.execute(operation, mac, id, name, revision, sha, origin, archive, -1600,
                (address, label, expected) -> QcyEqCatalog.capture(address, label, expected, true,
                        snapshot(address, 100), 200, HEX, SHA));
    }

    private static QcyEqCatalog.Snapshot snapshot(String mac, long readMs) {
        return new QcyEqCatalog.Snapshot(mac, "V_2.0.0.7", "0x1C52", "0x8076", 247, readMs);
    }

    private static Map<?, ?> profile(Map<String, Object> result) {
        return (Map<?, ?>) result.get("profile");
    }

    private static List<?> list(QcyEqCatalog store, String mac) throws IOException {
        return (List<?>) command(store, "list", mac, null, null, null, null, null, null).get("profiles");
    }

    private static String text(Map<?, ?> profile, String key) { return (String) profile.get(key); }

    private static String rewrite(String archive, int field, String value) {
        var decoder = Base64.getUrlDecoder();
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String[] parts = new String(decoder.decode(archive), java.nio.charset.StandardCharsets.UTF_8).split("\t", -1);
        parts[field] = value;
        return encoder.encodeToString(String.join("\t", parts).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void storeTests(Path root) throws Exception {
        Path first = Files.createDirectory(root.resolve("first"));
        QcyEqCatalog store = new QcyEqCatalog(first);
        Map<?, ?> saved = profile(command(store, "save-as", MAC.toLowerCase(java.util.Locale.ROOT),
                null, "  Funkční  profil  ", null, SHA, null, null));
        String id = text(saved, "id");
        String revision = text(saved, "revision");
        check("Funkční profil".equals(saved.get("name")), "normalized name");
        check((int) saved.get("payload_bytes") == 59 && (int) saved.get("preset_index") == 130,
                "layout and payload index");
        check((int) saved.get("master_centi_db") == -1500
                && ((List<?>) saved.get("filter_types")).containsAll(List.of(255, 5)), "opaque types");
        check(((Map<?, ?>) saved.get("normalization")).get("delta_centi_db").equals(-100), "attenuation only");
        var loaded = new QcyEqCatalog(first);
        check(list(loaded, MAC).equals(List.of(saved)) && list(loaded, OTHER).isEmpty(), "durability and MAC scope");
        rejects("profile_not_found", () -> command(loaded, "preview", OTHER, id, null, null, null, null, null));
        Map<?, ?> second = profile(command(loaded, "save-as", OTHER, null, "Funkční profil", null, SHA, null, null));
        check(!id.equals(second.get("id")) && list(loaded, MAC).equals(List.of(saved))
                && list(loaded, OTHER).equals(List.of(second)), "same name and payload on independent pairs");
        rejects("duplicate_name", () -> command(store, "save-as", MAC, null, "ＦＵＮＫČＮÍ PROFIL", null, SHA, null, null));
        rejects("duplicate_payload", () -> command(store, "save-as", MAC, null, "Alias", null, SHA, null, null));
        rejects("active_read_unavailable", () -> QcyEqCatalog.capture(MAC, "A", SHA, false,
                snapshot(MAC, 100), 200, HEX, SHA));
        rejects("wrong_device", () -> QcyEqCatalog.capture(MAC, "A", SHA, true,
                snapshot(OTHER, 100), 200, HEX, SHA));
        rejects("stale_active_read", () -> QcyEqCatalog.capture(MAC, "A", SHA, true,
                snapshot(MAC, 100), 30_101, HEX, SHA));
        rejects("stale_active_read", () -> QcyEqCatalog.capture(MAC, "A", SHA, true,
                snapshot(MAC, 100), 99, HEX, SHA));
        rejects("active_sha_changed", () -> QcyEqCatalog.capture(MAC, "A", "0".repeat(64), true,
                snapshot(MAC, 100), 200, HEX, SHA));

        String archive = (String) command(store, "export", MAC, id, null, null, null, null, null).get("archive");
        QcyEqCatalog restored = new QcyEqCatalog(Files.createDirectory(root.resolve("restored")));
        rejects("wrong_device", () -> command(restored, "import", OTHER, null, null, null, null, null, archive));
        rejects("unsupported_archive_schema", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 0, "qcy-eq-catalog:2")));
        rejects("invalid_provenance_types", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 9, "247.0")));
        rejects("invalid_eq_layout_or_hex", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 4, HEX.substring(2))));
        rejects("invalid_eq_layout_or_hex", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 4, HEX.substring(0, 116) + "gg")));
        rejects("sha_mismatch", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 5, "0".repeat(64))));
        rejects("invalid_archive_encoding", () -> command(restored, "import", MAC, null, null, null, null, null, archive + "="));
        rejects("invalid_vendor_identity", () -> command(restored, "import", MAC, null, null, null, null, null,
                rewrite(archive, 7, "0x0000")));
        check(list(restored, MAC).isEmpty(), "invalid imports leave storage unchanged");
        Map<?, ?> imported = profile(command(restored, "import", MAC, null, null, null, null, null, archive));
        check(id.equals(imported.get("id")) && SHA.equals(imported.get("sha256"))
                && "imported".equals(imported.get("origin")) && !revision.equals(imported.get("revision"))
                && saved.get("source").equals(imported.get("source")), "round trip and provenance");
        check(archive.equals(command(restored, "export", MAC, id, null, null, null, null, null).get("archive")), "canonical export");
        rejects("duplicate_id", () -> command(restored, "import", MAC, null, null, null, null, null, archive));
        rejects("origin_mismatch", () -> command(restored, "delete", MAC, id, null,
                text(imported, "revision"), SHA, null, null));
        rejects("origin_mismatch", () -> command(restored, "delete", MAC, id, null,
                text(imported, "revision"), SHA, "live_read", null));
        rejects("sha_mismatch", () -> command(restored, "delete", MAC, id, null,
                text(imported, "revision"), "0".repeat(64), "imported", null));
        command(restored, "delete", MAC, id, null, text(imported, "revision"), SHA, "imported", null);
        check(list(restored, MAC).isEmpty(), "local delete");

        for (int length : new int[]{52, 87}) {
            String hex = "0124fa" + "00".repeat(length - 3);
            String sha = QcyProtocol.sha256Hex(QcyProtocol.fromHex(hex));
            Map<?, ?> layout = profile(restored.execute("save-as", MAC, null, null, null, null, null,
                    null, -620, (m, n, h) -> QcyEqCatalog.capture(m, "Layout " + length, sha, true,
                            snapshot(MAC, 100), 100, hex, sha)));
            check(layout.get("payload_bytes").equals(length)
                    && ((Map<?, ?>) layout.get("normalization")).get("delta_centi_db").equals(0), "alternate layout");
        }

        CountDownLatch start = new CountDownLatch(1);
        var racing = Executors.newFixedThreadPool(2);
        try {
            var results = new ArrayList<java.util.concurrent.Future<String>>();
            for (String name : List.of("Jméno A", "Jméno B")) {
                results.add(racing.submit(() -> {
                    start.await();
                    try {
                        command(new QcyEqCatalog(first), "rename", MAC, id, name, revision, null, null, null);
                        return "ok";
                    } catch (IllegalArgumentException rejected) {
                        return rejected.getMessage();
                    }
                }));
            }
            start.countDown();
            check(java.util.Set.of(results.get(0).get(), results.get(1).get())
                    .equals(java.util.Set.of("ok", "revision_changed")), "competing renames");
        } finally {
            racing.shutdownNow();
        }
        rejects("revision_changed", () -> command(store, "delete", MAC, id, null, revision, SHA, "live_read", null));
        check(list(store, MAC).size() == 1, "stale delete leaves current profile");

        Path stored = first.resolve("eq-catalog-C43396150CE3.txt");
        Files.writeString(stored, "qcy-eq-catalog:2\n");
        rejects("invalid stored catalog", () -> list(store, MAC));
        rejects("invalid stored catalog", () -> command(store, "save-as", MAC, null, "New", null, SHA, null, null));
        check(Files.readString(stored).equals("qcy-eq-catalog:2\n"), "unknown schema preserved");
        var blocked = store.execute("apply", MAC, id, null, null, null, null, null, null,
                (m, n, h) -> { throw new AssertionError("apply consulted capture"); });
        check("not_supported".equals(blocked.get("status")), "apply stops before even loading storage");
    }

    private static Intent request(String operation) {
        return new Intent(QcyEqCatalogIntents.ACTION).putExtra("operation", operation).putExtra("device_mac", MAC);
    }

    private static JSONObject receive(CommandReceiver receiver, Context context, Intent intent) throws Exception {
        receiver.onReceive(context, intent);
        return new JSONObject(receiver.resultData);
    }

    private static void receiverTests(Path root) throws Exception {
        Context context = new Context(Files.createDirectory(root.resolve("receiver")).toFile());
        CommandReceiver receiver = new CommandReceiver();
        JSONObject stopped = receive(receiver, context, request("save-as").putExtra("name", "Bass").putExtra("sha256", SHA));
        check("active_read_unavailable".equals(stopped.getString("error")), "no stale capture with stopped service");
        check("ok".equals(receive(receiver, context, request("list")).getString("status")), "list while stopped");
        check("invalid_extra_type".equals(receive(receiver, context, request("list")
                .putExtra("target_master_centi_db", 10)).getString("error")), "wrong Intent type");
        check("not_supported".equals(receive(receiver, context, request("apply")).getString("status")), "blocked Intent apply");
        check(QcyEqCatalogIntents.RESULT.equals(context.lastBroadcast.getAction())
                && "not_supported".equals(context.lastBroadcast.getStringExtra("status")), "result broadcast");

        var state = new JSONObject(Map.ofEntries(Map.entry("connected", true), Map.entry("connection_phase", "ready"),
                Map.entry("device_mac", MAC), Map.entry("eq_read_state", "ready"),
                Map.entry("firmware_info_state", "ready"), Map.entry("firmware_version", "V_2.0.0.7"),
                Map.entry("vendor_id", "0x8076"), Map.entry("firmware_vid", "0x1C52"),
                Map.entry("firmware_pid", "0x8076"), Map.entry("ble_mtu", 247),
                Map.entry("eq_read_ms", System.currentTimeMillis()), Map.entry("eq_raw_hex", HEX),
                Map.entry("eq_snapshot_sha256", SHA)));
        context.getSharedPreferences("state", 0).edit().putString("json", state.toString()).apply();
        QcyService.running = true;
        check("active_read_unavailable".equals(receive(receiver, context, request("save-as").putExtra("name", "Cached")
                .putExtra("sha256", SHA)).getString("error")), "fresh persisted status cannot substitute current service");
        QcyService.liveStatus = state;
        check("wrong_device".equals(receive(receiver, context, request("save-as").putExtra("name", "Other")
                .putExtra("sha256", SHA).putExtra("device_mac", OTHER)).getString("error")), "wrong target");
        JSONObject saved = receive(receiver, context, request("save-as").putExtra("name", "Bass").putExtra("sha256", SHA));
        String id = saved.optJSONObject("profile").getString("id");
        check("not_supported".equals(receive(receiver, context, request("apply")
                .putExtra("id", id)).getString("status")), "protected profile never applies while ready");
        var preview = request("preview").putExtra("id", id);
        JSONObject ready = receive(receiver, context, preview);
        check("unverified".equals(ready.getString("status")) && ready.optJSONObject("active_baseline")
                .optBoolean("protected_preset", false), "read-only protected baseline preview");

        state.put("connected", false);
        context.getSharedPreferences("state", 0).edit().putString("json", state.toString()).apply();
        check("active_read_unavailable".equals(receive(receiver, context, preview).getString("baseline_state")),
                "offline preview after disconnect");
        check("active_read_unavailable".equals(receive(receiver, context, request("save-as").putExtra("name", "Other")
                .putExtra("sha256", SHA)).getString("error")), "disconnect blocks save");
        check(receive(receiver, context, new Intent(QcyApi.GET_STATUS)).opt("eq_catalog") == null, "legacy status shape");
        check("ok".equals(receive(receiver, context, new Intent(QcyApi.GET_STATUS)
                .putExtra("catalog_mac", MAC)).optJSONObject("eq_catalog").getString("status")), "opt-in status JSON");
        check(QcyService.dispatches == 0 && context.serviceCalls == 0, "no service/transport dispatch");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        storeTests(root);
        receiverTests(root);
        System.out.println("EQ catalog store and CommandReceiver JVM tests passed");
    }
}
