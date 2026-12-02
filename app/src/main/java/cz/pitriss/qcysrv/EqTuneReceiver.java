package cz.pitriss.qcysrv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** Explicit ADB entry point protected by the manifest's DUMP permission. */
public final class EqTuneReceiver extends BroadcastReceiver {
    static final String PREPARE = QcyApi.PREFIX + "EQ_TUNE_PREPARE";
    static final String APPLY = QcyApi.PREFIX + "EQ_TUNE_APPLY";
    static final String RESTORE = QcyApi.PREFIX + "EQ_TUNE_RESTORE";

    static final String EDIT_PLAN = QcyApi.PREFIX + "EQ_EDIT_PLAN";
    static final String EDIT_APPLY = QcyApi.PREFIX + "EQ_EDIT_APPLY";
    static final String EDIT_STATUS = QcyApi.PREFIX + "EQ_EDIT_STATUS";
    static final String EDIT_HISTORY = QcyApi.PREFIX + "EQ_EDIT_HISTORY";
    static final String EDIT_RESTORE = QcyApi.PREFIX + "EQ_EDIT_RESTORE";
    static final String CATALOG_ACTIVATE = QcyApi.PREFIX + "EQ_CATALOG_ACTIVATE";
    static final String CATALOG_ACTIVATION_STATUS = QcyApi.PREFIX + "EQ_CATALOG_ACTIVATION_STATUS";

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (PREPARE.equals(action) || APPLY.equals(action) || RESTORE.equals(action)) {
            QcyService.handleEqTune(context, intent);
        } else if (EDIT_PLAN.equals(action) || EDIT_APPLY.equals(action) || EDIT_STATUS.equals(action)
                || EDIT_HISTORY.equals(action) || EDIT_RESTORE.equals(action)
                || CATALOG_ACTIVATE.equals(action) || CATALOG_ACTIVATION_STATUS.equals(action)) {
            JSONObject result;
            try {
                result = EDIT_HISTORY.equals(action) ? editHistory(context, intent)
                        : QcyService.handleEqEdit(intent);
            } catch (IOException | IllegalArgumentException | ClassCastException | JSONException ex) {
                result = new JSONObject();
                String detail = ex.getMessage();
                try {
                    if (CATALOG_ACTIVATE.equals(action)) result.put("request_accepted", false);
                    result.put("request_error", detail == null ? "EQ edit request failed" : detail);
                } catch (JSONException ignored) {}
            }
            if (isOrderedBroadcast()) setResultData(result.toString());
        }
    }

    private static JSONObject editHistory(Context context, Intent intent) throws IOException, JSONException {
        String mac = QcyEqCopy.mac(intent.getStringExtra("target_mac"));
        QcyEqEdit.History history = AndroidEqHistory.in(context.getFilesDir());
        JSONArray rows = new JSONArray();
        for (QcyEqEdit.Snapshot snapshot : history.list(mac)) {
            JSONObject row = new JSONObject();
            row.put("firmware_code", "0x" + snapshot.firmware);
            row.put("vid", "0x" + snapshot.vid);
            row.put("pid", "0x" + snapshot.pid);
            row.put("mtu", Integer.parseInt(snapshot.mtu));
            row.put("layout", "custom59");
            row.put("slot", snapshot.slot);
            row.put("sha256", snapshot.sha);
            row.put("valid", snapshot.valid);
            rows.put(row);
        }
        JSONObject out = new JSONObject();
        out.put("target_mac", mac);
        out.put("snapshots", rows);
        return out;
    }
}
