package cz.pitriss.qcysrv;

import android.content.Context;
import android.content.Intent;
import java.io.IOException;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Explicit broadcast API. Results never enter the BLE command dispatcher. */
final class QcyEqCatalogIntents {
    static final String ACTION = QcyApi.PREFIX + "EQ_CATALOG";
    static final String RESULT = QcyApi.PREFIX + "EQ_CATALOG_RESULT";

    private QcyEqCatalogIntents() {}

    static JSONObject command(Context context, Intent intent) {
        String operation = null;
        String mac = null;
        try {
            operation = extra(intent, "operation");
            mac = QcyEqCatalog.mac(extra(intent, "device_mac"));
            String target = extra(intent, "target_master_centi_db");
            Integer targetMaster = null;
            if (target != null) {
                if (!target.matches("-?[0-9]{1,5}")) throw new IllegalArgumentException("invalid_master_target");
                targetMaster = Integer.valueOf(target);
                if (targetMaster < Short.MIN_VALUE || targetMaster > Short.MAX_VALUE)
                    throw new IllegalArgumentException("invalid_master_target");
            }
            var result = catalog(context).execute(operation, mac, extra(intent, "id"),
                    extra(intent, "name"), extra(intent, "revision"), extra(intent, "sha256"),
                    extra(intent, "origin"), extra(intent, "archive"), targetMaster,
                    (address, name, sha) -> {
                        Active active = active(address);
                        return QcyEqCatalog.capture(address, name, sha, true, active.source,
                                active.observedAt, active.hex, active.sha);
                    });
            if ("preview".equals(operation)) {
                try {
                    Active active = active(mac);
                    var eq = QcyProtocol.decodeEq(QcyProtocol.fromHex(active.hex));
                    result.put("active_baseline", Map.of(
                            "source", active.source.metadata(),
                            "sha256", active.sha,
                            "payload_bytes", active.hex.length() / 2,
                            "preset_index", eq.presetIndex,
                            "protected_preset", eq.presetIndex == 0x82));
                    result.put("baseline_state", "recent_read");
                } catch (IllegalArgumentException unavailable) {
                    result.put("baseline_state", reason(unavailable));
                }
            }
            return new JSONObject(result);
        } catch (IllegalArgumentException invalid) {
            return error(operation, mac, reason(invalid));
        } catch (IOException storage) {
            return error(operation, mac, "storage_error");
        }
    }

    /** GET_STATUS opt-in. Existing clients never receive the catalog by default. */
    static JSONObject status(Context context, Intent intent) {
        String mac = null;
        try {
            mac = QcyEqCatalog.mac(extra(intent, "catalog_mac"));
            return new JSONObject(catalog(context).execute("list", mac, null, null, null,
                    null, null, null, null, null));
        } catch (IllegalArgumentException invalid) {
            return error("list", mac, reason(invalid));
        } catch (IOException storage) {
            return error("list", mac, "storage_error");
        }
    }

    private static String reason(IllegalArgumentException invalid) {
        if (invalid instanceof NumberFormatException) return "invalid_numeric_value";
        return invalid.getMessage();
    }

    private static JSONObject error(String operation, String mac, String reason) {
        JSONObject json = new JSONObject(Map.of("version", QcyEqCatalog.VERSION, "status", "error",
                "error", reason, "hardware_write", "not_supported"));
        try {
            json.put("operation", operation);
            json.put("device_mac", mac);
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        return json;
    }

    private static QcyEqCatalog catalog(Context context) {
        return new QcyEqCatalog(context.getFilesDir().toPath());
    }

    private static String extra(Intent intent, String key) {
        if (!intent.hasExtra(key)) return null;
        String value = intent.getStringExtra(key);
        if (value == null) throw new IllegalArgumentException("invalid_extra_type");
        return value;
    }

    private record Active(QcyEqCatalog.Snapshot source, long observedAt, String hex, String sha) {}

    /** QcyGatt publishes on the main looper and clears the read state on disconnect. */
    private static Active active(String mac) {
        try {
            JSONObject state = QcyService.catalogLiveStatus();
            if (state == null || !state.optBoolean("connected", false)
                    || !"ready".equals(state.optString("connection_phase"))
                    || !"ready".equals(state.optString("eq_read_state"))
                    || !"ready".equals(state.optString("firmware_info_state"))
                    || !"0x8076".equals(state.optString("vendor_id")))
                throw new IllegalArgumentException("active_read_unavailable");
            var source = new QcyEqCatalog.Snapshot(QcyApi.deviceMac(state),
                    state.getString("firmware_version"), state.getString("firmware_vid"),
                    state.getString("firmware_pid"), state.getInt("ble_mtu"), state.getLong("eq_read_ms"));
            String hex = state.getString("eq_raw_hex");
            String sha = state.getString("eq_snapshot_sha256");
            long now = System.currentTimeMillis();
            if (!source.mac().equals(mac)) throw new IllegalArgumentException("wrong_device");
            if (source.readMs() > now || now - source.readMs() > QcyEqCatalog.MAX_READ_AGE_MS)
                throw new IllegalArgumentException("stale_active_read");
            if (!hex.matches("(?i)[0-9a-f]{104}|[0-9a-f]{118}|[0-9a-f]{174}")
                    || !QcyProtocol.sha256Hex(QcyProtocol.fromHex(hex)).equals(sha))
                throw new IllegalArgumentException("invalid_active_payload");
            return new Active(source, now, hex, sha);
        } catch (JSONException invalidState) {
            throw new IllegalArgumentException("active_read_unavailable");
        }
    }
}
