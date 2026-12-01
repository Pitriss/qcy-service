package cz.pitriss.qcysrv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Receives external explicit broadcasts, including adb shell am broadcast. */
public final class CommandReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        final String action = intent.getAction();
        if (action == null) return;
        if (QcyEqCatalogIntents.ACTION.equals(action)) {
            org.json.JSONObject result = QcyEqCatalogIntents.command(context, intent);
            String json = result.toString();
            if (isOrderedBroadcast()) setResultData(json);
            context.sendBroadcast(new Intent(QcyEqCatalogIntents.RESULT)
                    .putExtra("json", json)
                    .putExtra("operation", result.optString("operation", ""))
                    .putExtra("device_mac", result.optString("device_mac", ""))
                    .putExtra("status", result.optString("status")));
            return;
        }
        if (QcyApi.GET_STATUS.equals(action)) {
            String cached = QcyApi.cached(context);
            if (!QcyService.isRunning()) {
                try {
                    org.json.JSONObject state = new org.json.JSONObject(cached);
                    state.put("connected", false);
                    state.put("connection_phase", "service_not_running");
                    cached = state.toString();
                } catch (org.json.JSONException ignored) {}
            }
            if (intent.hasExtra("catalog_mac")) {
                try {
                    org.json.JSONObject state = new org.json.JSONObject(cached);
                    state.put("eq_catalog", QcyEqCatalogIntents.status(context, intent));
                    cached = state.toString();
                } catch (org.json.JSONException ignored) {}
            }
            if (isOrderedBroadcast()) setResultData(cached);
            // A response broadcast is also available to dynamically registered listeners.
            Intent snapshot = new Intent(QcyApi.STATUS_CHANGED).putExtra("json", cached);
            try {
                org.json.JSONObject state = new org.json.JSONObject(cached);
                String deviceMac = QcyApi.deviceMac(state);
                if (deviceMac != null) snapshot.putExtra("device_mac", deviceMac);
                String targetMac = QcyAncTargetRequest.normalizeMac(state.optString("anc_target_mac", null));
                if (targetMac != null) snapshot.putExtra("anc_target_mac", targetMac);
                if (state.opt("anc_target_verified") instanceof Boolean)
                    snapshot.putExtra("anc_target_verified", state.optBoolean("anc_target_verified"));
                snapshot.putExtra("connected", state.optBoolean("connected", false))
                        .putExtra("anc_text", QcyApi.ancText(state))
                        .putExtra("anc_target_state", state.optString("anc_target_state", "idle"))
                        .putExtra("ldac_text", QcyApi.ldacText(state))
                        .putExtra("ldac_available", QcyApi.ldacAvailable(state))
                        .putExtra("eq_text", QcyApi.eqText(state))
                        .putExtra("eq_available", QcyApi.eqAvailable(state))
                        .putExtra("battery_text", QcyApi.batteryText(state))
                        .putExtra("battery_available", QcyApi.batteryAvailable(state));
            } catch (org.json.JSONException ignored) {}
            context.sendBroadcast(snapshot);
            if (!intent.hasExtra("catalog_mac")) Log.i(QcyApi.TAG, "GET_STATUS " + cached);
            return;
        }
        if (QcyApi.GET_ANC_TEXT.equals(action)) {
            // No new request, BLE write, or service start: answer from stored state.
            org.json.JSONObject state;
            try { state = new org.json.JSONObject(QcyApi.cached(context)); }
            catch (org.json.JSONException ignored) { state = new org.json.JSONObject(); }
            boolean connected = QcyService.isRunning() && state.optBoolean("connected", false);
            if (!connected) {
                try { state.put("connected", false); }
                catch (org.json.JSONException ignored) {}
            }
            String readable = QcyApi.ancText(state);
            boolean available = !"Unavailable".equals(readable) && !"Unknown".equals(readable);
            if (isOrderedBroadcast()) setResultData(readable);
            // MacroDroid Send Intent does not expose ordered-broadcast resultData.
            Intent answer = new Intent(QcyApi.ANC_TEXT_RESULT)
                    .putExtra("text", readable)
                    .putExtra("connected", connected)
                    .putExtra("available", available)
                    .putExtra("ldac_text", QcyApi.ldacText(state))
                    .putExtra("ldac_available", QcyApi.ldacAvailable(state))
                    .putExtra("eq_text", QcyApi.eqText(state))
                    .putExtra("eq_available", QcyApi.eqAvailable(state))
                    .putExtra("battery_text", QcyApi.batteryText(state))
                    .putExtra("battery_available", QcyApi.batteryAvailable(state));
            String deviceMac = QcyApi.deviceMac(state);
            if (deviceMac != null) answer.putExtra("device_mac", deviceMac);
            context.sendBroadcast(answer);
            Log.i(QcyApi.TAG, "GET_ANC_TEXT " + readable);
            return;
        }
        if (QcyApi.STOP.equals(action)) {
            context.stopService(new Intent(context, QcyService.class));
            return;
        }
        if (!QcyApi.START.equals(action) && !QcyApi.REFRESH.equals(action)
                && !QcyApi.GET_EQ.equals(action) && !QcyApi.GET_DEVICE_INFO.equals(action)
                && !QcyApi.GET_EQ_CAPACITY.equals(action)
                && !QcyApi.GET_EQ_LEFT.equals(action) && !QcyApi.GET_EQ_RIGHT.equals(action)
                && !QcyApi.EQ_COPY_PREPARE.equals(action)
                && !QcyApi.EQ_COPY_APPLY.equals(action) && !QcyApi.EQ_COPY_RESTORE.equals(action)
                && !QcyApi.EQ_87TO59_PREPARE.equals(action) && !QcyApi.EQ_87TO59_APPLY.equals(action)
                && !QcyApi.SET_EQ.equals(action) && !QcyApi.MATCH_EQ_FIRST.equals(action)
                && !QcyApi.PROBE_EQ.equals(action) && !QcyApi.RESTORE_EQ_BACKUP.equals(action)
                && !QcyApi.SET_ANC.equals(action) && !QcyApi.SET_ANC_FOR_DEVICE.equals(action)
                && !QcyApi.SET_SWITCH.equals(action)
                && !QcyApi.AI_OFF.equals(action)) return;
        Intent toService = new Intent(context, QcyService.class).setAction(action);
        if (intent.getExtras() != null) toService.putExtras(intent.getExtras());
        if (QcyService.dispatchToRunning(toService)) return;
        if (!QcyApi.START.equals(action)) {
            QcyApi.error(context, "QCY service is not running; start it with adb shell am start-foreground-service");
            return;
        }
        try {
            // Android 12+ can reject new FGS starts from a background receiver.
            context.startForegroundService(toService);
        } catch (RuntimeException e) {
            QcyApi.error(context, "Android blocked service start: " + e.getMessage()
                    + "; start from ADB or keep the service running");
        }
    }
}
