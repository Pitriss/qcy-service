package cz.pitriss.qcysrv;

import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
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

    private static final byte[] MM_V2 = QcyProtocol.fromHex(
            "8224FA1400B4FB4100021F000CFE4600FFA00024FA50000290010CFE5A0002EE02D4FE640002540BE204500002401F2C012C010210275802960005");
    private static final byte[] MM_V3 = MM_V2.clone();
    static { MM_V3[54] = (byte) 0xBC; }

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
        var service = new QcyService();
        set(QcyService.class, null, "active", service);
        check("active_read_unavailable".equals(receive(receiver, context, request("save-as").putExtra("name", "Cached")
                .putExtra("sha256", SHA)).getString("error")), "fresh persisted status cannot substitute current service");
        set(QcyService.class, service, "liveStatus", state);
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
        check(context.serviceCalls == 0, "no public service start or stop");
        set(QcyService.class, null, "active", null);
    }

    private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static <T> T get(QcyGatt instance, String name, Class<T> type) throws Exception {
        var field = QcyGatt.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(instance));
    }

    private record Selection(String id, String revision, String sha, String name) {
        static Selection from(Map<?, ?> row) {
            return new Selection(text(row, "id"), text(row, "revision"), text(row, "sha256"), text(row, "name"));
        }

        Intent intent(String mac, String confirmation) {
            return new Intent(EqTuneReceiver.CATALOG_ACTIVATE).putExtra("target_mac", mac)
                    .putExtra("profile_id", id).putExtra("profile_revision", revision)
                    .putExtra("profile_sha256", sha).putExtra("confirmation", confirmation);
        }
    }

    private static final class Ble {
        private final QcyService service = new QcyService();
        private final QcyGatt connection;
        private final BluetoothGatt radio = new BluetoothGatt();
        private final BluetoothGattCallback callback;
        private final Handler clock;
        private final EqTuneReceiver receiver = new EqTuneReceiver();
        private final QcyEqCatalog catalog;
        private final BluetoothGattCharacteristic notify = new BluetoothGattCharacteristic() {
            @Override public UUID getUuid() { return UUID.fromString("00000002-0000-1000-8000-00805f9b34fb"); }
        };

        Ble(Path directory, String mac) throws Exception {
            service.setFilesDir(Files.createDirectory(directory).toFile());
            catalog = new QcyEqCatalog(directory);
            connection = new QcyGatt(service, status -> {});
            clock = get(connection, "handler", Handler.class);
            callback = get(connection, "callback", BluetoothGattCallback.class);
            set(QcyService.class, null, "active", service);
            set(QcyService.class, service, "connection", connection);
            set(QcyGatt.class, connection, "gatt", radio);
            set(QcyGatt.class, connection, "writeCharacteristic", new BluetoothGattCharacteristic());
            set(QcyGatt.class, connection, "ready", true);
            set(QcyGatt.class, connection, "connected", true);
            set(QcyGatt.class, connection, "pairedClassicAddress", mac);
            set(QcyGatt.class, connection, "vendorId", 0x8076);
            set(QcyGatt.class, connection, "negotiatedMtu", 247);
            set(QcyGatt.class, connection, "lastDeviceInfo", new QcyProtocol.DeviceInfo(0x2007, 0x1C52, 0x8076, null, 2));
        }

        Selection save(String mac, String name, byte[] raw) throws Exception {
            return save(mac, name, raw, snapshot(mac, 100));
        }

        Selection save(String mac, String name, byte[] raw, QcyEqCatalog.Snapshot source) throws Exception {
            String sha = QcyProtocol.sha256Hex(raw);
            return Selection.from(profile(catalog.execute("save-as", mac, null, name, null, null, null,
                    null, null, (m, n, h) -> QcyEqCatalog.capture(m, n, sha, true, source, 100,
                            QcyProtocol.hex(raw), sha))));
        }

        JSONObject call(Intent intent) throws Exception {
            receiver.onReceive(service, intent);
            return new JSONObject(receiver.resultData);
        }

        JSONObject transaction() throws Exception {
            return call(new Intent(EqTuneReceiver.CATALOG_ACTIVATION_STATUS)).optJSONObject("transaction");
        }

        void reject(Intent intent, String error) throws Exception {
            JSONObject result = call(intent);
            check(!result.optBoolean("request_accepted") && result.getString("request_error").contains(error),
                    "request rejected: " + error + " got " + result.opt("request_error"));
        }

        void activate(String mac, Selection profile) throws Exception {
            JSONObject accepted = call(profile.intent(mac, QcyEqCatalog.CONFIRM_ACTIVATE));
            check(accepted.optBoolean("request_accepted") && accepted.optBoolean("busy"), "activation admitted");
            JSONObject tx = accepted.optJSONObject("transaction");
            check("checking_catalog".equals(tx.getString("state")) && !tx.optBoolean("verified")
                    && profile.id.equals(tx.getString("profile_id")) && profile.name.equals(tx.getString("profile_name"))
                    && profile.revision.equals(tx.getString("profile_revision")) && mac.equals(tx.getString("target_mac"))
                    && profile.sha.equals(tx.getString("candidate_sha256")), "selected plan and pending status");
            clock.advance(100);
            check(Arrays.equals(last(), QcyProtocol.request(QcyProtocol.ITEM_EQ, true, serial())), "fresh GET sent");
        }

        int serial() { return QcyProtocol.u(last()[7]); }
        byte[] last() { return radio.sent.get(radio.sent.size() - 1); }
        long writes() { return radio.sent.stream().filter(p -> QcyProtocol.u(p[8]) == QcyProtocol.ITEM_EQ).count(); }

        void reply(int rcspStatus, byte[] eq) {
            byte[] data = new byte[eq == null ? 1 : 3 + eq.length];
            data[0] = (byte) serial();
            if (eq != null) {
                data[1] = QcyProtocol.ITEM_EQ;
                data[2] = (byte) eq.length;
                System.arraycopy(eq, 0, data, 3, eq.length);
            }
            byte[] frame = QcyProtocol.rcsp(QcyProtocol.RCSP_CUSTOM, rcspStatus, data);
            frame[3] = 0;
            callback.onCharacteristicChanged(radio, notify, frame);
            clock.advance(0);
        }

        void state(String expected) throws Exception {
            check(expected.equals(transaction().getString("state")),
                    "expected " + expected + ", got " + transaction().getString("state"));
        }

        void verifyWrite(byte[] written, Integer ack, byte[] readback) {
            clock.advance(100);
            check(Arrays.equals(last(), QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(written), true, serial())),
                    "exact full candidate or rollback sent");
            if (ack != null) reply(ack, null);
            clock.advance(1600);
            check(Arrays.equals(last(), QcyProtocol.request(QcyProtocol.ITEM_EQ, true, serial())), "verification GET sent");
            reply(0, readback);
        }

        void applier(String mac, Selection selection, byte[] baseline, byte[] desired) throws Exception {
            activate(mac, selection);
            reply(0, baseline);
            state("copy_queued");
            verifyWrite(desired, 0, desired);
            state("applied");
            JSONObject tx = transaction();
            check(tx.optBoolean("applied") && tx.optBoolean("verified") && tx.optBoolean("gatt_accepted")
                    && tx.getInt("ack") == 0 && selection.sha.equals(tx.getString("readback_sha256"))
                    && QcyProtocol.sha256Hex(baseline).equals(tx.getString("baseline_sha256"))
                    && tx.getInt("slot") == QcyProtocol.u(baseline[0]), "status proves exact write");
        }
    }

    private static void activationTests(Path root) throws Exception {
        Ble ble = new Ble(root.resolve("activation"), MAC);
        Selection v2 = ble.save(MAC, "mm-v2", MM_V2);
        Selection v3 = ble.save(MAC, "mm-v3", MM_V3);
        check(v2.sha.equals("dfcf01d335d75668a9bfb6ed2793294a2a1680bc4aca5dbb8b08dd68248277a4")
                && v3.sha.equals("685a3dc7d89df6a210ec107224017085ae72a6c93d66c44ac40748c7a26e7dc1"), "fixture digests");
        ble.reject(v3.intent(MAC, "WRONG"), "confirmation");
        ble.reject(v3.intent(OTHER, QcyEqCatalog.CONFIRM_ACTIVATE), "bonded MAC");
        ble.reject(new Selection(UUID.randomUUID().toString(), v3.revision, v3.sha, v3.name)
                .intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE), "profile_not_found");
        ble.reject(new Selection(v3.id, v2.revision, v3.sha, v3.name)
                .intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE), "revision_changed");
        ble.reject(new Selection(v3.id, v3.revision, v2.sha, v3.name)
                .intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE), "sha_mismatch");

        set(QcyGatt.class, ble.connection, "negotiatedMtu", 246);
        ble.reject(v3.intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE), "ready bonded Jieli A30");
        set(QcyGatt.class, ble.connection, "negotiatedMtu", 247);
        var publicReceiver = new CommandReceiver();
        var publicActivate = v3.intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE);
        publicReceiver.onReceive(ble.service, publicActivate);
        ble.service.onStartCommand(publicActivate, 0, 0);
        check("unknown_operation".equals(receive(publicReceiver, ble.service,
                request("activate").putExtra("id", v3.id)).getString("error")), "public activate rejected");
        check(ble.radio.sent.isEmpty() && !ble.connection.copyTransferActive(), "public routes cannot admit BLE writes");

        check(ble.connection.runEqEdit(EqTuneReceiver.EDIT_PLAN, MAC, v2.sha, null, "8:gain:700", null) == null,
                "editor can prepare before activation");
        ble.clock.advance(100);
        ble.reply(0, MM_V2);
        check(ble.connection.eqEditStatus().optBoolean("apply_enabled"), "editor plan ready");
        ble.applier(MAC, v3, MM_V2, MM_V3);
        JSONObject editor = ble.connection.eqEditStatus();
        check(!editor.optBoolean("apply_enabled")
                && "plan_invalidated".equals(editor.optJSONObject("transaction").getString("state")),
                "catalog supersedes the pending editor plan");
        ble.applier(MAC, v2, MM_V3, MM_V2);
        ble.activate(MAC, v2);
        ble.reject(v2.intent(MAC, QcyEqCatalog.CONFIRM_ACTIVATE), "another BLE operation");
        check(ble.connection.runEqEdit(EqTuneReceiver.EDIT_PLAN, MAC, v2.sha, null, "8:gain:700", null) != null,
                "catalog excludes editor");
        ble.service.onStartCommand(new Intent(QcyApi.SET_ANC).putExtra("mode", "off"), 0, 0);
        ble.reply(0, MM_V2);
        ble.state("already_active");
        check(ble.transaction().optBoolean("verified") && !ble.transaction().optBoolean("gatt_accepted"),
                "no-op verified by fresh read");
        ble.clock.advance(7000);
        check(ble.writes() == 2, "no-op, busy duplicate and ANC sent no extra write");

        var history = AndroidEqHistory.in(ble.service.getFilesDir());
        check(history.list(MAC).size() == 2 && history.list(MAC).stream().allMatch(row -> row.valid),
                "both immutable baselines retained");

        ble.activate(MAC, v3);
        ble.reply(0, MM_V2);
        ble.reply(0, MM_V3);
        ble.clock.advance(100);
        ble.state("guard_changed");
        check(ble.writes() == 2, "live EQ change between baseline and GATT fenced");

        ble.activate(MAC, v3);
        ble.reply(0, MM_V2);
        Selection renamed = Selection.from(profile(command(ble.catalog, "rename", MAC, v3.id, "Večerní",
                v3.revision, null, null, null)));
        ble.clock.advance(100);
        ble.state("activation_rejected");
        check(ble.writes() == 2 && "revision_changed".equals(ble.transaction().getString("error")),
                "rename between baseline and GATT fenced");

        ble.activate(MAC, renamed);
        command(ble.catalog, "delete", MAC, renamed.id, null, renamed.revision, renamed.sha, "live_read", null);
        ble.reply(0, MM_V2);
        ble.clock.advance(100);
        ble.state("activation_rejected");
        check(ble.writes() == 2 && ble.transaction().getString("error").startsWith("profile_not_found"),
                "deletion during fresh GET fenced");

        ble.activate(MAC, v2);
        ble.clock.advance(7000);
        ble.state("baseline_timeout");
        ble.reply(0, MM_V3);
        ble.clock.advance(7000);
        ble.state("baseline_timeout");
        check(ble.writes() == 2, "late baseline after timeout cannot write");
    }

    private static void compatibilityAndRecovery(Path root) throws Exception {
        Ble ble = new Ble(root.resolve("recovery"), OTHER);
        byte[] baseline = MM_V2.clone();
        baseline[0] = (byte) 0x86;
        var identity = new QcyEqEdit.Identity(OTHER, 0x2007, 0x1C52, 0x8076, 247, true);
        byte[] desired = QcyEqEdit.plan(identity, QcyProtocol.sha256Hex(baseline), baseline,
                "0:master:-1200 1:gain:-800 8:gain:710").candidate();
        Selection live = ble.save(OTHER, "Vlastní", desired);
        String archive = (String) command(ble.catalog, "export", OTHER,
                live.id, null, null, null, null, null).get("archive");
        // Use the archive checks with a different payload and an untrusted source MTU.
        byte[] mismatched = desired.clone();
        mismatched[0] = (byte) 0x87;
        String badSource = rewrite(rewrite(rewrite(archive, 4, QcyProtocol.hex(mismatched).toLowerCase(java.util.Locale.ROOT)),
                5, QcyProtocol.sha256Hex(mismatched)), 9, "248");
        command(ble.catalog, "delete", OTHER, live.id, null, live.revision, live.sha, "live_read", null);
        Selection bad = Selection.from(profile(command(ble.catalog, "import", OTHER, null, null,
                null, null, null, badSource)));
        ble.reject(bad.intent(OTHER, QcyEqCatalog.CONFIRM_ACTIVATE), "source_identity_mismatch");
        command(ble.catalog, "delete", OTHER, bad.id, null, bad.revision, bad.sha, "imported", null);
        Selection selected = Selection.from(profile(command(ble.catalog, "import", OTHER,
                null, null, null, null, null, archive)));

        ble.activate(OTHER, selected);
        ble.reply(0, MM_V2);
        ble.state("activation_rejected");
        byte[] badType = baseline.clone();
        badType[9] = 5;
        ble.activate(OTHER, selected);
        ble.reply(0, badType);
        ble.state("activation_rejected");
        byte[] opaque = baseline.clone();
        opaque[10]++;
        ble.activate(OTHER, selected);
        ble.reply(0, opaque);
        ble.state("activation_rejected");
        ble.activate(OTHER, selected);
        ble.reply(0, Arrays.copyOf(baseline, 52));
        ble.state("unexpected_readback");
        byte[] outOfRange = desired.clone();
        outOfRange[1] = 1;
        outOfRange[2] = 0;
        Selection unsafe = ble.save(OTHER, "Mimo rozsah", outOfRange);
        ble.reject(unsafe.intent(OTHER, QcyEqCatalog.CONFIRM_ACTIVATE), "preamp");
        for (int length : new int[]{52, 87}) {
            Selection layout = ble.save(OTHER, "Layout " + length, Arrays.copyOf(baseline, length));
            ble.reject(layout.intent(OTHER, QcyEqCatalog.CONFIRM_ACTIVATE), "59-byte");
        }
        check(ble.writes() == 0, "slot, layout, type, range and opaque mismatches do not write");

        Path backup = ble.service.getFilesDir().toPath().resolve(identity.filePrefix() + "86."
                + QcyProtocol.sha256Hex(baseline) + ".bin");
        Files.write(backup, desired);
        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.state("backup_rejected");
        check(Arrays.equals(Files.readAllBytes(backup), desired), "invalid backup remains immutable");
        Files.delete(backup);
        AndroidEqHistory.failSync = true;
        try {
            ble.activate(OTHER, selected);
            ble.reply(0, baseline);
            ble.state("backup_io_error");
            ble.clock.advance(7000);
            check(ble.writes() == 0, "backup conflict or sync failure cannot write");
        } finally {
            AndroidEqHistory.failSync = false;
        }

        byte[] partial = baseline.clone();
        partial[54] = desired[54];
        byte[] foreign = partial.clone();
        foreign[10]++;
        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, null, partial);
        ble.state("copy_unverified");
        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, 3, desired);
        ble.state("copy_unverified");
        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, 0, foreign);
        ble.state("copy_unverified");
        check(ble.writes() == 3, "missing ACK, negative ACK and foreign readback do not roll back");

        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, 0, partial);
        ble.state("rollback_queued");
        ble.verifyWrite(baseline, 0, baseline);
        ble.state("rolled_back");
        JSONObject tx = ble.transaction();
        check(!tx.optBoolean("verified") && !tx.optBoolean("applied")
                && tx.optJSONObject("rollback").optBoolean("verified") && ble.writes() == 5,
                "one exact rollback verified separately");

        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, 0, partial);
        ble.verifyWrite(baseline, 0, partial);
        ble.state("rollback_unverified");
        ble.clock.advance(7000);
        check(ble.writes() == 7, "failed rollback is never retried");

        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.verifyWrite(desired, 0, baseline);
        ble.state("not_applied");
        check(ble.writes() == 8, "unchanged readback does not roll back");

        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.clock.advance(100);
        ble.reply(0, null);
        ble.clock.advance(8500);
        ble.state("copy_unverified");
        ble.reply(0, partial);
        ble.clock.advance(8500);
        check(ble.writes() == 9, "late partial after readback timeout cannot roll back");

        ble.activate(OTHER, selected);
        ble.reply(0, baseline);
        ble.callback.onConnectionStateChange(ble.radio, 0, 0);
        ble.clock.advance(8000);
        ble.state("interrupted");
        check(ble.writes() == 9, "disconnect cancels queued write and timers");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        storeTests(root);
        receiverTests(root);
        activationTests(root);
        compatibilityAndRecovery(root);
        System.out.println("EQ catalog store, receivers and guarded GATT activation JVM tests passed");
    }
}
