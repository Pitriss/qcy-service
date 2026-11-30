package cz.pitriss.qcysrv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONObject;

/** Public Intent actions, cached status and status-change broadcast. */
public final class QcyApi {
    public static final String TAG = "QcySrv";
    public static final String PREFIX = "cz.pitriss.qcysrv.";
    public static final String START = PREFIX + "START";
    public static final String STOP = PREFIX + "STOP";
    public static final String GET_STATUS = PREFIX + "GET_STATUS";
    public static final String GET_ANC_TEXT = PREFIX + "GET_ANC_TEXT";
    public static final String ANC_TEXT_RESULT = PREFIX + "ANC_TEXT_RESULT";
    public static final String GET_EQ = PREFIX + "GET_EQ";
    public static final String GET_EQ_CAPACITY = PREFIX + "GET_EQ_CAPACITY";
    public static final String GET_EQ_LEFT = PREFIX + "GET_EQ_LEFT";
    public static final String GET_EQ_RIGHT = PREFIX + "GET_EQ_RIGHT";
    public static final String EQ_COPY_PREPARE = PREFIX + "EQ_COPY_PREPARE";
    public static final String EQ_COPY_APPLY = PREFIX + "EQ_COPY_APPLY";
    public static final String EQ_COPY_RESTORE = PREFIX + "EQ_COPY_RESTORE";
    public static final String EQ_87TO59_PREPARE = PREFIX + "EQ_87TO59_PREPARE";
    public static final String EQ_87TO59_APPLY = PREFIX + "EQ_87TO59_APPLY";
    public static final String GET_DEVICE_INFO = PREFIX + "GET_DEVICE_INFO";
    public static final String SET_EQ = PREFIX + "SET_EQ";
    public static final String MATCH_EQ_FIRST = PREFIX + "MATCH_EQ_FIRST";
    public static final String PROBE_EQ = PREFIX + "PROBE_EQ";
    public static final String RESTORE_EQ_BACKUP = PREFIX + "RESTORE_EQ_BACKUP";
    public static final String REFRESH = PREFIX + "REFRESH";
    public static final String SET_ANC = PREFIX + "SET_ANC";
    public static final String SET_ANC_FOR_DEVICE = PREFIX + "SET_ANC_FOR_DEVICE";
    public static final String SET_SWITCH = PREFIX + "SET_SWITCH";
    /** One-shot, read-before-write disable of dynamic EQ and adaptive ANC. */
    public static final String AI_OFF = PREFIX + "AI_OFF";
    public static final String STATUS_CHANGED = PREFIX + "STATUS_CHANGED";
    public static final String ERROR = PREFIX + "ERROR";
    private static final String FILE = "state";
    private static final String KEY = "json";

    private QcyApi() {}

    public static String cached(Context c) {
        SharedPreferences p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return p.getString(KEY, "{\"connected\":false,\"status\":\"not_started\"}");
    }

    /** The stable classic MAC of the last paired A30 found in its advertisement.
     * Null until a real bonded identity is available.
     */
    public static String deviceMac(JSONObject status) {
        return QcyDeviceIdentity.normalize(status.optString("device_mac", null));
    }

    /** Stored status only; requires an ANC reply from the current BLE connection. */
    public static String ancText(JSONObject status) {
        return QcyAncText.format(status.optBoolean("connected", false),
                status.optLong("anc_read_ms", 0) > 0,
                status.optString("anc_mode", "unknown"),
                status.optString("anc_scene", "unknown"),
                status.optInt("anc_strength", -1));
    }

    /** LDAC state verified by the current connection's switch readback. */
    public static boolean ldacAvailable(JSONObject status) {
        if (!status.optBoolean("connected", false)
                || !"ready".equals(status.optString("connection_phase", ""))) return false;
        JSONObject readTimes = status.optJSONObject("switch_read_ms");
        return readTimes != null && readTimes.optLong("ldac", 0) > 0
                && status.opt("ldac") instanceof Boolean;
    }

    public static String ldacText(JSONObject status) {
        if (!status.optBoolean("connected", false)
                || !"ready".equals(status.optString("connection_phase", ""))) return "Unavailable";
        if (!ldacAvailable(status)) return "Unknown";
        return status.optBoolean("ldac") ? "On" : "Off";
    }

    private static boolean ready(JSONObject status) {
        return status.optBoolean("connected", false)
                && "ready".equals(status.optString("connection_phase", ""));
    }

    private static Integer eqIndex(JSONObject status) {
        Object raw = status.opt("eq_preset_index");
        if (!(raw instanceof Number)) return null;
        Number number = (Number) raw;
        int index = number.intValue();
        return number.doubleValue() == (double) index ? index : null;
    }

    public static boolean eqAvailable(JSONObject status) {
        return QcyHumanStatus.eqAvailable(ready(status), eqIndex(status));
    }

    public static String eqText(JSONObject status) {
        return QcyHumanStatus.eqText(ready(status), eqIndex(status));
    }

    public static boolean batteryAvailable(JSONObject status) {
        return QcyHumanStatus.batteryAvailable(ready(status),
                status.optLong("battery_read_ms", 0) > 0,
                status.optInt("battery_left", -1), status.optInt("battery_right", -1));
    }

    public static String batteryText(JSONObject status) {
        return QcyHumanStatus.batteryText(ready(status),
                status.optLong("battery_read_ms", 0) > 0,
                status.optInt("battery_left", -1), status.optInt("battery_right", -1));
    }

    public static void publish(Context c, JSONObject status) {
        String readable = ancText(status);
        String readableLdac = ldacText(status);
        String readableEq = eqText(status);
        String readableBattery = batteryText(status);
        try {
            status.put("anc_text", readable);
            status.put("ldac_text", readableLdac);
            status.put("eq_text", readableEq);
            status.put("battery_text", readableBattery);
        }
        catch (org.json.JSONException ignored) {}
        String json = status.toString();
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, json).apply();
        Intent intent = new Intent(STATUS_CHANGED);
        intent.putExtra("json", json);
        intent.putExtra("connected", status.optBoolean("connected", false));
        String deviceMac = deviceMac(status);
        if (deviceMac != null) intent.putExtra("device_mac", deviceMac);
        intent.putExtra("anc_mode", status.optString("anc_mode", "unknown"));
        intent.putExtra("anc_scene", status.optString("anc_scene", "unknown"));
        intent.putExtra("anc_strength", status.optInt("anc_strength", -1));
        intent.putExtra("anc_text", readable);
        intent.putExtra("anc_target_state", status.optString("anc_target_state", "idle"));
        if (status.opt("anc_target_verified") instanceof Boolean)
            intent.putExtra("anc_target_verified", status.optBoolean("anc_target_verified"));
        String ancTargetMac = QcyAncTargetRequest.normalizeMac(status.optString("anc_target_mac", null));
        if (ancTargetMac != null) intent.putExtra("anc_target_mac", ancTargetMac);
        intent.putExtra("ldac_text", readableLdac);
        intent.putExtra("ldac_available", ldacAvailable(status));
        intent.putExtra("eq_text", readableEq);
        intent.putExtra("eq_available", eqAvailable(status));
        intent.putExtra("battery_text", readableBattery);
        intent.putExtra("battery_available", batteryAvailable(status));
        intent.putExtra("battery_left", status.optInt("battery_left", -1));
        intent.putExtra("battery_right", status.optInt("battery_right", -1));
        intent.putExtra("battery_case", status.optInt("battery_case", -1));
        c.sendBroadcast(intent);
        Log.i(TAG, "STATUS " + json);
    }

    public static void error(Context c, String message) {
        Log.e(TAG, message);
        Intent i = new Intent(ERROR).putExtra("message", message);
        c.sendBroadcast(i);
    }
}
