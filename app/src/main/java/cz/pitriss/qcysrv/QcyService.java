package cz.pitriss.qcysrv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/** No Activity. Android foreground service receives intents through CommandReceiver. */
public final class QcyService extends Service {
    private static final String CHANNEL = "qcy-a30-background";
    private static final int NOTIFICATION_ID = 8076;
    private static volatile QcyService active;
    private QcyGatt connection;
    private JSONObject liveStatus;

    /** Only the current service instance, never the persisted status of a prior process. */
    static JSONObject catalogLiveStatus() {
        QcyService service = active;
        return service == null ? null : service.liveStatus;
    }

    public static boolean isRunning() { return active != null; }

    // Called on the main thread only by the permission-protected receiver.
    static void handleEqTune(Context context, Intent intent) {
        QcyService service = active;
        if (service == null || service.connection == null) {
            QcyApi.error(context, "EQ tune requires an already running QCY service");
            return;
        }
        try {
            service.connection.runEqTune(intent.getAction(), intent.getStringExtra("target_mac"),
                    intent.getStringExtra("baseline_sha256"), intent.getStringExtra("candidate_sha256"),
                    intent.getStringExtra("current_sha256"), intent.getStringExtra("confirmation"));
        } catch (ClassCastException ex) {
            QcyApi.error(context, "EQ tune extras must be strings");
        }
    }

    static JSONObject handleEqEdit(Intent intent) throws JSONException {
        String action = intent.getAction();
        boolean catalogStatus = EqTuneReceiver.CATALOG_ACTIVATION_STATUS.equals(action);
        boolean catalogActivate = EqTuneReceiver.CATALOG_ACTIVATE.equals(action);
        QcyService service = active;
        if (service == null || service.connection == null)
            throw new IllegalArgumentException((catalogStatus || catalogActivate ? "EQ catalog activation" : "EQ editor")
                    + " requires an already running QCY service");
        if (catalogStatus)
            return service.connection.eqCatalogActivationStatus();
        if (catalogActivate) {
            String error = service.connection.activateEqCatalog(intent.getStringExtra("target_mac"),
                    intent.getStringExtra("profile_id"), intent.getStringExtra("profile_revision"),
                    intent.getStringExtra("profile_sha256"), intent.getStringExtra("confirmation"));
            JSONObject result = service.connection.eqCatalogActivationStatus();
            result.put("request_accepted", error == null);
            if (error != null) result.put("request_error", error);
            return result;
        }
        String error = null;
        if (!EqTuneReceiver.EDIT_STATUS.equals(action)) {
            boolean apply = EqTuneReceiver.EDIT_APPLY.equals(action);
            boolean restore = EqTuneReceiver.EDIT_RESTORE.equals(action);
            error = service.connection.runEqEdit(action, intent.getStringExtra("target_mac"),
                    intent.getStringExtra(apply ? "baseline_sha256" : "current_sha256"),
                    intent.getStringExtra(restore ? "backup_sha256" : "candidate_sha256"),
                    intent.getStringExtra("edits"), intent.getStringExtra("confirmation"));
        }
        JSONObject result = service.connection.eqEditStatus();
        if (error != null) result.put("request_error", error);
        return result;
    }

    public static boolean dispatchToRunning(Intent intent) {
        QcyService service = active;
        if (service == null || service.connection == null) return false;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> service.handle(intent));
        return true;
    }
    private String lastSummary = "Starting";

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "QCY A30", NotificationManager.IMPORTANCE_LOW));
        try {
            Notification notification = notification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (RuntimeException e) {
            Log.e(QcyApi.TAG, "Cannot enter foreground: " + e, e);
            stopSelf();
            return;
        }
        connection = new QcyGatt(this, status -> {
            QcyApi.publish(this, status);
            liveStatus = status;
            String mode = status.optString("anc_mode", "unknown");
            lastSummary = status.optBoolean("connected", false) ? "Connected · ANC " + mode :
                    "A30: " + status.optString("connection_phase", "disconnected");
            manager.notify(NOTIFICATION_ID, notification());
        });
        active = this;
    }

    private Notification notification() {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("QCY MeloBuds A30")
                .setContentText(lastSummary)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (connection == null) return START_NOT_STICKY;
        handle(intent);
        return START_STICKY;
    }

    private void handle(Intent intent) {
        String action = intent == null ? QcyApi.START : intent.getAction();
        // Serialize the entire BLE EQ copy write/verification/rollback transaction.
        // GET_STATUS is answered by CommandReceiver without invoking this handler.
        if (connection.copyTransferActive()) {
            QcyApi.error(this, "EQ copy transaction active; other service commands are temporarily blocked");
            return;
        }
        if (action == null || QcyApi.START.equals(action)) connection.start();
        else if (QcyApi.REFRESH.equals(action)) connection.refresh();
        else if (QcyApi.GET_EQ.equals(action)) connection.readEq();
        else if (QcyApi.GET_EQ_CAPACITY.equals(action)) connection.readEqCapacity();
        else if (QcyApi.GET_EQ_LEFT.equals(action)) connection.readEqLeft();
        else if (QcyApi.GET_EQ_RIGHT.equals(action)) connection.readEqRight();
        else if (QcyApi.EQ_COPY_PREPARE.equals(action) || QcyApi.EQ_87TO59_PREPARE.equals(action)) {
            if (intent == null || !intent.hasExtra("source_mac") || !intent.hasExtra("target_mac")
                    || !intent.hasExtra("source_hex") || !intent.hasExtra("source_sha256")
                    || !intent.hasExtra("target_sha256")) {
                QcyApi.error(this, "EQ_COPY_PREPARE requires source_mac, target_mac, source_hex and both hashes");
            } else {
                try {
                    String sourceMac = intent.getStringExtra("source_mac");
                    String targetMac = intent.getStringExtra("target_mac");
                    String sourceHex = intent.getStringExtra("source_hex");
                    String sourceHash = intent.getStringExtra("source_sha256");
                    String targetHash = intent.getStringExtra("target_sha256");
                    if (QcyApi.EQ_87TO59_PREPARE.equals(action))
                        connection.prepareEq87To59(sourceMac, targetMac, sourceHex, sourceHash, targetHash);
                    else connection.prepareEqCopy(sourceMac, targetMac, sourceHex, sourceHash, targetHash);
                } catch (ClassCastException ex) {
                    QcyApi.error(this, "EQ_COPY_PREPARE extras must all be strings");
                }
            }
        }
        else if (QcyApi.EQ_COPY_APPLY.equals(action) || QcyApi.EQ_87TO59_APPLY.equals(action)) {
            if (intent == null || !intent.hasExtra("target_mac")
                    || !intent.hasExtra("target_sha256") || !intent.hasExtra("candidate_sha256")) {
                QcyApi.error(this, "EQ_COPY_APPLY requires target_mac, target_sha256, candidate_sha256");
            } else {
                try {
                    String targetMac = intent.getStringExtra("target_mac");
                    String targetHash = intent.getStringExtra("target_sha256");
                    String candidateHash = intent.getStringExtra("candidate_sha256");
                    if (QcyApi.EQ_87TO59_APPLY.equals(action)) {
                        if (!intent.getBooleanExtra("acknowledge_gain_risk", false))
                            QcyApi.error(this, "EQ_87TO59_APPLY requires explicit gain-risk acknowledgment");
                        else connection.applyPreparedEq87To59(targetMac, targetHash, candidateHash);
                    } else connection.applyPreparedEqCopy(targetMac, targetHash, candidateHash);
                } catch (ClassCastException ex) { QcyApi.error(this, "EQ_COPY_APPLY extras must be strings"); }
            }
        } else if (QcyApi.EQ_COPY_RESTORE.equals(action)) {
            if (intent == null || !intent.hasExtra("target_mac") || !intent.hasExtra("preset")
                    || !intent.hasExtra("current_sha256") || !intent.hasExtra("backup_sha256")) {
                QcyApi.error(this, "EQ_COPY_RESTORE requires target_mac, preset, current_sha256, backup_sha256");
            } else {
                try {
                    connection.restoreCustomEqCopy(intent.getStringExtra("target_mac"),
                            intent.getIntExtra("preset", -1), intent.getStringExtra("current_sha256"),
                            intent.getStringExtra("backup_sha256"));
                } catch (ClassCastException ex) { QcyApi.error(this, "EQ_COPY_RESTORE extras have invalid types"); }
            }
        }
        else if (QcyApi.GET_DEVICE_INFO.equals(action)) connection.readDeviceInfo();
        else if (QcyApi.SET_EQ.equals(action)) {
            if (intent == null || !intent.hasExtra("band") || !intent.hasExtra("field")
                    || !intent.hasExtra("value") || !intent.hasExtra("expected_sha256")) {
                QcyApi.error(this, "SET_EQ needs band, field, value, expected_sha256");
            } else {
                try {
                    connection.setEq(intent.getIntExtra("band", 0),
                            intent.getStringExtra("field"), intent.getIntExtra("value", 0),
                            intent.getStringExtra("expected_sha256"));
                } catch (ClassCastException ex) {
                    QcyApi.error(this, "SET_EQ extras have invalid types");
                }
            }
        } else if (QcyApi.MATCH_EQ_FIRST.equals(action)) {
            if (intent == null || !intent.hasExtra("target_mac") || !intent.hasExtra("expected_sha256")
                    || !intent.hasExtra("source_sha256") || !intent.hasExtra("source_hex")) {
                QcyApi.error(this, "MATCH_EQ_FIRST needs target_mac, expected_sha256, source_sha256 and source_hex");
            } else {
                connection.matchEqFirst(intent.getStringExtra("target_mac"),
                        intent.getStringExtra("expected_sha256"),
                        intent.getStringExtra("source_sha256"), intent.getStringExtra("source_hex"));
            }
        } else if (QcyApi.PROBE_EQ.equals(action)) {
            if (intent == null || !intent.hasExtra("expected_sha256"))
                QcyApi.error(this,"PROBE_EQ needs --es expected_sha256 <64 hex characters>");
            else connection.probeEq(intent.getStringExtra("expected_sha256"));
        } else if (QcyApi.RESTORE_EQ_BACKUP.equals(action)) connection.restoreEqBackup();
        else if (QcyApi.SET_ANC.equals(action)) {
            if (intent == null || !intent.hasExtra("mode")) {
                QcyApi.error(this, "SET_ANC requires --es mode anc|off|transparency");
            } else {
                String mode = intent.getStringExtra("mode");
                String scene = intent.getStringExtra("scene");
                int strength = intent.getIntExtra("strength", "transparency".equals(mode) ? 4 : 2);
                connection.setAnc(mode, scene, strength);
            }
        } else if (QcyApi.SET_ANC_FOR_DEVICE.equals(action)) {
            if (intent == null || !intent.hasExtra("target_mac") || !intent.hasExtra("mode")) {
                QcyApi.error(this, "SET_ANC_FOR_DEVICE requires target_mac and mode");
            } else {
                try {
                    String mode = intent.getStringExtra("mode");
                    connection.setAncForDevice(intent.getStringExtra("target_mac"), mode,
                            intent.getStringExtra("scene"),
                            intent.getIntExtra("strength", "transparency".equals(mode) ? 4 : 2));
                } catch (ClassCastException ex) {
                    QcyApi.error(this, "SET_ANC_FOR_DEVICE extras have invalid types");
                }
            }
        } else if (QcyApi.AI_OFF.equals(action)) connection.aiOff();
        else if (QcyApi.SET_SWITCH.equals(action)) {
            if (intent == null || !intent.hasExtra("name") || !intent.hasExtra("enabled")) {
                QcyApi.error(this, "SET_SWITCH needs --es name <switch> --ez enabled true|false");
            } else connection.setSwitch(intent.getStringExtra("name"), intent.getBooleanExtra("enabled", false));
        }
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        active = null;
        if (connection != null) connection.close();
        super.onDestroy();
    }
}
