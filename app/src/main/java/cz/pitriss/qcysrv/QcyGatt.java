package cz.pitriss.qcysrv;

import android.Manifest;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A30's verified JieLi RCSP BLE transport, without the proprietary QCY Android SDK. */
public final class QcyGatt {
    private static final UUID JL_SERVICE = UUID.fromString("0000a002-0000-1000-8000-00805f9b34fb");
    private static final UUID JL_WRITE = UUID.fromString("00000001-0000-1000-8000-00805f9b34fb");
    private static final UUID JL_NOTIFY = UUID.fromString("00000002-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final QcyProtocol.RcspParser parser = new QcyProtocol.RcspParser();
    private final ArrayDeque<byte[]> toWrite = new ArrayDeque<>();
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeCharacteristic;
    private boolean scanning;
    private boolean connected;
    private boolean ready;
    private boolean stopped;
    private boolean writerScheduled;
    private boolean discoveryStarted;
    // Retry timers and scan callbacks are session-owned. A stale 15s timeout must
    // never stop a newer scan, particularly with fast reconnect enabled.
    private ScanCallback activeScanCallback;
    private boolean retryScheduled;
    private final Runnable retryRunnable = () -> {
        retryScheduled = false;
        start();
    };
    private int consecutiveScanMisses;
    private int consecutiveConnectFailures;
    private static final long SCAN_TIMEOUT_MS = 15000;
    // A2DP is only an optional speed hint. BLE correctness and selection still
    // depend on the existing bonded identity and advertised JieLi vendor bytes.
    private BluetoothAdapter a2dpAdapter;
    private BluetoothA2dp a2dpProfile;
    private boolean a2dpProxyRequested;
    private boolean a2dpReceiverRegistered;
    private int vendorId = -1;
    // Active bonded address is cleared on disconnect for the EQ write guard.
    // The separate remembered identity is retained for per-device MacroDroid routing.
    private String pairedClassicAddress;
    private final QcyDeviceIdentity deviceIdentity;
    private int negotiatedMtu = 23;
    private int serial;
    private int left = -1, right = -1, theCase = -1;
    private boolean leftCharging, rightCharging, caseCharging;
    private String noiseMode = "unknown", noiseScene = "unknown", reason = "starting", lastError = "";
    private int noiseStrength = -1;
    // A single explicit, per-MAC ANC request; never reapply after verified or unverified writes.
    // The request is intentionally not persisted. MacroDroid chooses when to send it.
    private static final long ANC_TARGET_TTL_MS = 90000;
    private static final long ANC_TARGET_READ_TIMEOUT_MS = 5000;
    private QcyAncTargetRequest ancTarget;
    private String ancTargetState = "idle";
    private Boolean ancTargetVerified;
    private int ancTargetReadSerial = -1, ancTargetWriteSerial = -1, ancTargetVerifySerial = -1;
    private long ancTargetToken;
    private long ancReadMs; // 0 until an ANC reply from the current BLE connection
    private long batteryReadMs; // reset at BLE disconnect; advertisement/readback updates it
    private long lastUpdate;
    private final Map<Integer, Boolean> switches = new HashMap<>();
    // Read-only switch audit. Preserve raw hardware responses instead of conflating 00/02.
    private final Map<Integer, Integer> switchRaw = new HashMap<>();
    private final Map<Integer, Long> switchReadTimes = new HashMap<>();
    private QcyProtocol.EqState lastEqState;
    private byte[] lastEqRaw;
    // GET_EQ is asynchronous: expose its read outcome independently of cached EQ data.
    private String eqReadState = "idle";
    private int eqReadSerial = -1;
    private long eqReadToken, eqReadMs;
    // Independent read-only diagnostic (candidate item 0x44); never an EQ write.
    private String eqCapacityState = "idle";
    private int eqCapacitySerial = -1;
    private long eqCapacityToken, eqCapacityReadMs;
    private byte[] eqCapacityRaw;
    private Integer eqCapacityRcspStatus;
    // Raw 0x46 / 0x47 replies are independent of active 0x22 EQ and of each other.
    private final QcyEqChannelProbe eqChannels = new QcyEqChannelProbe();
    // Phase 1 only: a fresh 0x22 target read, strict compatibility plan and immutable local backup.
    // There is deliberately no command to apply the plan to the earbuds.
    private static final String EQ_COPY_BACKUP_PREF = "eq-copy-backups";
    private String eqCopyState = "idle";
    private String eqCopyMode; // custom59 or default87_to_custom59; never interchangeable
    private String eqCopyError;
    private String eqCopySourceMac, eqCopyTargetMac, eqCopySourceHex;
    private String eqCopySourceHash, eqCopyTargetHash, eqCopyBackupHash;
    private int eqCopyReadSerial = -1;
    private long eqCopyToken;
    private QcyEqCopy.Plan eqCopyPlan;
    // Phase 2: one-shot explicitly approved 59-byte copy or backup restore.
    private String eqCopyTxState = "idle", eqCopyTxError;
    private String eqCopyTxMode;
    private final QcyEqTune eqTune = new QcyEqTune();
    private byte[] eqStrictReadPacket, eqStrictWriteBaseline;
    private final QcyEqEdit.Session eqEdit = new QcyEqEdit.Session();
    private QcyEqEdit.Plan eqEditPreview;
    private QcyEqEdit.Identity eqEditTargetIdentity;
    private String eqEditChanges;
    private JSONObject eqEditLastTransaction;
    private static final String EQ_CATALOG_MODE = "custom59_catalog";
    private final QcyEqCatalog eqCatalog;
    private QcyEqCatalog.Profile eqCatalogProfile;
    private String eqCatalogProfileId, eqCatalogRevision, eqCatalogPartialSha;
    private JSONObject eqCatalogLastTransaction;
    private String eqCopyTxTargetMac, eqCopyTxExpectedHash, eqCopyTxCandidateHash;
    private String eqCopyTxBackupHashExpected, eqCopyTxReadbackHash;
    private int eqCopyTxPreset = -1, eqCopyTxReadSerial = -1, eqCopyTxWriteSerial = -1;
    private long eqCopyTxToken;
    private byte[] eqCopyTxOriginal, eqCopyTxDesired, eqCopyTxPendingPacket;
    private Boolean eqCopyTxVerified, eqCopyTxBleAccepted;
    private Integer eqCopyTxAckStatus;
    private QcyProtocol.DeviceInfo lastDeviceInfo;
    private String deviceInfoState = "unknown";
    private static final String EQ_BACKUP_PREF = "eq-backups";
    private static final int EQ_WRITE_MIN_MTU = 101; // 98-byte packet + 3-byte ATT overhead
    private String eqProbeState = "idle";
    private String eqProbeExpectedHash;
    private int eqProbeReadSerial = -1;
    private long eqProbeToken;
    private byte[] eqProbeOriginal, eqProbeCandidate;
    private Boolean eqProbeChangeVerified;
    // v8 controlled single-band editor; independent from the proven v7 probe.
    private String eqSetState = "idle";
    private String eqSetExpectedHash, eqSetField;
    private int eqSetBand, eqSetValue, eqSetReadSerial = -1;
    private long eqSetToken;
    private byte[] eqSetOriginal, eqSetCandidate, eqSetSource;
    private String eqSetTargetMac;
    private Boolean eqSetChangeVerified;
    // v9: last switch transaction is observable via GET_STATUS, even when logcat is unavailable.
    private String switchWriteName, switchWriteState = "idle";
    // Keep the initiating MAC and timestamp so later reads from another pair
    // (or a cached read from before SET_SWITCH) cannot verify an old command.
    private String switchWriteDeviceMac;
    private long switchWriteIssuedMs;
    private Boolean switchWriteRequested, switchWriteVerified, switchWriteBleAccepted;
    private Integer switchWriteAckStatus, switchWriteReadbackRaw;
    private int switchWriteItem = -1, switchWriteSerial = -1, switchReadSerial = -1;
    private long switchWriteToken;
    // A change of LDAC or multipoint can reboot the earbuds. Reconnect verification
    // is a read-only operation and never replays the original switch write.
    private int switchReconnectChecks;
    private static final int MAX_SWITCH_RECONNECT_CHECKS = 3;

    // One-shot AI_OFF state machine. Always query fresh values first; only write a
    // setting if the A30 itself reports that it differs. No writes on reconnect.
    private static final int AI_IDLE = 0;
    private static final int AI_CHECK_ANC = 1;
    private static final int AI_WRITE_ANC = 2;
    private static final int AI_VERIFY_ANC = 3;
    private static final int AI_CHECK_EQ = 4;
    private static final int AI_WRITE_EQ = 5;
    private static final int AI_VERIFY_EQ = 6;
    private int aiOffPhase = AI_IDLE, aiOffReadSerial = -1, aiOffWriteSerial = -1;
    private long aiOffToken;
    private String aiOffState = "idle";
    private Boolean aiOffAncVerified, aiOffDynamicEqVerified;
    private boolean aiOffAncWritten, aiOffDynamicEqWritten;

    public boolean aiOff() {
        if (!ready || !connected) {
            aiOffState = "not_ready";
            failure("AI_OFF rejected: A30 not connected/ready");
            return false;
        }
        if (!QcyProtocol.supported(vendorId)) {
            aiOffState = "unsupported";
            failure("AI_OFF rejected: unrecognized A30 vendor ID");
            return false;
        }
        if (aiOffPhase != AI_IDLE) {
            failure("AI_OFF rejected: previous AI_OFF operation still pending");
            return false;
        }
        if (eqProbeBusy() || eqSetBusy() || switchBusy() || ancTargetActive()) {
            aiOffState = "busy";
            failure("AI_OFF rejected: an EQ, switch, or targeted ANC operation is still pending");
            return false;
        }
        final long token = ++aiOffToken;
        aiOffAncVerified = null;
        aiOffDynamicEqVerified = null;
        aiOffAncWritten = false;
        aiOffDynamicEqWritten = false;
        lastError = "";
        aiOffReadAnc(false);
        handler.postDelayed(() -> {
            if (token == aiOffToken && aiOffPhase != AI_IDLE) {
                aiOffFail("timeout", "readback timed out");
            }
        }, 16000);
        return true;
    }

    private boolean switchBusy() {
        return "queued".equals(switchWriteState) || "sent".equals(switchWriteState)
                || "read_pending".equals(switchWriteState)
                || "verifying_after_reconnect".equals(switchWriteState);
    }

    private void aiOffReadAnc(boolean verify) {
        aiOffPhase = verify ? AI_VERIFY_ANC : AI_CHECK_ANC;
        aiOffState = verify ? "verifying_anc" : "checking_anc";
        aiOffReadSerial = nextSerial();
        aiOffWriteSerial = -1;
        queue(QcyProtocol.request(QcyProtocol.ITEM_ANC, true, aiOffReadSerial));
        publish();
    }

    private void aiOffWriteAnc() {
        final long token = aiOffToken;
        aiOffPhase = AI_WRITE_ANC;
        aiOffState = "setting_anc";
        aiOffReadSerial = -1;
        aiOffWriteSerial = nextSerial();
        aiOffAncWritten = true;
        queue(QcyProtocol.packet(QcyProtocol.ITEM_ANC, true, aiOffWriteSerial,
                QcyProtocol.anc("anc", "noisy", 2)));
        publish();
        handler.postDelayed(() -> {
            if (token == aiOffToken && ready && aiOffPhase == AI_WRITE_ANC) {
                aiOffReadAnc(true);
            }
        }, 1000);
    }

    private void aiOffReadDynamicEq(boolean verify) {
        aiOffPhase = verify ? AI_VERIFY_EQ : AI_CHECK_EQ;
        aiOffState = verify ? "verifying_dynamic_eq" : "checking_dynamic_eq";
        aiOffReadSerial = nextSerial();
        aiOffWriteSerial = -1;
        queue(QcyProtocol.request(QcyProtocol.ITEM_DYNAMIC_EQ, true, aiOffReadSerial));
        publish();
    }

    private void aiOffWriteDynamicEq() {
        final long token = aiOffToken;
        aiOffPhase = AI_WRITE_EQ;
        aiOffState = "setting_dynamic_eq";
        aiOffReadSerial = -1;
        aiOffWriteSerial = nextSerial();
        aiOffDynamicEqWritten = true;
        // The A30 firmware accepts 00=off, as verified on real hardware in v10.
        queue(QcyProtocol.packet(QcyProtocol.ITEM_DYNAMIC_EQ, true, aiOffWriteSerial,
                QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ, false)));
        publish();
        handler.postDelayed(() -> {
            if (token == aiOffToken && ready && aiOffPhase == AI_WRITE_EQ) {
                aiOffReadDynamicEq(true);
            }
        }, 1000);
    }

    private void aiOffFail(String state, String detail) {
        aiOffPhase = AI_IDLE;
        aiOffReadSerial = -1;
        aiOffWriteSerial = -1;
        ++aiOffToken;
        aiOffState = state;
        failure("AI_OFF: " + detail);
    }

    private void aiOffOnFrame(QcyProtocol.Frame frame) {
        if (aiOffPhase == AI_IDLE || frame.command
                || frame.opcode != QcyProtocol.RCSP_CUSTOM) return;
        if (frame.serial == aiOffWriteSerial && frame.status != 0) {
            aiOffFail("write_error", "RCSP rejected a write with status " + frame.status);
            return;
        }
        if (frame.serial != aiOffReadSerial) return;
        if (frame.status != 0) {
            aiOffFail("read_error", "RCSP read returned status " + frame.status);
            return;
        }
        for (QcyProtocol.Item item : QcyProtocol.items(frame.payload, false)) {
            if ((aiOffPhase == AI_CHECK_ANC || aiOffPhase == AI_VERIFY_ANC)
                    && item.id == QcyProtocol.ITEM_ANC) {
                if (item.value.length < 3) {
                    aiOffFail("invalid_anc", "ANC read has fewer than 3 bytes");
                    return;
                }
                boolean fixed = item.value[0] == 1 && item.value[1] == 1 && item.value[2] == 2;
                if (fixed) {
                    aiOffAncVerified = true;
                    aiOffReadDynamicEq(false);
                } else if (aiOffPhase == AI_CHECK_ANC) {
                    aiOffWriteAnc();
                } else {
                    aiOffAncVerified = false;
                    aiOffFail("anc_mismatch", "ANC did not switch to fixed noisy strength 2");
                }
                return;
            }
            if ((aiOffPhase == AI_CHECK_EQ || aiOffPhase == AI_VERIFY_EQ)
                    && item.id == QcyProtocol.ITEM_DYNAMIC_EQ) {
                if (item.value.length < 1) {
                    aiOffFail("invalid_dynamic_eq", "dynamic EQ read has no value");
                    return;
                }
                int raw = QcyProtocol.u(item.value[0]);
                if (raw == 0) {
                    aiOffDynamicEqVerified = true;
                    aiOffPhase = AI_IDLE;
                    aiOffReadSerial = -1;
                    aiOffWriteSerial = -1;
                    aiOffState = "verified";
                    lastError = "";
                    publish();
                } else if (aiOffPhase == AI_CHECK_EQ && raw == 1) {
                    aiOffWriteDynamicEq();
                } else {
                    aiOffDynamicEqVerified = false;
                    aiOffFail(raw == 1 ? "dynamic_eq_mismatch" : "unsupported_dynamic_eq_value",
                            "dynamic EQ readback is " + raw + ", expected 0");
                }
                return;
            }
        }
        // A successful RCSP answer without the requested item is not verification.
        aiOffFail("missing_item", "requested ANC/dynamic EQ item absent from readback");
    }

    private void aiOffInterrupt() {
        if (aiOffPhase == AI_IDLE) return;
        aiOffPhase = AI_IDLE;
        aiOffReadSerial = -1;
        aiOffWriteSerial = -1;
        aiOffState = "interrupted";
        ++aiOffToken;
    }

    public interface Listener { void changed(JSONObject status); }
    public QcyGatt(Context c, Listener listener) {
        this.context = c.getApplicationContext();
        this.eqCatalog = new QcyEqCatalog(this.context.getFilesDir().toPath());
        this.listener = listener;
        String lastMac = null;
        try {
            lastMac = new JSONObject(QcyApi.cached(this.context)).optString("device_mac", null);
        } catch (JSONException ignored) { /* First run or legacy cached state. */ }
        deviceIdentity = new QcyDeviceIdentity(lastMac);
    }

    private boolean permissions() {
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
    }

    private final BluetoothProfile.ServiceListener a2dpServiceListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile != BluetoothProfile.A2DP || !(proxy instanceof BluetoothA2dp)) return;
            BluetoothA2dp connectedProfile = (BluetoothA2dp) proxy;
            handler.post(() -> {
                if (stopped) {
                    closeA2dpProxy(connectedProfile);
                    return;
                }
                a2dpProfile = connectedProfile;
                if (targetA2dpConnected() && !scanning && gatt == null) {
                    Log.i(QcyApi.TAG, "BLE RETRY: known A30 already connected over A2DP; scanning now");
                    start();
                }
            });
        }
        @Override public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) handler.post(() -> a2dpProfile = null);
        }
    };

    private final BroadcastReceiver a2dpReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            if (stopped || !BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(intent.getAction())
                    || intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                            != BluetoothProfile.STATE_CONNECTED) return;
            BluetoothDevice device;
            if (Build.VERSION.SDK_INT >= 33)
                device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            else device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            // A different paired A30 may replace the last used one. Only wake up
            // for a truly bonded MeloBuds A30; the scan rechecks identity itself.
            if (device == null || pairedAddress(new String[]{device.getAddress()}) == null) return;
            if (!scanning && gatt == null) {
                Log.i(QcyApi.TAG, "BLE RETRY: bonded A30 A2DP connected; waking scan");
                start();
            }
        }
    };

    private void ensureA2dpMonitoring(BluetoothAdapter adapter) {
        if (!a2dpReceiverRegistered) {
            try {
                context.registerReceiver(a2dpReceiver,
                        new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED));
                a2dpReceiverRegistered = true;
            } catch (RuntimeException ex) {
                Log.w(QcyApi.TAG, "BLE RETRY: cannot monitor A2DP connection events: " + ex);
            }
        }
        if (!a2dpProxyRequested) {
            try {
                a2dpAdapter = adapter;
                a2dpProxyRequested = adapter.getProfileProxy(context, a2dpServiceListener,
                        BluetoothProfile.A2DP);
            } catch (RuntimeException ex) {
                Log.w(QcyApi.TAG, "BLE RETRY: A2DP profile proxy unavailable: " + ex);
            }
        }
    }

    private void closeA2dpProxy(BluetoothA2dp proxy) {
        if (a2dpAdapter == null || proxy == null) return;
        try { a2dpAdapter.closeProfileProxy(BluetoothProfile.A2DP, proxy); }
        catch (RuntimeException ex) { Log.w(QcyApi.TAG, "BLE RETRY: close A2DP proxy: " + ex); }
    }

    private boolean targetA2dpConnected() {
        String target = ancTargetActive() ? ancTarget.mac : deviceIdentity.mac();
        if (target == null || a2dpProfile == null) return false;
        try {
            for (BluetoothDevice device : a2dpProfile.getConnectedDevices()) {
                if (target.equalsIgnoreCase(device.getAddress())) return true;
            }
        } catch (RuntimeException ex) {
            Log.w(QcyApi.TAG, "BLE RETRY: cannot query A2DP devices: " + ex);
        }
        return false;
    }

    private void scheduleScanRetry(String reasonText, boolean scannerError) {
        ++consecutiveScanMisses;
        boolean classic = targetA2dpConnected() || ancTargetWaiting();
        long delay = QcyBleRetryPolicy.scanDelayMillis(classic, consecutiveScanMisses);
        // A platform-level scanner error is not a missing advertisement. Back off
        // more conservatively to avoid Android's scanner registration throttling.
        if (scannerError) delay = Math.max(delay, 15000);
        Log.i(QcyApi.TAG, "BLE RETRY: " + reasonText + ", misses=" + consecutiveScanMisses
                + " target_a2dp=" + classic + " delay_ms=" + delay);
        retry(delay);
    }

    public void start() {
        if (stopped || scanning || gatt != null) return;
        cancelRetry();
        if (!permissions()) {
            failure("Missing BLUETOOTH_SCAN or BLUETOOTH_CONNECT; grant permissions using adb pm grant");
            return;
        }
        BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            failure("Bluetooth adapter is off");
            retry(30000);
            return;
        }
        ensureA2dpMonitoring(adapter);
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                failure("BLE scanner unavailable");
                retry(30000);
                return;
            }
            reason = "scanning";
            publish();
            Log.i(QcyApi.TAG, "SCAN: looking for paired MeloBuds A30, manufacturer 0x521C, vendor 0x8076/0x807D");
            boolean classic = targetA2dpConnected() || ancTargetWaiting();
            int scanMode = QcyBleRetryPolicy.lowLatencyScan(classic, consecutiveScanMisses)
                    ? ScanSettings.SCAN_MODE_LOW_LATENCY : ScanSettings.SCAN_MODE_BALANCED;
            ScanCallback callbackForScan = makeScanCallback();
            activeScanCallback = callbackForScan;
            scanning = true;
            // Keep the measured manufacturer filter from v1; the bonded MAC
            // matching still happens in processAdvertisement().
            scanner.startScan(Arrays.asList(
                            new ScanFilter.Builder().setManufacturerData(QcyProtocol.COMPANY_ID,
                                    new byte[]{(byte) 0x80, (byte) 0x76}).build(),
                            new ScanFilter.Builder().setManufacturerData(QcyProtocol.COMPANY_ID,
                                    new byte[]{(byte) 0x80, (byte) 0x7D}).build()),
                    new ScanSettings.Builder().setScanMode(scanMode).build(), callbackForScan);
            Log.i(QcyApi.TAG, "SCAN: "
                    + (scanMode == ScanSettings.SCAN_MODE_LOW_LATENCY ? "LOW_LATENCY" : "BALANCED")
                    + " with QCY vendor filters; target_a2dp=" + classic
                    + " misses=" + consecutiveScanMisses + "; 15s scan timeout");
            handler.postDelayed(() -> {
                if (scanning && activeScanCallback == callbackForScan) {
                    stopScan();
                    reason = "not_found";
                    publish();
                    Log.w(QcyApi.TAG, "SCAN: A30 not found in advertisements; retrying");
                    scheduleScanRetry("not_found", false);
                }
            }, SCAN_TIMEOUT_MS);
        } catch (SecurityException | IllegalStateException ex) {
            stopScan();
            failure("BLE scan failed: " + ex);
            retry(15000);
        }
    }

    private ScanCallback makeScanCallback() {
        return new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                handler.post(() -> {
                    if (scanning && activeScanCallback == this) processAdvertisement(result);
                });
            }
            @Override public void onScanFailed(int code) {
                handler.post(() -> {
                    if (!scanning || activeScanCallback != this) return;
                    stopScan();
                    failure("BLE scan error: " + code);
                    scheduleScanRetry("scan_error=" + code, true);
                });
            }
        };
    }

    private String pairedAddress(String[] advertisedAddresses) {
        if (advertisedAddresses.length == 0) return null;
        try {
            BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) return null;
            for (BluetoothDevice bonded : adapter.getBondedDevices()) {
                String name = bonded.getName();
                if (name == null || !name.toLowerCase(java.util.Locale.ROOT).contains("melobuds a30")) continue;
                for (String addr : advertisedAddresses) {
                    if (bonded.getAddress().equalsIgnoreCase(addr)) return bonded.getAddress();
                }
            }
        } catch (SecurityException e) {
            failure("Cannot read paired Bluetooth devices: " + e.getMessage());
        }
        return null;
    }

    private void processAdvertisement(ScanResult result) {
        if (!scanning || result.getScanRecord() == null) return;
        byte[] company = result.getScanRecord().getManufacturerSpecificData(QcyProtocol.COMPANY_ID);
        if (company == null) return;
        int vendor = QcyProtocol.vendor(company);
        // The submitted HCI log proves 0x8076 for this device. 0x807D is compatible.
        if (!QcyProtocol.isJieli(vendor)) return;
        String bondedAddress = pairedAddress(QcyProtocol.advertisedAddresses(company));
        if (bondedAddress == null) return;
        String stableMac = QcyDeviceIdentity.normalize(bondedAddress);
        if (stableMac == null) return;
        // An explicitly selected device must never be replaced by another bonded A30.
        if (ancTargetWaiting() && !ancTarget.isFor(stableMac)) return;
        // A second physical A30 must never inherit the first pair's readings,
        // pending LDAC verification, or EQ write state.
        if (deviceIdentity.rememberBonded(stableMac)) resetForDifferentPair();
        pairedClassicAddress = stableMac;
        vendorId = vendor;
        if (company.length >= 8) updateBattery(Arrays.copyOfRange(company, 5, 8));
        stopScan();
        consecutiveScanMisses = 0;
        reason = "connecting";
        publish();
        Log.i(QcyApi.TAG, "SCAN: paired A30 found, vendor=" + String.format("%04X", vendor));
        try {
            gatt = result.getDevice().connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) { disconnect("connectGatt returned null"); }
        } catch (SecurityException e) {
            failure("BLE connect not permitted: " + e.getMessage());
            retry(15000);
        }
    }

    /** Forget per-earbud readings and unfinished operations when the bonded MAC changes.
     * Does not send any Bluetooth command, mutate saved EQ backups or reset preferences.
     */
    private void resetForDifferentPair() {
        toWrite.clear();
        left = right = theCase = -1;
        leftCharging = rightCharging = caseCharging = false;
        batteryReadMs = 0;
        noiseMode = "unknown";
        noiseScene = "unknown";
        noiseStrength = -1;
        ancReadMs = 0;
        switches.clear();
        switchRaw.clear();
        switchReadTimes.clear();
        deviceInfoPending = false;
        deviceInfoSerial = -1;
        ++deviceInfoAttempt;
        deviceInfoState = "unknown";
        lastDeviceInfo = null;
        lastEqState = null;
        lastEqRaw = null;
        eqReadSerial = -1;
        ++eqReadToken;
        eqReadState = "idle";
        eqReadMs = 0;
        invalidateEqCapacity(false);
        eqChannels.reset(false);
        invalidateEqCopy(false);
        eqCopyTxInterrupt(false);
        ++switchWriteToken;
        switchWriteName = null;
        switchWriteState = "idle";
        switchWriteDeviceMac = null;
        switchWriteIssuedMs = 0;
        switchWriteRequested = switchWriteVerified = switchWriteBleAccepted = null;
        switchWriteAckStatus = switchWriteReadbackRaw = null;
        switchWriteItem = switchWriteSerial = switchReadSerial = -1;
        switchReconnectChecks = 0;
        ++aiOffToken;
        aiOffPhase = AI_IDLE;
        aiOffReadSerial = aiOffWriteSerial = -1;
        aiOffState = "idle";
        aiOffAncVerified = aiOffDynamicEqVerified = null;
        aiOffAncWritten = aiOffDynamicEqWritten = false;
        ++eqProbeToken;
        eqProbeReadSerial = -1;
        eqProbeState = "idle";
        eqProbeOriginal = eqProbeCandidate = null;
        eqProbeExpectedHash = null;
        eqProbeChangeVerified = null;
        ++eqSetToken;
        eqSetReadSerial = -1;
        eqSetState = "idle";
        eqSetOriginal = eqSetCandidate = null;
        eqSetExpectedHash = eqSetField = null;
        eqSetSource = null;
        eqSetTargetMac = null;
        eqSetChangeVerified = null;
        lastUpdate = 0;
        lastError = "";
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        ScanCallback callbackForScan = activeScanCallback;
        activeScanCallback = null;
        try { if (scanner != null && callbackForScan != null) scanner.stopScan(callbackForScan); }
        catch (RuntimeException ex) { Log.w(QcyApi.TAG, "stopScan: " + ex.getMessage()); }
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt source, int status, int state) {
            handler.post(() -> {
                if (gatt != source || stopped) return;
                if (status == BluetoothGatt.GATT_SUCCESS && state == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                    connected = true;
                    negotiatedMtu = 23;
                    discoveryStarted = false;
                    reason = "discovering";
                    publish();
                    // Android may negotiate MTU on its own. Do not start another MTU
                    // operation that could overlap GATT discovery or CCCD writes.
                    Log.i(QcyApi.TAG, "BLE connected; waiting for initial MTU callback before discovery");
                    handler.postDelayed(() -> {
                        if (gatt == source && connected && !stopped && !discoveryStarted) {
                            Log.w(QcyApi.TAG, "GATT discovery fallback after 2s (no usable MTU callback)");
                            discover(source);
                        }
                    }, 2000);
                } else {
                    disconnect("BLE disconnected: status=" + status + " state=" + state);
                }
            });
        }
        @Override public void onMtuChanged(BluetoothGatt source, int mtu, int status) {
            handler.post(() -> {
                if (gatt != source || stopped) return;
                Log.i(QcyApi.TAG, "BLE MTU=" + mtu + " status=" + status);
                if (status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu;
                if (connected) discover(source);
            });
        }
        @Override public void onServicesDiscovered(BluetoothGatt source, int status) {
            Log.i(QcyApi.TAG, "GATT onServicesDiscovered callback status=" + status);
            handler.post(() -> configure(source, status));
        }
        @Override public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor desc, int status) {
            Log.i(QcyApi.TAG, "GATT onDescriptorWrite callback status=" + status + " uuid=" + desc.getUuid());
            handler.post(() -> {
                if (source != gatt || stopped) return;
                if (status != BluetoothGatt.GATT_SUCCESS) { disconnect("Notifications CCCD write failed: " + status); return; }
                ready = true;
                consecutiveScanMisses = 0;
                consecutiveConnectFailures = 0;
                reason = "ready";
                lastError = "";
                publish();
                Log.i(QcyApi.TAG, "GATT ready: A002 / write 0001 / notify 0002");
                ancTargetOnReady();
                verifyInterruptedSwitchAfterReconnect();
                refresh();
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic ch, byte[] data) {
            if (!JL_NOTIFY.equals(ch.getUuid())) return;
            byte[] copy = Arrays.copyOf(data, data.length);
            // A delayed packet from an old GATT must not contaminate another pair.
            handler.post(() -> {
                if (source == gatt && ready && !stopped) receive(copy);
            });
        }
        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic ch) {
            if (Build.VERSION.SDK_INT >= 33 || !JL_NOTIFY.equals(ch.getUuid())) return;
            byte[] value = ch.getValue();
            if (value != null) {
                byte[] copy = Arrays.copyOf(value, value.length);
                handler.post(() -> {
                    if (source == gatt && ready && !stopped) receive(copy);
                });
            }
        }
    };

    private void discover(BluetoothGatt source) {
        if (discoveryStarted || stopped || gatt != source) return;
        discoveryStarted = true;
        Log.i(QcyApi.TAG, "GATT discoverServices starting");
        try {
            if (!source.discoverServices()) disconnect("GATT discoverServices returned false");
        } catch (SecurityException ex) { disconnect("GATT discovery forbidden: " + ex.getMessage()); }
    }

    private void configure(BluetoothGatt source, int status) {
        if (source != gatt || stopped) return;
        Log.i(QcyApi.TAG, "GATT configure begin status=" + status);
        if (status != BluetoothGatt.GATT_SUCCESS) { disconnect("GATT discovery failed: " + status); return; }
        BluetoothGattService service = source.getService(JL_SERVICE);
        if (service == null) { disconnect("GATT A002 absent; this firmware may not use JieLi RCSP"); return; }
        writeCharacteristic = service.getCharacteristic(JL_WRITE);
        BluetoothGattCharacteristic notify = service.getCharacteristic(JL_NOTIFY);
        if (writeCharacteristic == null || notify == null) { disconnect("Missing A002 characteristic 0001 or 0002"); return; }
        BluetoothGattDescriptor cccd = notify.getDescriptor(CCCD);
        if (cccd == null) { disconnect("Missing 0x2902 notification descriptor"); return; }
        try {
            Log.i(QcyApi.TAG, "GATT CCCD: enabling local notifications");
            boolean registered = source.setCharacteristicNotification(notify, true);
            Log.i(QcyApi.TAG, "GATT CCCD: local registration returned=" + registered);
            if (!registered) {
                disconnect("setCharacteristicNotification returned false"); return;
            }
            Log.i(QcyApi.TAG, "GATT CCCD: writeDescriptor starting");
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                int result = source.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                Log.i(QcyApi.TAG, "GATT CCCD: writeDescriptor result=" + result + " (0=SUCCESS)");
                ok = result == android.bluetooth.BluetoothStatusCodes.SUCCESS;
            } else {
                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                ok = source.writeDescriptor(cccd);
                Log.i(QcyApi.TAG, "GATT CCCD: legacy writeDescriptor accepted=" + ok);
            }
            if (!ok) {
                disconnect("Cannot write notification descriptor");
                return;
            }
            Log.i(QcyApi.TAG, "GATT CCCD: write accepted; waiting for onDescriptorWrite");
            handler.postDelayed(() -> {
                if (gatt == source && !stopped && !ready) {
                    Log.e(QcyApi.TAG, "GATT CCCD: no onDescriptorWrite after 15s (diagnostic only)");
                }
            }, 15000);
        } catch (SecurityException ex) { disconnect("Notification permission error: " + ex.getMessage()); }
    }

    public void refresh() {
        if (!ready) { Log.i(QcyApi.TAG, "REFRESH: service not connected"); return; }
        for (int item : new int[]{0x17, 0x2f, 0x23, 0x24, 0x27, 0x2a, 0x10}) {
            queue(QcyProtocol.request(item, true, nextSerial()));
        }
        // JieLi ADV: in-ear detection and balance (attributes 8 and 12).
        queue(QcyProtocol.advGet((1 << 8) | (1 << 12), nextSerial()));
    }

    /** Read-only device identification. A timeout clears the pending request,
     * while safeRxDiagnostic() redacts target info even after a late response.
     */
    private boolean deviceInfoPending;
    private int deviceInfoSerial = -1;
    private long deviceInfoAttempt;

    public void readDeviceInfo() {
        if (!ready) {
            Log.w(QcyApi.TAG, "GET_DEVICE_INFO skipped: A30 not connected/ready");
            return;
        }
        if (deviceInfoPending) {
            Log.i(QcyApi.TAG, "GET_DEVICE_INFO already pending; not sending duplicate query");
            return;
        }
        deviceInfoPending = true;
        deviceInfoSerial = nextSerial();
        final long attempt = ++deviceInfoAttempt;
        deviceInfoState = "pending";
        lastDeviceInfo = null;
        Log.i(QcyApi.TAG, "GET_DEVICE_INFO: requesting JieLi target info (read only)");
        publish();
        queue(QcyProtocol.deviceInfoRequest(deviceInfoSerial));
        handler.postDelayed(() -> {
            if (!stopped && deviceInfoPending && deviceInfoAttempt == attempt) {
                deviceInfoPending = false;
                deviceInfoSerial = -1;
                deviceInfoState = "timeout";
                Log.w(QcyApi.TAG, "GET_DEVICE_INFO timeout; firmware version unknown");
                publish();
            }
        }, 10000);
    }

    public void readEq() {
        if (!ready) {
            eqReadState = "not_ready";
            Log.w(QcyApi.TAG, "GET_EQ skipped: A30 not connected/ready");
            publish();
            return;
        }
        if (eqReadSerial >= 0) {
            Log.i(QcyApi.TAG, "GET_EQ already pending; not sending duplicate request");
            return;
        }
        if (eqChannels.busy() || eqCopyReadSerial >= 0 || copyTransferActive()) {
            Log.i(QcyApi.TAG, "GET_EQ delayed: an EQ copy transaction is pending");
            return;
        }
        lastEqState = null;
        lastEqRaw = null;
        eqReadMs = 0;
        eqReadState = "pending";
        final int requestSerial = nextSerial();
        eqReadSerial = requestSerial;
        final long token = ++eqReadToken;
        Log.i(QcyApi.TAG, "GET_EQ: requesting item 0x22 (read only)");
        publish();
        queue(QcyProtocol.request(QcyProtocol.ITEM_EQ, true, requestSerial));
        handler.postDelayed(() -> {
            if (!stopped && token == eqReadToken && eqReadSerial == requestSerial
                    && "pending".equals(eqReadState)) {
                eqReadSerial = -1;
                eqReadState = "timeout";
                publish();
            }
        }, 6000);
    }

    /**
     * Probe candidate custom-EQ capacity on a live JieLi A30. GET request only.
     * Keep responses separate from the normal 0x22 EQ snapshot. The meaning of
     * item 0x44 on this model is NOT yet confirmed; expose raw value first.
     */
    public void readEqCapacity() {
        eqCapacityRaw = null;
        eqCapacityReadMs = 0;
        eqCapacityRcspStatus = null;
        if (eqCapacitySerial >= 0) {
            Log.i(QcyApi.TAG, "EQ_CAPACITY already pending; duplicate ignored");
            return;
        }
        if (!ready || !QcyProtocol.isJieli(vendorId)) {
            eqCapacityState = "not_ready";
            publish();
            return;
        }
        if (eqReadSerial >= 0 || eqChannels.busy() || eqCopyReadSerial >= 0
                || copyTransferActive() || eqSetBusy() || eqProbeBusy() || ancTargetActive()) {
            eqCapacityState = "busy";
            publish();
            return;
        }
        final int requestSerial = nextSerial();
        final long token = ++eqCapacityToken;
        eqCapacitySerial = requestSerial;
        eqCapacityState = "pending";
        Log.i(QcyApi.TAG, "EQ_CAPACITY GET candidate item=0x44 (read only)");
        publish();
        queue(QcyProtocol.request(QcyProtocol.ITEM_EQ_CAPACITY, true, requestSerial));
        handler.postDelayed(() -> {
            if (!stopped && ready && token == eqCapacityToken
                    && requestSerial == eqCapacitySerial) {
                eqCapacitySerial = -1;
                eqCapacityState = "timeout";
                publish();
            }
        }, 6000);
    }

    private void readEqChannel(int itemId) {
        QcyEqChannelProbe.Slot slot = eqChannels.slot(itemId);
        if (slot.serial >= 0) {
            Log.i(QcyApi.TAG, "EQ_CHANNEL already pending item=0x" + Integer.toHexString(itemId));
            return;
        }
        if (!ready || !QcyProtocol.isJieli(vendorId)) {
            slot.state = "not_ready";
            publish();
            return;
        }
        if (eqChannels.busy() || eqCapacitySerial >= 0 || eqReadSerial >= 0
                || eqCopyReadSerial >= 0 || copyTransferActive()
                || eqSetBusy() || eqProbeBusy() || ancTargetActive()) {
            slot.state = "busy";
            publish();
            return;
        }
        final int requestSerial = nextSerial();
        final long token = eqChannels.begin(itemId, requestSerial);
        Log.i(QcyApi.TAG, "EQ_CHANNEL GET item=0x" + Integer.toHexString(itemId)
                + " serial=" + requestSerial + " (read only)");
        publish();
        queue(QcyProtocol.request(itemId, true, requestSerial));
        handler.postDelayed(() -> {
            if (!stopped && ready && eqChannels.timeout(itemId, requestSerial, token)) {
                Log.w(QcyApi.TAG, "EQ_CHANNEL timeout item=0x" + Integer.toHexString(itemId));
                publish();
            }
        }, 6000);
    }

    public void readEqLeft() { readEqChannel(QcyProtocol.ITEM_EQ_LEFT); }
    public void readEqRight() { readEqChannel(QcyProtocol.ITEM_EQ_RIGHT); }

    private void invalidateEqCapacity(boolean disconnect) {
        eqCapacityState = eqCapacitySerial >= 0 ? "interrupted"
                : (disconnect ? "not_ready" : "idle");
        eqCapacitySerial = -1;
        ++eqCapacityToken;
        eqCapacityRaw = null;
        eqCapacityReadMs = 0;
        eqCapacityRcspStatus = null;
    }

    /** Cancel a pending per-target plan without touching Bluetooth or any saved backup. */
    private void invalidateEqCopy(boolean disconnect) {
        eqCopyState = eqCopyReadSerial >= 0 ? "interrupted" : (disconnect ? "not_ready" : "idle");
        eqCopyReadSerial = -1;
        ++eqCopyToken;
        eqCopyPlan = null;
        eqCopyMode = null;
        eqCopySourceMac = eqCopyTargetMac = eqCopySourceHex = null;
        eqCopySourceHash = eqCopyTargetHash = eqCopyBackupHash = null;
        eqCopyError = null;
    }

    private void eqCopyReject(String state, String detail) {
        eqCopyState = state;
        eqCopyError = detail;
        Log.w(QcyApi.TAG, "EQ_COPY_PREPARE " + state + ": " + detail);
        publish();
    }

    private String eqCopyBackupKey(int presetIndex) {
        String identity = eqBackupKey();
        return identity == null ? null : "custom59." + identity + "." + presetIndex;
    }

    /** Read-only phase 1: a real 59-byte custom source, never a converted preview. */
    public void prepareEqCopy(String sourceMac, String targetMac, String sourceHex,
            String sourceHash, String targetHash) {
        prepareEqTransfer(sourceMac, targetMac, sourceHex, sourceHash, targetHash, "custom59");
    }

    /** Separate read-only phase 1: verified 87-byte Default source and live 59-byte target. */
    public void prepareEq87To59(String sourceMac, String targetMac, String sourceHex,
            String sourceHash, String targetHash) {
        prepareEqTransfer(sourceMac, targetMac, sourceHex, sourceHash, targetHash,
                "default87_to_custom59");
    }

    private void prepareEqTransfer(String sourceMac, String targetMac, String sourceHex,
            String sourceHash, String targetHash, String mode) {
        if (eqCopyReadSerial >= 0) {
            Log.i(QcyApi.TAG, "EQ_COPY_PREPARE already pending; duplicate ignored");
            return;
        }
        if (eqReadSerial >= 0 || eqCapacitySerial >= 0 || eqChannels.busy()
                || copyTransferActive() || !toWrite.isEmpty() || switchBusy() || aiOffPhase != AI_IDLE
                || eqProbeBusy() || eqSetBusy() || ancTargetActive()) {
            eqCopyReject("busy", "another EQ, switch or ANC operation is pending");
            return;
        }
        eqCopyPlan = null;
        eqCopyMode = null;
        eqCopySourceMac = eqCopyTargetMac = eqCopySourceHex = null;
        eqCopySourceHash = eqCopyTargetHash = eqCopyBackupHash = null;
        eqCopyError = null;
        if (!eqWriteGuard()) {
            eqCopyReject("guard_rejected", "target firmware V_2.0.0.7, VID/PID and MTU 101+ must be verified");
            return;
        }
        try {
            if ("default87_to_custom59".equals(mode))
                QcyEq87to59.checkedSource(sourceMac, targetMac, sourceHex, sourceHash);
            else QcyEqCopy.checkedSource(sourceMac, targetMac, sourceHex, sourceHash);
            QcyEqCopy.sha(targetHash);
            eqCopySourceMac = QcyEqCopy.mac(sourceMac);
            eqCopyTargetMac = QcyEqCopy.mac(targetMac);
        } catch (IllegalArgumentException ex) {
            eqCopyReject("invalid_source", ex.getMessage());
            return;
        }
        if (pairedClassicAddress == null || !pairedClassicAddress.equalsIgnoreCase(eqCopyTargetMac)) {
            eqCopyReject("wrong_device", "connected bonded MAC differs from requested target");
            return;
        }
        eqCopyMode = mode;
        eqCopySourceHex = sourceHex;
        eqCopySourceHash = QcyEqCopy.sha(sourceHash);
        eqCopyTargetHash = QcyEqCopy.sha(targetHash);
        eqCopyState = "reading_target";
        eqCopyReadSerial = nextSerial();
        final int requestSerial = eqCopyReadSerial;
        final long token = ++eqCopyToken;
        Log.i(QcyApi.TAG, "EQ_COPY_PREPARE fresh GET 0x22 on explicitly named target (read only)");
        publish();
        queue(QcyProtocol.request(QcyProtocol.ITEM_EQ, true, requestSerial));
        handler.postDelayed(() -> {
            if (!stopped && ready && token == eqCopyToken && eqCopyReadSerial == requestSerial) {
                eqCopyReadSerial = -1;
                eqCopyReject("timeout", "no matching target EQ read reply within 6 seconds");
            }
        }, 6000);
    }

    private void eqCopyOnRead(int serialNumber, byte[] raw) {
        if (!ready || serialNumber != eqCopyReadSerial || raw == null) return;
        eqCopyReadSerial = -1;
        ++eqCopyToken;
        QcyEqCopy.Plan plan;
        try {
            if (!eqWriteGuard()) throw new IllegalArgumentException("target firmware or BLE guard changed");
            if ("default87_to_custom59".equals(eqCopyMode))
                plan = QcyEq87to59.plan(eqCopySourceMac, eqCopyTargetMac, pairedClassicAddress,
                        eqCopySourceHex, eqCopySourceHash, eqCopyTargetHash, raw);
            else if ("custom59".equals(eqCopyMode))
                plan = QcyEqCopy.plan(eqCopySourceMac, eqCopyTargetMac, pairedClassicAddress,
                        eqCopySourceHex, eqCopySourceHash, eqCopyTargetHash, raw);
            else throw new IllegalArgumentException("no valid prepared transfer mode");
        } catch (IllegalArgumentException ex) {
            eqCopyReject("incompatible", ex.getMessage());
            return;
        }
        if (Arrays.equals(plan.candidate(), raw)) {
            eqCopyPlan = plan;
            eqCopyState = "no_change";
            publish();
            return;
        }
        String key = eqCopyBackupKey(plan.targetPreset);
        if (key == null) {
            eqCopyReject("guard_rejected", "per-MAC firmware backup identity unavailable");
            return;
        }
        android.content.SharedPreferences prefs = context.getSharedPreferences(EQ_COPY_BACKUP_PREF, Context.MODE_PRIVATE);
        if (prefs.contains(key)) {
            try {
                byte[] saved = QcyProtocol.fromHex(prefs.getString(key, ""));
                QcyEqCopy.requireCustom59(saved);
                if (!Arrays.equals(saved, raw)) {
                    eqCopyReject("backup_conflict", "existing immutable backup differs from current target; no overwrite");
                    return;
                }
            } catch (IllegalArgumentException | ClassCastException ex) {
                eqCopyReject("backup_conflict", "existing backup invalid; no overwrite");
                return;
            }
        } else if (!prefs.edit().putString(key, QcyProtocol.hex(raw)).commit()) {
            eqCopyReject("backup_failed", "could not persist exact target snapshot; no plan accepted");
            return;
        }
        eqCopyPlan = plan;
        eqCopyBackupHash = QcyProtocol.sha256Hex(raw);
        eqCopyState = "prepared";
        eqCopyError = null;
        Log.i(QcyApi.TAG, "EQ " + eqCopyMode + " PREPARE compatible; target backup persisted; candidate_sha256="
                + plan.candidateSha256 + "; read-only preparation, separate APPLY required");
        publish();
    }

    /** Own the EQ write lane until all readback/rollback decisions are finished. */
    public boolean copyTransferActive() {
        switch (eqCopyTxState) {
            case "checking_tune_prepare": case "checking_edit_prepare": case "checking_catalog":
            case "checking_apply": case "copy_queued": case "verifying_copy":
            case "rollback_queued": case "verifying_rollback":
            case "checking_restore": case "restore_queued": case "verifying_restore":
                return true;
            default: return false;
        }
    }

    private boolean eqCopyTxGuard() {
        return eqWriteGuard() && pairedClassicAddress != null && eqCopyTxTargetMac != null
                && pairedClassicAddress.equalsIgnoreCase(eqCopyTxTargetMac)
                && (!isTuneTx() || eqTuneIdentity())
                && (!isEditTx() || matchesEqEditTarget());
    }

    private boolean isTuneTx() { return QcyEqTune.MODE.equals(eqCopyTxMode); }

    private boolean isCatalogTx() { return EQ_CATALOG_MODE.equals(eqCopyTxMode); }

    private boolean isEditTx() { return QcyEqEdit.MODE.equals(eqCopyTxMode) || isCatalogTx(); }

    private boolean strictEqTx() { return isTuneTx() || isEditTx(); }

    private QcyEqEdit.Identity eqEditIdentity() {
        if (!eqWriteGuard() || !connected || stopped || gatt == null
                || writeCharacteristic == null || deviceInfoPending) return null;
        try {
            return new QcyEqEdit.Identity(pairedClassicAddress, lastDeviceInfo.versionCode,
                    lastDeviceInfo.vid, lastDeviceInfo.pid, negotiatedMtu, QcyProtocol.isJieli(vendorId));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean matchesEqEditTarget() {
        return eqEditTargetIdentity != null && eqEditTargetIdentity.matches(eqEditIdentity());
    }

    private QcyEqEdit.History eqEditHistory() {
        return AndroidEqHistory.in(context.getFilesDir());
    }

    private boolean eqTuneIdentity() {
        return connected && !stopped && gatt != null && writeCharacteristic != null
                && lastDeviceInfo != null && !deviceInfoPending
                && QcyEqTune.identity(pairedClassicAddress, lastDeviceInfo.versionCode,
                        lastDeviceInfo.vid, lastDeviceInfo.pid, negotiatedMtu);
    }

    private Path eqTuneBackup() {
        return context.getFilesDir().toPath().resolve("eq-tune-mm-v1." + eqBackupKey()
                + "." + QcyEqTune.PRESET + ".bin");
    }

    private void clearStrictEqReadPacket() {
        if (eqStrictReadPacket != null) toWrite.remove(eqStrictReadPacket);
        eqStrictReadPacket = null;
    }

    /** Invalidate pending callbacks and packets, but never erase the immutable backup. */
    private void eqCopyTxInterrupt(boolean disconnect) {
        boolean strictPlanWasPrepared = strictEqTx() && "prepared".equals(eqCopyTxState);
        if (eqEdit.pending() != null) markEqEditPlanInvalid("interrupted");
        eqEdit.clear();
        eqTune.clear();
        clearStrictEqReadPacket();
        eqStrictWriteBaseline = null;
        if (copyTransferActive() || strictPlanWasPrepared) {
            eqCopyTxState = "interrupted";
            eqCopyTxError = "BLE disconnected or service stopped; result unknown; manual recovery only";
            eqCopyTxVerified = null;
        } else if ("idle".equals(eqCopyTxState)) {
            eqCopyTxState = disconnect ? "not_ready" : "idle";
        }
        if (eqCopyTxPendingPacket != null) toWrite.remove(eqCopyTxPendingPacket);
        eqCopyTxPendingPacket = null;
        eqCopyTxReadSerial = -1;
        eqCopyTxWriteSerial = -1;
        ++eqCopyTxToken;
    }

    private void eqCopyTxFail(String state, String error) {
        clearStrictEqReadPacket();
        eqStrictWriteBaseline = null;
        eqCopyTxState = state;
        eqCopyTxError = error;
        eqCopyTxReadSerial = -1;
        eqCopyTxWriteSerial = -1;
        ++eqCopyTxToken;
        if (eqCopyTxPendingPacket != null) toWrite.remove(eqCopyTxPendingPacket);
        eqCopyTxPendingPacket = null;
        Log.w(QcyApi.TAG, (isEditTx() ? "EQ_EDIT " : isTuneTx() ? "EQ_TUNE " : "EQ_COPY ") + state + ": " + error);
        publish();
    }

    /** Load the original target bytes saved by the read-only prepare stage. */
    private byte[] eqCopyStoredOriginal(int preset) {
        String key = eqCopyBackupKey(preset);
        if (key == null) throw new IllegalArgumentException("target/firmware identity unavailable");
        android.content.SharedPreferences prefs = context.getSharedPreferences(EQ_COPY_BACKUP_PREF, Context.MODE_PRIVATE);
        if (!prefs.contains(key)) throw new IllegalArgumentException("no saved custom EQ backup for target/preset");
        try {
            byte[] raw = QcyProtocol.fromHex(prefs.getString(key, ""));
            QcyEqCopy.requireCustom59(raw);
            if (QcyProtocol.u(raw[0]) != preset) throw new IllegalArgumentException("backup preset differs");
            return raw;
        } catch (ClassCastException ex) { throw new IllegalArgumentException("invalid saved custom EQ backup"); }
    }

    /** Requires a prepared plan from this connection, exact hashes and a second user action. */
    public void applyPreparedEqCopy(String targetMac, String targetHash, String candidateHash) {
        applyPreparedEqTransfer(targetMac, targetHash, candidateHash, "custom59");
    }

    /** Explicit separate action: never accept a synthetic preview as a 59B source. */
    public void applyPreparedEq87To59(String targetMac, String targetHash, String candidateHash) {
        applyPreparedEqTransfer(targetMac, targetHash, candidateHash, "default87_to_custom59");
    }

    private void applyPreparedEqTransfer(String targetMac, String targetHash,
            String candidateHash, String requiredMode) {
        if (copyTransferActive()) {
            Log.w(QcyApi.TAG, "EQ_COPY_APPLY duplicate rejected; active transaction preserved");
            return;
        }
        eqCopyTxMode = requiredMode;
        if (eqCopyReadSerial >= 0 || eqReadSerial >= 0
                || eqCapacitySerial >= 0 || eqChannels.busy() || eqProbeBusy() || eqSetBusy()
                || !toWrite.isEmpty() || switchBusy() || aiOffPhase != AI_IDLE || ancTargetActive()) {
            eqCopyTxFail("busy", "another transaction is active; no write performed");
            return;
        }
        if (!"prepared".equals(eqCopyState) || eqCopyPlan == null || !eqWriteGuard()) {
            eqCopyTxFail("not_prepared", "prepare on this connected target first; no write performed");
            return;
        }
        if (!requiredMode.equals(eqCopyMode)) {
            eqCopyTxFail("wrong_mode", "requested APPLY action differs from prepared source layout; no write");
            return;
        }
        try {
            String target = QcyEqCopy.mac(targetMac);
            if (!target.equals(eqCopyPlan.targetMac) || pairedClassicAddress == null
                    || !target.equalsIgnoreCase(pairedClassicAddress))
                throw new IllegalArgumentException("wrong bonded target device");
            if (!QcyEqCopy.sha(targetHash).equals(eqCopyPlan.targetSha256)
                    || !QcyEqCopy.sha(candidateHash).equals(eqCopyPlan.candidateSha256))
                throw new IllegalArgumentException("target/candidate approval hashes differ from prepared plan");
            byte[] backup = eqCopyStoredOriginal(eqCopyPlan.targetPreset);
            if (!Arrays.equals(backup, eqCopyPlan.target()))
                throw new IllegalArgumentException("immutable saved backup differs from prepared target");
            eqCopyTxOriginal = backup;
            eqCopyTxDesired = eqCopyPlan.candidate();
            eqCopyTxTargetMac = target;
            eqCopyTxExpectedHash = QcyEqCopy.sha(targetHash);
            eqCopyTxCandidateHash = QcyEqCopy.sha(candidateHash);
            eqCopyTxPreset = eqCopyPlan.targetPreset;
        } catch (IllegalArgumentException ex) {
            eqCopyTxFail("rejected", ex.getMessage() + "; no write performed");
            return;
        }
        eqCopyTxVerified = null;
        eqCopyTxBleAccepted = null;
        eqCopyTxAckStatus = null;
        eqCopyTxReadbackHash = null;
        eqCopyTxError = null;
        // Consume the prepared plan: applying twice requires a new successful prepare.
        eqCopyState = "consumed";
        eqCopyTxRead("checking_apply");
    }

    /** Recovery works after reconnect/restart; source data is not needed. */
    public void restoreCustomEqCopy(String targetMac, int preset, String currentHash, String backupHash) {
        if (copyTransferActive()) {
            Log.w(QcyApi.TAG, "EQ_COPY_RESTORE duplicate rejected; active transaction preserved");
            return;
        }
        eqCopyTxMode = "custom59_restore";
        if (eqCopyReadSerial >= 0 || eqReadSerial >= 0
                || eqCapacitySerial >= 0 || eqChannels.busy() || eqProbeBusy() || eqSetBusy()
                || !toWrite.isEmpty() || switchBusy() || aiOffPhase != AI_IDLE || ancTargetActive()) {
            eqCopyTxFail("busy", "another transaction is active; no restore performed");
            return;
        }
        if (!eqWriteGuard()) {
            eqCopyTxFail("not_ready", "target firmware, identity or BLE MTU not verified");
            return;
        }
        try {
            String target = QcyEqCopy.mac(targetMac);
            if (pairedClassicAddress == null || !target.equalsIgnoreCase(pairedClassicAddress))
                throw new IllegalArgumentException("wrong bonded target device");
            if (preset < 0x81 || preset > 0xFE) throw new IllegalArgumentException("preset must be 129..254");
            eqCopyTxTargetMac = target;
            eqCopyTxPreset = preset;
            eqCopyTxExpectedHash = QcyEqCopy.sha(currentHash);
            eqCopyTxBackupHashExpected = QcyEqCopy.sha(backupHash);
            byte[] backup = eqCopyStoredOriginal(preset);
            if (!QcyProtocol.sha256Hex(backup).equals(eqCopyTxBackupHashExpected))
                throw new IllegalArgumentException("saved backup checksum differs from explicit approval");
            eqCopyTxDesired = backup;
            eqCopyTxOriginal = null;
        } catch (IllegalArgumentException ex) {
            eqCopyTxFail("restore_rejected", ex.getMessage() + "; no write performed");
            return;
        }
        eqCopyTxVerified = null;
        eqCopyTxBleAccepted = null;
        eqCopyTxAckStatus = null;
        eqCopyTxReadbackHash = null;
        eqCopyTxError = null;
        eqCopyTxRead("checking_restore");
    }

    void runEqTune(String action, String target, String baselineSha, String candidateSha,
            String currentSha, String confirmation) {
        if (copyTransferActive()) {
            QcyApi.error(context, "EQ transaction already active");
            return;
        }
        eqCopyTxMode = QcyEqTune.MODE;
        eqCopyTxTargetMac = null;
        eqCopyTxVerified = null;
        eqCopyTxBleAccepted = null;
        eqCopyTxAckStatus = null;
        eqCopyTxReadbackHash = null;
        eqCopyTxError = null;
        eqCopyTxWriteSerial = -1;
        if (eqCopyReadSerial >= 0 || eqReadSerial >= 0 || eqCapacitySerial >= 0
                || eqChannels.busy() || eqProbeBusy() || eqSetBusy() || !toWrite.isEmpty()
                || switchBusy() || aiOffPhase != AI_IDLE || ancTargetActive()) {
            eqCopyTxFail("busy", "another BLE operation is active");
            return;
        }
        try {
            QcyEqTune.requireTarget(target);
            if (!eqWriteGuard() || !eqTuneIdentity())
                throw new IllegalArgumentException("mm tuning requires the bonded target, verified firmware and MTU 247");
            eqCopyTxTargetMac = QcyEqTune.MAC;
            eqCopyTxPreset = QcyEqTune.PRESET;
            if (EqTuneReceiver.PREPARE.equals(action)) {
                eqTune.clear();
                eqCopyTxRead("checking_tune_prepare");
            } else if (EqTuneReceiver.APPLY.equals(action)) {
                eqCopyTxDesired = eqTune.consume(baselineSha, candidateSha, confirmation);
                eqCopyTxOriginal = QcyEqTune.loadBackup(eqTuneBackup());
                eqCopyTxRead("checking_apply");
            } else if (EqTuneReceiver.RESTORE.equals(action)) {
                if (!QcyEqTune.ACK_RESTORE.equals(confirmation))
                    throw new IllegalArgumentException("explicit RESTORE confirmation required");
                eqCopyTxExpectedHash = QcyEqCopy.sha(currentSha);
                eqCopyTxDesired = QcyEqTune.loadBackup(eqTuneBackup());
                eqTune.clear();
                eqCopyTxRead("checking_restore");
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            eqCopyTxFail("rejected", ex.getMessage());
        }
    }

    private void beginEqEditTransaction(String mode) {
        eqCopyTxMode = mode;
        eqCopyTxTargetMac = null;
        eqCopyTxPreset = -1;
        eqCopyTxOriginal = eqCopyTxDesired = null;
        eqCopyTxExpectedHash = eqCopyTxCandidateHash = null;
        eqCopyTxVerified = eqCopyTxBleAccepted = null;
        eqCopyTxAckStatus = null;
        eqCopyTxReadbackHash = eqCopyTxError = null;
        eqCopyTxWriteSerial = -1;
        eqEditTargetIdentity = null;
    }

    private QcyEqEdit.Identity requireEqEditIdentity() {
        QcyEqEdit.Identity identity = eqEditIdentity();
        if (identity == null)
            throw new IllegalArgumentException("requires a ready bonded Jieli A30 with verified V_2.0.0.7, VID/PID and MTU 247");
        return identity;
    }

    String activateEqCatalog(String target, String id, String revision, String sha, String confirmation) {
        if (copyTransferActive() || eqEditLaneBusy()) return "another BLE operation is active";
        beginEqEditTransaction(EQ_CATALOG_MODE);
        eqCatalogProfile = null;
        eqCatalogProfileId = id;
        eqCatalogRevision = revision;
        eqCatalogPartialSha = null;
        eqCopyTxBleAccepted = false;
        try {
            eqCopyTxTargetMac = QcyEqCopy.mac(target);
            eqEditTargetIdentity = requireEqEditIdentity();
            eqCatalogProfile = eqCatalog.activationProfile(eqEditTargetIdentity, target, id, revision, sha, confirmation);
            eqCopyTxCandidateHash = eqCatalogProfile.sha();
            if (eqEdit.pending() != null) markEqEditPlanInvalid("plan_invalidated");
            eqEdit.clear();
            eqCopyTxRead("checking_catalog");
            return null;
        } catch (IOException | IllegalArgumentException ex) {
            String error = ex instanceof IOException ? "catalog_storage_error" : ex.getMessage();
            eqCopyTxFail("activation_rejected", error);
            return error;
        }
    }

    String runEqEdit(String action, String target, String currentSha, String candidateSha,
            String changes, String confirmation) {
        boolean applying = EqTuneReceiver.EDIT_APPLY.equals(action);
        if (!eqEdit.admit(copyTransferActive() || eqEditLaneBusy(), applying))
            return "another BLE operation is active";
        beginEqEditTransaction(QcyEqEdit.MODE);
        if (!applying) eqEditPreview = null;
        try {
            eqEditTargetIdentity = requireEqEditIdentity();
            eqEditTargetIdentity.requireTarget(target);
            eqCopyTxTargetMac = eqEditTargetIdentity.mac;
            eqCopyTxExpectedHash = QcyEqCopy.sha(currentSha);
            if (EqTuneReceiver.EDIT_PLAN.equals(action)) {
                eqEditChanges = changes;
                eqCopyTxRead("checking_edit_prepare");
            } else if (applying) {
                QcyEqEdit.Plan approved = eqEdit.consume(eqEditTargetIdentity,
                        currentSha, candidateSha, confirmation);
                eqCopyTxOriginal = approved.baseline();
                eqCopyTxDesired = approved.candidate();
                eqCopyTxPreset = approved.slot;
                eqCopyTxCandidateHash = approved.candidateSha;
                eqCopyTxRead("checking_apply");
            } else if (EqTuneReceiver.EDIT_RESTORE.equals(action)) {
                if (!QcyEqEdit.CONFIRM_RESTORE.equals(confirmation))
                    throw new IllegalArgumentException("explicit RESTORE_CUSTOM_EQ confirmation required");
                eqCopyTxCandidateHash = QcyEqCopy.sha(candidateSha);
                eqCopyTxRead("checking_restore");
            }
        } catch (IllegalArgumentException ex) {
            eqCopyTxFail("rejected", ex.getMessage());
            return ex.getMessage();
        }
        return null;
    }

    private boolean eqEditLaneBusy() {
        return eqCopyReadSerial >= 0 || eqReadSerial >= 0 || eqCapacitySerial >= 0
                || eqChannels.busy() || eqProbeBusy() || eqSetBusy() || !toWrite.isEmpty()
                || switchBusy() || aiOffPhase != AI_IDLE || ancTargetActive();
    }

    private void eqEditOnRead(String phase, byte[] raw) throws IOException {
        switch (phase) {
            case "checking_catalog":
                eqCopyTxExpectedHash = QcyProtocol.sha256Hex(raw);
                eqCopyTxPreset = QcyProtocol.u(raw[0]);
                try {
                    eqCopyTxDesired = eqCatalog.activationCandidate(eqCatalogProfile, raw);
                } catch (IOException ex) {
                    eqCopyTxFail("activation_rejected", "catalog_storage_error");
                    return;
                }
                if (Arrays.equals(raw, eqCopyTxDesired)) {
                    eqCopyTxState = "already_active";
                    eqCopyTxVerified = true;
                    publish();
                } else {
                    eqCopyTxReadbackHash = null;
                    saveEqEditBaseline(raw);
                    eqCopyTxSend("copy_queued", eqCopyTxDesired);
                }
                return;
            case "checking_edit_prepare":
                eqEditPreview = QcyEqEdit.plan(eqEditTargetIdentity, eqCopyTxExpectedHash, raw, eqEditChanges);
                eqEdit.prepare(eqEditPreview);
                eqCopyTxPreset = eqEditPreview.slot;
                eqCopyTxCandidateHash = eqEditPreview.candidateSha;
                eqCopyTxState = "prepared";
                publish();
                return;
            case "checking_apply":
                eqEditPreview.requireFresh(raw);
                saveEqEditBaseline(raw);
                eqCopyTxSend("copy_queued", eqCopyTxDesired);
                return;
            case "checking_restore":
                eqCopyTxDesired = eqEditHistory().restoreCandidate(eqEditTargetIdentity,
                        eqCopyTxExpectedHash, eqCopyTxCandidateHash, raw);
                eqCopyTxPreset = QcyProtocol.u(raw[0]);
                if (Arrays.equals(raw, eqCopyTxDesired)) {
                    eqCopyTxState = "already_restored";
                    eqCopyTxVerified = true;
                    publish();
                } else {
                    saveEqEditBaseline(raw);
                    eqCopyTxSend("restore_queued", eqCopyTxDesired);
                }
                return;
            case "verifying_copy":
            case "verifying_restore":
                eqEditVerifyWrite(raw, phase.equals("verifying_restore"));
                return;
            default:
                throw new IllegalStateException("unexpected EQ edit phase");
        }
    }

    private void saveEqEditBaseline(byte[] raw) throws IOException {
        try {
            eqEditHistory().save(eqEditTargetIdentity, raw);
        } catch (UnsupportedOperationException ex) {
            throw new IOException("snapshot storage does not support atomic publication", ex);
        }
        eqCopyTxOriginal = raw.clone();
    }

    private void eqEditVerifyWrite(byte[] raw, boolean restoring) throws IOException {
        switch (QcyEqEdit.readback(raw, eqCopyTxOriginal, eqCopyTxDesired)) {
            case EXACT:
                eqCopyTxState = restoring ? "restored" : "applied";
                eqCopyTxVerified = true;
                publish();
                break;
            case UNCHANGED:
                eqCopyTxState = restoring ? "not_restored" : "not_applied";
                if (isCatalogTx()) eqCopyTxError = "readback still equals the saved baseline";
                eqCopyTxVerified = false;
                publish();
                break;
            case PARTIAL:
                byte[] saved = eqEditHistory().rollbackBaseline(eqEditTargetIdentity, eqCopyTxOriginal);
                if (isCatalogTx()) {
                    eqCatalogPartialSha = eqCopyTxReadbackHash;
                    eqCopyTxReadbackHash = null;
                }
                eqCopyTxVerified = false;
                eqCopyTxSend("rollback_queued", saved);
                break;
            case FOREIGN:
                eqCopyTxVerified = false;
                eqCopyTxFail(restoring ? "restore_unverified" : "copy_unverified",
                        "readback contains bytes outside the approved baseline and candidate");
                break;
        }
    }

    private void eqCopyTxRead(String phase) {
        if (!eqCopyTxGuard()) {
            eqCopyTxFail("guard_changed", "MAC/firmware/MTU changed; no further writes");
            return;
        }
        eqCopyTxState = phase;
        eqCopyTxReadSerial = nextSerial();
        final int requestSerial = eqCopyTxReadSerial;
        final long token = ++eqCopyTxToken;
        byte[] request = QcyProtocol.request(QcyProtocol.ITEM_EQ, true, requestSerial);
        if (strictEqTx()) eqStrictReadPacket = request;
        queue(request);
        publish();
        handler.postDelayed(() -> {
            if (stopped || !ready || token != eqCopyTxToken || eqCopyTxReadSerial != requestSerial
                    || !phase.equals(eqCopyTxState)) return;
            String state = phase.startsWith("checking") ? "baseline_timeout"
                    : phase.equals("verifying_rollback") ? "rollback_unverified"
                    : phase.equals("verifying_restore") ? "restore_unverified" : "copy_unverified";
            eqCopyTxFail(state, "no matching EQ readback; never blindly retry or rollback");
        }, 6000);
    }

    private void eqCopyTxSend(String phase, byte[] raw) {
        if (!eqCopyTxGuard()) {
            eqCopyTxFail("guard_changed", "MAC/firmware/MTU changed; write not sent");
            return;
        }
        try {
            QcyEqCopy.requireCustom59(raw);
            if (QcyProtocol.u(raw[0]) != eqCopyTxPreset)
                throw new IllegalArgumentException("unexpected custom preset slot");
        } catch (IllegalArgumentException ex) {
            eqCopyTxFail("write_rejected", ex.getMessage());
            return;
        }
        eqCopyTxState = phase;
        eqCopyTxBleAccepted = false;
        eqCopyTxAckStatus = null;
        eqCopyTxWriteSerial = nextSerial();
        byte[] packet = QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(raw), true, eqCopyTxWriteSerial);
        if (strictEqTx()) eqStrictWriteBaseline = lastEqRaw;
        eqCopyTxPendingPacket = packet;
        final long token = ++eqCopyTxToken;
        queue(packet);
        publish();
        // The global writer may retry a busy GATT call. Remove a still-queued
        // packet on deadline so an old write cannot execute minutes later.
        handler.postDelayed(() -> {
            if (stopped || token != eqCopyTxToken || !phase.equals(eqCopyTxState)
                    || eqCopyTxPendingPacket != packet) return;
            toWrite.remove(packet);
            eqCopyTxPendingPacket = null;
            eqCopyTxFail("tx_not_accepted", "Android never accepted EQ GATT write; no automatic retry");
        }, 5000);
    }

    /** Called only after Android's GATT API accepted the exact queued packet. */
    private void eqCopyTxOnGattAccepted(byte[] packet) {
        if (packet == null || packet != eqCopyTxPendingPacket || !copyTransferActive()) return;
        final String phase = eqCopyTxState;
        eqCopyTxPendingPacket = null;
        eqStrictWriteBaseline = null;
        eqCopyTxBleAccepted = true;
        final long token = ++eqCopyTxToken;
        publish();
        handler.postDelayed(() -> {
            if (stopped || !ready || token != eqCopyTxToken || !phase.equals(eqCopyTxState)) return;
            String verifyPhase = phase.equals("copy_queued") ? "verifying_copy"
                    : phase.equals("rollback_queued") ? "verifying_rollback" : "verifying_restore";
            eqCopyTxRead(verifyPhase);
        }, 1500);
    }

    private void eqCopyTxOnRead(int serialNumber, byte[] raw) {
        if (raw == null || !ready || serialNumber != eqCopyTxReadSerial) return;
        final String phase = eqCopyTxState;
        eqCopyTxReadSerial = -1;
        clearStrictEqReadPacket();
        if (strictEqTx()) eqCopyTxWriteSerial = -1;
        ++eqCopyTxToken;
        if (!eqCopyTxGuard()) {
            eqCopyTxFail("guard_changed", "wrong target or firmware during EQ read");
            return;
        }
        eqCopyTxReadbackHash = QcyProtocol.sha256Hex(raw);
        if (isCatalogTx() && phase.startsWith("verifying")
                && !Integer.valueOf(0).equals(eqCopyTxAckStatus)) {
            eqCopyTxFail("verifying_rollback".equals(phase) ? "rollback_unverified" : "copy_unverified",
                    "missing or unsuccessful write ACK; no further writes");
            return;
        }
        try {
            if (isEditTx() && !"verifying_rollback".equals(phase)) {
                eqEditOnRead(phase, raw);
            } else if ("checking_tune_prepare".equals(phase)) {
                eqTune.prepare(raw, eqTuneBackup());
                eqCopyTxState = "prepared";
                publish();
            } else if ("checking_apply".equals(phase)) {
                if (isTuneTx()) {
                    QcyEqTune.verifyApplyBaseline(raw, QcyEqTune.loadBackup(eqTuneBackup()));
                } else {
                    byte[] saved = eqCopyStoredOriginal(eqCopyTxPreset);
                    QcyEqCopy.verifyApply(eqCopyPlan, eqCopyTxTargetMac, pairedClassicAddress,
                            eqCopyTxExpectedHash, eqCopyTxCandidateHash, raw, saved);
                }
                eqCopyTxSend("copy_queued", eqCopyTxDesired);
            } else if ("checking_restore".equals(phase)) {
                byte[] saved;
                if (isTuneTx()) {
                    saved = QcyEqTune.loadBackup(eqTuneBackup());
                    QcyEqTune.verifyRestore(eqCopyTxExpectedHash, raw, saved);
                } else {
                    saved = eqCopyStoredOriginal(eqCopyTxPreset);
                    QcyEqCopy.verifyManualRestore(eqCopyTxTargetMac, pairedClassicAddress,
                            eqCopyTxPreset, eqCopyTxExpectedHash, eqCopyTxBackupHashExpected, raw, saved);
                }
                if (Arrays.equals(raw, saved)) {
                    eqCopyTxState = "already_restored";
                    eqCopyTxVerified = true;
                    publish();
                } else {
                    eqCopyTxSend("restore_queued", saved);
                }
            } else if ("verifying_copy".equals(phase)) {
                if (Arrays.equals(raw, eqCopyTxDesired)) {
                    eqCopyTxState = "applied";
                    eqCopyTxVerified = true;
                    publish();
                } else if (Arrays.equals(raw, eqCopyTxOriginal)) {
                    eqCopyTxState = "not_applied";
                    eqCopyTxVerified = false;
                    publish();
                } else {
                    // A readback mismatch may be a partial change. Roll back once,
                    // but only with proven matching slot, types and target MAC.
                    if (isTuneTx()) {
                        QcyEqTune.applyReadback(raw);
                        QcyEqTune.requireBaseline(QcyEqTune.loadBackup(eqTuneBackup()));
                    }
                    QcyEqCopy.verifyAutomaticRollback(eqCopyTxTargetMac, pairedClassicAddress,
                            raw, eqCopyTxOriginal);
                    eqCopyTxVerified = false;
                    eqCopyTxSend("rollback_queued", eqCopyTxOriginal);
                }
            } else if ("verifying_rollback".equals(phase)) {
                eqCopyTxVerified = Arrays.equals(raw, eqCopyTxOriginal);
                eqCopyTxState = eqCopyTxVerified ? "rolled_back" : "rollback_unverified";
                if (!eqCopyTxVerified) eqCopyTxError = "rollback readback mismatch; saved backup retained";
                publish();
            } else if ("verifying_restore".equals(phase)) {
                eqCopyTxVerified = Arrays.equals(raw, eqCopyTxDesired);
                eqCopyTxState = eqCopyTxVerified ? "restored" : "restore_unverified";
                if (!eqCopyTxVerified) eqCopyTxError = "restore readback mismatch; saved backup retained";
                publish();
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            String state = isEditTx() && ex instanceof IOException ? "backup_io_error"
                    : isEditTx() && ex.getMessage() != null && ex.getMessage().startsWith("backup_") ? "backup_rejected"
                    : "checking_apply".equals(phase) ? "baseline_mismatch"
                    : "checking_catalog".equals(phase) ? "activation_rejected"
                    : "checking_restore".equals(phase) ? "restore_rejected"
                    : ("checking_tune_prepare".equals(phase) || "checking_edit_prepare".equals(phase)) ? "prepare_rejected"
                    : "verifying_restore".equals(phase) ? "restore_unverified" : "copy_unverified";
            eqCopyTxFail(state, ex.getMessage() + "; no further writes");
        }
    }

    private String eqBackupKey() {
        if (pairedClassicAddress == null || lastDeviceInfo == null ||
                lastDeviceInfo.versionCode == null || lastDeviceInfo.vid == null || lastDeviceInfo.pid == null)
            return null;
        // A snapshot must never be restored to a different paired device / firmware build.
        return "eq." + pairedClassicAddress + "." + lastDeviceInfo.versionCode
                + "." + lastDeviceInfo.vid + "." + lastDeviceInfo.pid;
    }

    private boolean eqWriteGuard() {
        return ready && QcyProtocol.isJieli(vendorId) && negotiatedMtu >= EQ_WRITE_MIN_MTU
                && !eqChannels.busy() && eqCopyReadSerial < 0
                && lastDeviceInfo != null && lastDeviceInfo.versionCode != null
                && lastDeviceInfo.versionCode == 0x2007
                && lastDeviceInfo.vid != null && lastDeviceInfo.vid == 0x1C52
                && lastDeviceInfo.pid != null && lastDeviceInfo.pid == 0x8076
                && eqBackupKey() != null;
    }

    private byte[] storedEqBackup() {
        String key = eqBackupKey();
        if (key == null) return null;
        String saved = context.getSharedPreferences(EQ_BACKUP_PREF, Context.MODE_PRIVATE)
                .getString(key,null);
        if (saved == null) return null;
        try {
            byte[] raw = QcyProtocol.fromHex(saved);
            QcyProtocol.EqState eq = QcyProtocol.decodeEq(raw);
            // Never restore the 52-byte Rock (preset 4) capture through this path.
            return eq != null && eq.presetIndex == 1
                    && ((raw.length == 87 && eq.filters.size() == 12)
                        || (raw.length == 52 && eq.filters.size() == 7)) ? raw : null;
        } catch (IllegalArgumentException ex) { return null; }
    }

    private boolean eqProbeBusy() {
        return eqProbeState.equals("baseline_pending") || eqProbeState.equals("write_sent")
                || eqProbeState.equals("verify_changed") || eqProbeState.equals("restoring")
                || eqProbeState.equals("verify_restored");
    }

    private boolean eqSetBusy() {
        return eqSetState.equals("baseline_pending") || eqSetState.equals("write_sent")
                || eqSetState.equals("verify_changed") || eqSetState.equals("restoring")
                || eqSetState.equals("verify_restored");
    }

    /** Change one validated field in one band, only after reading a matching fresh baseline. */
    public boolean setEq(int band, String field, int value, String expectedHash) {
        if (eqProbeBusy() || eqSetBusy() || ancTargetActive()) {
            failure("SET_EQ rejected: another EQ or ANC transaction is active");
            return false;
        }
        eqSetChangeVerified = null;
        if (!eqWriteGuard()) {
            eqSetState = "guard_rejected";
            failure("SET_EQ requires ready A30 V_2.0.0.7 VID 1C52/PID 8076, MTU >=101 and paired identity");
            return false;
        }
        try {
            QcyProtocol.validateEqEdit(band,field,value);
        } catch (IllegalArgumentException ex) {
            eqSetState = "invalid_parameters";
            failure("SET_EQ rejected: " + ex.getMessage());
            return false;
        }
        if (expectedHash == null || !expectedHash.matches("[0-9a-fA-F]{64}")) {
            eqSetState = "invalid_hash";
            failure("SET_EQ requires 64-character SHA-256 of current EQ snapshot");
            return false;
        }
        eqSetExpectedHash = expectedHash.toLowerCase(java.util.Locale.ROOT);
        eqSetSource = null;
        eqSetTargetMac = null;
        eqSetBand = band;
        eqSetField = field;
        eqSetValue = value;
        eqSetOriginal = null;
        eqSetCandidate = null;
        eqSetChangeVerified = null;
        Log.i(QcyApi.TAG, "SET_EQ fresh baseline requested; no write yet");
        eqSetRead("baseline_pending");
        return true;
    }

    /** A single explicit 52-byte write that copies the seven common EQ parameters.
     * The first source snapshot is checked against its hash and never transmitted whole. */
    public boolean matchEqFirst(String targetMac, String expectedHash, String sourceHash, String sourceHex) {
        if (eqProbeBusy() || eqSetBusy() || ancTargetActive()) {
            failure("MATCH_EQ_FIRST rejected: another EQ or ANC transaction is active");
            return false;
        }
        if (!eqWriteGuard()) {
            eqSetState = "guard_rejected";
            failure("MATCH_EQ_FIRST requires ready A30 V_2.0.0.7 VID 1C52/PID 8076 and MTU >=101");
            return false;
        }
        if (targetMac == null || pairedClassicAddress == null
                || !pairedClassicAddress.equalsIgnoreCase(targetMac)) {
            eqSetState = "wrong_device";
            failure("MATCH_EQ_FIRST rejected: connected MAC differs from explicitly requested target");
            return false;
        }
        if (expectedHash == null || !expectedHash.matches("[0-9a-fA-F]{64}")
                || sourceHash == null || !sourceHash.matches("[0-9a-fA-F]{64}")) {
            eqSetState = "invalid_hash";
            failure("MATCH_EQ_FIRST requires source and target SHA-256 hashes");
            return false;
        }
        byte[] source;
        try {
            source = QcyProtocol.fromHex(sourceHex);
            QcyProtocol.EqState src = QcyProtocol.decodeEq(source);
            if (source.length != 87 || src == null || src.presetIndex != 1
                    || !QcyProtocol.sha256Hex(source).equalsIgnoreCase(sourceHash))
                throw new IllegalArgumentException("source snapshot/hash mismatch");
        } catch (IllegalArgumentException ex) {
            eqSetState = "invalid_source";
            failure("MATCH_EQ_FIRST rejected: " + ex.getMessage());
            return false;
        }
        eqSetSource = Arrays.copyOf(source,source.length);
        eqSetTargetMac = pairedClassicAddress;
        eqSetExpectedHash = expectedHash.toLowerCase(java.util.Locale.ROOT);
        eqSetOriginal = null;
        eqSetCandidate = null;
        eqSetChangeVerified = null;
        Log.i(QcyApi.TAG,"MATCH_EQ_FIRST reading fresh 52-byte Default; no write yet");
        eqSetRead("baseline_pending");
        return true;
    }

    private void eqSetRead(String state) {
        eqSetState = state;
        eqSetReadSerial = nextSerial();
        final long token = ++eqSetToken;
        final int serialNumber = eqSetReadSerial;
        queue(QcyProtocol.request(QcyProtocol.ITEM_EQ,true,serialNumber));
        publish();
        handler.postDelayed(() -> {
            if (stopped || !ready || token != eqSetToken || eqSetReadSerial != serialNumber
                    || !eqSetState.equals(state)) return;
            eqSetReadSerial = -1;
            if ("verify_changed".equals(state)) {
                eqSetChangeVerified = false;
                Log.w(QcyApi.TAG,"SET_EQ readback timed out; trying immediate rollback");
                eqSetRollback();
            } else if ("verify_restored".equals(state)) {
                eqSetState = "rollback_unverified";
                Log.e(QcyApi.TAG,"SET_EQ rollback readback timed out; persistent backup retained");
                publish();
            } else {
                eqSetState = "baseline_timeout";
                Log.w(QcyApi.TAG,"SET_EQ baseline timed out; no write performed");
                publish();
            }
        },6000);
    }

    private void eqSetRollback() {
        if (!eqWriteGuard() || eqSetOriginal == null || QcyProtocol.decodeEq(eqSetOriginal) == null) {
            eqSetState = "rollback_blocked";
            Log.e(QcyApi.TAG,"SET_EQ rollback blocked; original persistent backup remains available");
            publish();
            return;
        }
        eqSetState = "restoring";
        eqSetReadSerial = -1;
        ++eqSetToken;
        queue(QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(eqSetOriginal),true,nextSerial()));
        Log.w(QcyApi.TAG,"SET_EQ original transaction baseline sent for rollback");
        publish();
        handler.postDelayed(() -> {
            if (!stopped && ready && "restoring".equals(eqSetState)) eqSetRead("verify_restored");
        },1500);
    }

    private void eqSetOnRead(int serialNumber, byte[] raw) {
        if (!ready || raw == null || serialNumber != eqSetReadSerial) return;
        final String phase = eqSetState;
        if (!phase.equals("baseline_pending") && !phase.equals("verify_changed")
                && !phase.equals("verify_restored")) return;
        eqSetReadSerial = -1;
        ++eqSetToken;
        if ("baseline_pending".equals(phase)) {
            QcyProtocol.EqState current = QcyProtocol.decodeEq(raw);
            boolean matchingFirst = eqSetSource != null;
            if (!eqWriteGuard() || current == null || current.presetIndex != 1
                    || !QcyProtocol.sha256Hex(raw).equals(eqSetExpectedHash)
                    || (matchingFirst && (raw.length != 52 || pairedClassicAddress == null
                        || !pairedClassicAddress.equalsIgnoreCase(eqSetTargetMac)))) {
                eqSetState = "baseline_mismatch";
                Log.w(QcyApi.TAG,"SET_EQ fresh EQ differs from expected hash/preset or device identity; no write");
                publish(); return;
            }
            byte[] candidate;
            try { candidate = matchingFirst ? QcyProtocol.matchSevenEqParameters(raw,eqSetSource)
                    : QcyProtocol.eqEditFilter(raw,eqSetBand,eqSetField,eqSetValue); }
            catch (IllegalArgumentException ex) {
                eqSetState = "unsupported_eq";
                Log.w(QcyApi.TAG,"SET_EQ unsupported EQ layout; no write");
                publish(); return;
            }
            if (Arrays.equals(candidate,raw)) {
                eqSetState = "no_change";
                Log.i(QcyApi.TAG,"SET_EQ requested field is already set; no write needed");
                publish(); return;
            }
            String key = eqBackupKey();
            if (key == null) {
                eqSetState = "backup_failed";
                Log.e(QcyApi.TAG,"SET_EQ backup identity missing; no write");
                publish(); return;
            }
            android.content.SharedPreferences preferences = context.getSharedPreferences(EQ_BACKUP_PREF,Context.MODE_PRIVATE);
            if (preferences.contains(key)) {
                if (storedEqBackup() == null || (matchingFirst && !Arrays.equals(storedEqBackup(),raw))) {
                    eqSetState = "backup_invalid";
                    Log.e(QcyApi.TAG,"SET_EQ saved backup invalid; refusing to overwrite it");
                    publish(); return;
                }
            } else if (!preferences.edit().putString(key,QcyProtocol.hex(raw)).commit()) {
                eqSetState = "backup_failed";
                Log.e(QcyApi.TAG,"SET_EQ persistent backup could not be saved; no write");
                publish(); return;
            }
            eqSetOriginal = Arrays.copyOf(raw,raw.length);
            eqSetCandidate = candidate;
            eqSetState = "write_sent";
            queue(QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(candidate),true,nextSerial()));
            if (matchingFirst) Log.i(QcyApi.TAG,"MATCH_EQ_FIRST seven bands sent (target types retained); awaiting readback");
            else Log.i(QcyApi.TAG,"SET_EQ band="+eqSetBand+" field="+eqSetField
                    +" value="+eqSetValue+" sent; awaiting readback");
            publish();
            handler.postDelayed(() -> {
                if (!stopped && ready && "write_sent".equals(eqSetState)) eqSetRead("verify_changed");
            },1500);
        } else if ("verify_changed".equals(phase)) {
            boolean verified = Arrays.equals(raw,eqSetCandidate);
            eqSetChangeVerified = verified;
            if (verified) {
                eqSetState = "applied";
                Log.i(QcyApi.TAG,"SET_EQ change VERIFIED by fresh readback");
                publish();
            } else {
                Log.w(QcyApi.TAG,"SET_EQ readback mismatch; restoring previous EQ");
                eqSetRollback();
            }
        } else {
            boolean match = Arrays.equals(raw,eqSetOriginal);
            eqSetState = match ? "rolled_back" : "rollback_mismatch";
            Log.i(QcyApi.TAG,"SET_EQ rollback " + (match ? "VERIFIED" : "MISMATCH; backup retained"));
            publish();
        }
    }

    /** One-off reversible protocol test; NO writes unless manually requested. */
    public boolean probeEq(String expectedHash) {
        if (!eqWriteGuard()) {
            failure("EQ_PROBE rejected: require ready A30 FW V_2.0.0.7, VID 1C52/PID 8076, MTU >=101 and paired identity");
            return false;
        }
        if (eqProbeBusy() || eqSetBusy() || ancTargetActive()) {
            failure("EQ_PROBE rejected: another EQ or ANC transaction is active"); return false;
        }
        if (expectedHash == null || !expectedHash.matches("[0-9a-fA-F]{64}")) {
            failure("EQ_PROBE requires the SHA-256 of a previously exported EQ snapshot");
            return false;
        }
        eqProbeExpectedHash = expectedHash.toLowerCase(java.util.Locale.ROOT);
        eqProbeOriginal = null;
        eqProbeCandidate = null;
        eqProbeChangeVerified = null;
        Log.i(QcyApi.TAG, "EQ_PROBE: requesting fresh baseline, no write yet");
        eqProbeRead("baseline_pending");
        return true;
    }

    /** Restore only a saved EQ snapshot for this exact bonded A30 and firmware. */
    public boolean restoreEqBackup() {
        if (!eqWriteGuard()) { failure("EQ_RESTORE rejected: device identity, firmware or MTU not verified"); return false; }
        if (eqProbeBusy() || eqSetBusy() || ancTargetActive()) {
            failure("EQ_RESTORE rejected: another EQ or ANC transaction is active"); return false;
        }
        byte[] backup = storedEqBackup();
        if (backup == null) { failure("EQ_RESTORE rejected: no valid backup for this A30 and firmware"); return false; }
        eqProbeOriginal = backup;
        eqProbeCandidate = null;
        Log.i(QcyApi.TAG, "EQ_RESTORE manual request: using saved device-specific backup");
        eqProbeRestore();
        return true;
    }

    private void eqProbeRead(String state) {
        eqProbeState = state;
        eqProbeReadSerial = nextSerial();
        final long token = ++eqProbeToken;
        final int requestedSerial = eqProbeReadSerial;
        queue(QcyProtocol.request(QcyProtocol.ITEM_EQ,true,requestedSerial));
        publish();
        handler.postDelayed(() -> {
            if (stopped || !ready || token != eqProbeToken ||
                    requestedSerial != eqProbeReadSerial || !eqProbeState.equals(state)) return;
            eqProbeReadSerial = -1;
            if ("verify_changed".equals(state)) {
                Log.w(QcyApi.TAG,"EQ_PROBE changed-state read timed out; restoring backup");
                eqProbeRestore();
            } else if ("verify_restored".equals(state)) {
                eqProbeState = "restore_unverified";
                Log.e(QcyApi.TAG,"EQ_PROBE restore read timed out; backup retained for manual restore");
                publish();
            } else {
                eqProbeState = "baseline_timeout";
                Log.w(QcyApi.TAG,"EQ_PROBE baseline read timed out; no EQ write performed");
                publish();
            }
        },6000);
    }

    private void eqProbeRestore() {
        byte[] backup = storedEqBackup();
        if (!eqWriteGuard() || backup == null) {
            eqProbeState = "restore_blocked";
            Log.e(QcyApi.TAG,"EQ_PROBE cannot restore automatically; preserved backup requires manual inspection");
            publish();
            return;
        }
        eqProbeOriginal = backup;
        eqProbeState = "restoring";
        eqProbeReadSerial = -1;
        ++eqProbeToken;
        queue(QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(backup),true,nextSerial()));
        Log.i(QcyApi.TAG,"EQ_PROBE restore sent; verifying readback");
        publish();
        handler.postDelayed(() -> {
            if (!stopped && ready && "restoring".equals(eqProbeState)) eqProbeRead("verify_restored");
        },1500);
    }

    private void eqProbeOnRead(int serial, byte[] raw) {
        if (serial != eqProbeReadSerial || !ready || raw == null) return;
        final String phase = eqProbeState;
        if (!phase.equals("baseline_pending") && !phase.equals("verify_changed")
                && !phase.equals("verify_restored")) return;
        eqProbeReadSerial = -1;
        ++eqProbeToken;
        if ("baseline_pending".equals(phase)) {
            QcyProtocol.EqState snapshot = QcyProtocol.decodeEq(raw);
            if (snapshot == null || !QcyProtocol.sha256Hex(raw).equals(eqProbeExpectedHash)) {
                eqProbeState = "baseline_mismatch";
                Log.w(QcyApi.TAG,"EQ_PROBE current EQ differs from approved backup; no write performed");
                publish(); return;
            }
            byte[] candidate;
            try { candidate = QcyProtocol.eqProbeCandidate(raw); }
            catch (IllegalArgumentException ex) {
                eqProbeState="unsupported_eq"; publish(); return;
            }
            String key = eqBackupKey();
            if (key == null) {
                eqProbeState="backup_failed";
                Log.e(QcyApi.TAG,"EQ_PROBE backup identity missing; no EQ write");
                publish(); return;
            }
            android.content.SharedPreferences preferences = context.getSharedPreferences(EQ_BACKUP_PREF,Context.MODE_PRIVATE);
            byte[] saved = storedEqBackup();
            if (preferences.contains(key) && (saved == null || !Arrays.equals(saved,raw))) {
                eqProbeState="baseline_differs_from_backup";
                Log.w(QcyApi.TAG,"EQ_PROBE existing backup differs; v7 probe disabled for modified EQ");
                publish(); return;
            }
            if (saved == null && !preferences.edit().putString(key,QcyProtocol.hex(raw)).commit()) {
                eqProbeState="backup_failed";
                Log.e(QcyApi.TAG,"EQ_PROBE persistent backup failed; no EQ write performed");
                publish(); return;
            }
            eqProbeOriginal = Arrays.copyOf(raw,raw.length);
            eqProbeCandidate = candidate;
            eqProbeState = "write_sent";
            queue(QcyProtocol.eqWritePreview(snapshotWithEq(candidate),true,nextSerial()));
            Log.i(QcyApi.TAG,"EQ_PROBE temporary +1.00 dB change sent; persistent backup saved");
            publish();
            handler.postDelayed(() -> {
                if (!stopped && ready && "write_sent".equals(eqProbeState)) eqProbeRead("verify_changed");
            },1500);
        } else if ("verify_changed".equals(phase)) {
            boolean matched = Arrays.equals(raw,eqProbeCandidate);
            eqProbeChangeVerified = matched;
            Log.i(QcyApi.TAG,"EQ_PROBE temporary readback " + (matched ? "MATCH" : "MISMATCH")
                    + "; restoring original EQ");
            eqProbeRestore();
        } else {
            boolean matched = Arrays.equals(raw,eqProbeOriginal);
            eqProbeState = matched ? "restored" : "restore_mismatch";
            Log.i(QcyApi.TAG,"EQ_PROBE final restore " + (matched ? "VERIFIED" : "MISMATCH; backup retained"));
            publish();
        }
    }

    private static QcyProtocol.EqState snapshotWithEq(byte[] raw) {
        QcyProtocol.EqState state = QcyProtocol.decodeEq(raw);
        if (state == null) throw new IllegalArgumentException("invalid EQ data");
        return state;
    }

    private boolean ancTargetActive() {
        return ancTarget != null && ("waiting".equals(ancTargetState)
                || "reading".equals(ancTargetState) || "writing".equals(ancTargetState)
                || "verifying".equals(ancTargetState));
    }

    private boolean ancTargetWaiting() {
        return ancTarget != null && "waiting".equals(ancTargetState);
    }

    private boolean ancTargetMatchesCurrent() {
        return ancTarget != null && connected && ready && gatt != null
                && ancTarget.isFor(pairedClassicAddress) && ancTarget.isFor(deviceIdentity.mac())
                && QcyProtocol.isJieli(vendorId);
    }

    private void ancTargetFinish(String state, Boolean verified, String detail) {
        ancTargetState = state;
        ancTargetVerified = verified;
        ancTargetReadSerial = ancTargetWriteSerial = ancTargetVerifySerial = -1;
        if (Boolean.TRUE.equals(verified)) {
            lastError = "";
            Log.i(QcyApi.TAG, "ANC_TARGET " + state + " mac=" + ancTarget.mac + " " + detail);
        } else {
            lastError = "ANC_TARGET " + state + ": " + detail;
            QcyApi.error(context, lastError);
            Log.w(QcyApi.TAG, lastError);
        }
        publish();
    }

    /** Selects a bonded A30 by classic MAC, waits for BLE ready, reads before writing,
     * then performs one write and verifies a fresh ANC readback. No persistent replay.
     */
    public boolean setAncForDevice(String mac, String mode, String scene, int strength) {
        QcyAncTargetRequest request;
        try { request = new QcyAncTargetRequest(mac, mode, scene, strength); }
        catch (IllegalArgumentException ex) { failure("ANC_TARGET rejected: " + ex.getMessage()); return false; }
        if (stopped || !permissions() || pairedAddress(new String[]{request.mac}) == null) {
            failure("ANC_TARGET rejected: target is not a bonded MeloBuds A30 or Bluetooth permission missing");
            return false;
        }
        if (aiOffPhase != AI_IDLE || switchBusy() || eqSetBusy() || eqProbeBusy()
                || "writing".equals(ancTargetState) || "verifying".equals(ancTargetState)) {
            failure("ANC_TARGET rejected: another write/verification is in progress");
            return false;
        }
        final long token = ++ancTargetToken;
        ancTarget = request;
        ancTargetState = "waiting";
        ancTargetVerified = null;
        ancTargetReadSerial = ancTargetWriteSerial = ancTargetVerifySerial = -1;
        lastError = "";
        Log.i(QcyApi.TAG, "ANC_TARGET waiting mac=" + request.mac + " mode=" + request.mode
                + " scene=" + request.scene + " strength=" + request.strength);
        publish();
        handler.postDelayed(() -> {
            if (!stopped && token == ancTargetToken && ancTargetActive()) {
                ancTargetFinish("expired", null, "target did not complete within 90 seconds");
            }
        }, ANC_TARGET_TTL_MS);
        // If the service happens to own a different A30, release *only* that BLE
        // session. It cannot accidentally send this request to the wrong pair.
        if (gatt != null && !request.isFor(pairedClassicAddress)) {
            Log.i(QcyApi.TAG, "ANC_TARGET switching BLE to " + request.mac);
            disconnect("ANC_TARGET switch to requested paired device");
            cancelRetry();
            start();
        } else if (ancTargetMatchesCurrent()) {
            ancTargetOnReady();
        } else if (gatt == null) {
            start();
        }
        return true;
    }

    private void ancTargetOnReady() {
        if (!ancTargetWaiting()) return;
        if (!ancTargetMatchesCurrent()) return;
        if (aiOffPhase != AI_IDLE) {
            ancTargetFinish("busy", false, "AI_OFF started before ANC_TARGET read");
            return;
        }
        final long token = ancTargetToken;
        ancTargetState = "reading";
        final int readSerial = nextSerial();
        ancTargetReadSerial = readSerial;
        publish();
        queue(QcyProtocol.request(QcyProtocol.ITEM_ANC, true, readSerial));
        handler.postDelayed(() -> {
            if (!stopped && token == ancTargetToken && "reading".equals(ancTargetState)
                    && ancTargetReadSerial == readSerial)
                ancTargetFinish("read_timeout", false, "fresh ANC read did not arrive");
        }, ANC_TARGET_READ_TIMEOUT_MS);
    }

    private void ancTargetOnRead(int serialNumber, byte[] raw) {
        if (!ancTargetMatchesCurrent()) return;
        if ("reading".equals(ancTargetState) && serialNumber == ancTargetReadSerial) {
            ancTargetReadSerial = -1;
            if (raw == null || raw.length < 3) {
                ancTargetFinish("invalid_read", false, "ANC response too short");
                return;
            }
            if (ancTarget.matchesReadback(raw)) {
                ancTargetFinish("already_set", true, "fresh ANC read already matches");
                return;
            }
            ancTargetState = "writing";
            final long token = ancTargetToken;
            ancTargetWriteSerial = nextSerial();
            publish();
            queue(QcyProtocol.packet(QcyProtocol.ITEM_ANC, true, ancTargetWriteSerial, ancTarget.payload));
            // No additional write is attempted after this point, including reconnects.
            handler.postDelayed(() -> {
                if (stopped || token != ancTargetToken || !"writing".equals(ancTargetState)) return;
                if (!ancTargetMatchesCurrent()) {
                    ancTargetFinish("unverified", null, "connection changed after ANC write");
                    return;
                }
                ancTargetState = "verifying";
                final int verifySerial = nextSerial();
                ancTargetVerifySerial = verifySerial;
                publish();
                queue(QcyProtocol.request(QcyProtocol.ITEM_ANC, true, verifySerial));
                handler.postDelayed(() -> {
                    if (!stopped && token == ancTargetToken && "verifying".equals(ancTargetState)
                            && ancTargetVerifySerial == verifySerial)
                        ancTargetFinish("verify_timeout", null, "no ANC readback after write");
                }, ANC_TARGET_READ_TIMEOUT_MS);
            }, 1000);
        } else if ("verifying".equals(ancTargetState) && serialNumber == ancTargetVerifySerial) {
            boolean matched = ancTarget.matchesReadback(raw);
            ancTargetFinish(matched ? "applied" : "mismatch", matched,
                    matched ? "fresh readback matches" : "ANC readback differs");
        }
    }

    public boolean setAnc(String mode, String scene, int strength) {
        if (ancTargetActive()) { failure("SET_ANC rejected: ANC_TARGET is pending"); return false; }
        if (aiOffPhase != AI_IDLE) { failure("SET_ANC rejected: AI_OFF in progress"); return false; }
        if (!ready) { failure("SET_ANC rejected: A30 not connected/ready"); return false; }
        try {
            byte[] val = QcyProtocol.anc(mode, scene, strength);
            queue(QcyProtocol.packet(QcyProtocol.ITEM_ANC, true, nextSerial(), val));
            handler.postDelayed(() -> {
                if (ready) queue(QcyProtocol.request(QcyProtocol.ITEM_ANC, true, nextSerial()));
            }, 1000);
            return true;
        } catch (IllegalArgumentException ex) { failure("SET_ANC: " + ex.getMessage()); return false; }
    }

    public boolean setSwitch(String name, boolean enable) {
        if (ancTargetActive()) { failure("SET_SWITCH rejected: ANC_TARGET is pending"); return false; }
        if (aiOffPhase != AI_IDLE) { failure("SET_SWITCH rejected: AI_OFF in progress"); return false; }
        if (!ready) { failure("SET_SWITCH rejected: A30 not connected/ready"); return false; }
        if (name == null) { failure("SET_SWITCH missing name"); return false; }
        int item;
        switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "ldac": item = QcyProtocol.ITEM_LDAC; break;
            case "multipoint": item = QcyProtocol.ITEM_MULTIPOINT; break;
            case "wind_detection": item = QcyProtocol.ITEM_WIND; break;
            case "dynamic_eq": item = QcyProtocol.ITEM_DYNAMIC_EQ; break;
            case "sleep_mode": item = QcyProtocol.ITEM_SLEEP; break;
            default: failure("SET_SWITCH unknown/unsupported: " + name); return false;
        }
        if (switchBusy()) {
            failure("SET_SWITCH rejected: previous switch verification still pending");
            return false;
        }
        final long token = ++switchWriteToken;
        switchReconnectChecks = 0;
        switchWriteName = name.toLowerCase(java.util.Locale.ROOT);
        switchWriteDeviceMac = pairedClassicAddress;
        switchWriteIssuedMs = System.currentTimeMillis();
        switchWriteRequested = enable;
        switchWriteVerified = null;
        switchWriteBleAccepted = null;
        switchWriteAckStatus = null;
        switchWriteReadbackRaw = null;
        switchWriteItem = item;
        switchReadSerial = -1;
        switchWriteSerial = nextSerial();
        switchWriteState = "queued";
        queue(QcyProtocol.packet(item, true, switchWriteSerial, QcyProtocol.switchValue(item, enable)));
        publish();
        handler.postDelayed(() -> {
            if (token != switchWriteToken || !ready) return;
            switchReadSerial = nextSerial();
            switchWriteState = "read_pending";
            queue(QcyProtocol.request(item, true, switchReadSerial));
            publish();
            handler.postDelayed(() -> {
                if (token == switchWriteToken && "read_pending".equals(switchWriteState)) {
                    switchWriteState = "read_timeout";
                    publish();
                }
            }, 3000);
        }, 1000);
        return true;
    }

    private void verifyInterruptedSwitchAfterReconnect() {
        if (!ready || !connected || !"interrupted".equals(switchWriteState)
                || switchWriteItem < 0 || switchWriteRequested == null
                || !Boolean.TRUE.equals(switchWriteBleAccepted)
                || (switchWriteAckStatus != null && switchWriteAckStatus != 0)) return;
        if (switchReconnectChecks >= MAX_SWITCH_RECONNECT_CHECKS) {
            switchWriteState = "reconnect_check_limit";
            publish();
            return;
        }
        ++switchReconnectChecks;
        final long token = switchWriteToken;
        final int readSerial = nextSerial();
        switchReadSerial = readSerial;
        switchWriteState = "verifying_after_reconnect";
        // Only GET, never SET. This runs once per successful GATT reconnect.
        queue(QcyProtocol.request(switchWriteItem, true, readSerial));
        publish();
        handler.postDelayed(() -> {
            if (token == switchWriteToken && switchReadSerial == readSerial
                    && "verifying_after_reconnect".equals(switchWriteState)) {
                switchWriteState = "read_timeout_after_reconnect";
                switchReadSerial = -1;
                publish();
            }
        }, 5500);
    }

    private int nextSerial() { int value = serial; serial = (serial + 1) & 0xff; return value; }
    private void queue(byte[] packet) {
        if (!ready) return;
        toWrite.addLast(packet);
        scheduleWriter();
    }
    private void scheduleWriter() {
        if (writerScheduled || stopped) return;
        writerScheduled = true;
        handler.postDelayed(this::writeNext, 100);
    }
    @SuppressWarnings("deprecation")
    private void writeNext() {
        writerScheduled = false;
        if (!ready || gatt == null || writeCharacteristic == null || stopped) { toWrite.clear(); return; }
        byte[] packet = toWrite.pollFirst();
        if (packet == null) return;
        boolean strictWrite = strictEqTx() && packet == eqCopyTxPendingPacket;
        if (strictWrite && (!eqCopyTxGuard()
                || eqStrictWriteBaseline == null || !Arrays.equals(eqStrictWriteBaseline, lastEqRaw))) {
            eqCopyTxFail("guard_changed", "target identity or observed EQ changed before GATT write");
            if (!toWrite.isEmpty()) scheduleWriter();
            return;
        }
        if (strictWrite && isCatalogTx() && "copy_queued".equals(eqCopyTxState)) {
            // Catalog broadcasts and this writer share the main looper. No catalog
            // change can interleave between this check and the GATT call below.
            try {
                eqCatalog.requireCurrent(eqCatalogProfile);
            } catch (IOException | IllegalArgumentException ex) {
                eqCopyTxFail("activation_rejected",
                        ex instanceof IOException ? "catalog_storage_error" : ex.getMessage());
                if (!toWrite.isEmpty()) scheduleWriter();
                return;
            }
        }
        try {
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeCharacteristic(writeCharacteristic, packet,
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == android.bluetooth.BluetoothStatusCodes.SUCCESS;
            } else {
                writeCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                writeCharacteristic.setValue(packet);
                ok = gatt.writeCharacteristic(writeCharacteristic);
            }
            if (!ok) {
                if (strictWrite) {
                    eqCopyTxFail("tx_not_accepted", "Android refused the guarded EQ GATT write");
                    if (!toWrite.isEmpty()) scheduleWriter();
                    return;
                }
                Log.w(QcyApi.TAG, "GATT write busy; retrying after 250ms");
                toWrite.addFirst(packet);
                writerScheduled = true;
                handler.postDelayed(this::writeNext, 250);
                return;
            }
            if (packet.length >= 12 && QcyProtocol.u(packet[4]) == QcyProtocol.RCSP_CUSTOM
                    && QcyProtocol.u(packet[7]) == switchWriteSerial
                    && QcyProtocol.u(packet[8]) == switchWriteItem
                    && "queued".equals(switchWriteState)) {
                switchWriteBleAccepted = true; // Android accepted the GATT call, not a device ACK.
                switchWriteState = "sent";
                publish();
            }
            if (eqEdit.pending() != null && packet.length > 11
                    && QcyProtocol.u(packet[4]) == QcyProtocol.RCSP_CUSTOM
                    && QcyProtocol.u(packet[8]) == QcyProtocol.ITEM_EQ) {
                eqEdit.clear();
                markEqEditPlanInvalid("plan_invalidated");
                publish();
            }
            if (packet == eqStrictReadPacket) eqStrictReadPacket = null;
            Log.d(QcyApi.TAG, "TX " + QcyProtocol.hex(packet));
            eqCopyTxOnGattAccepted(packet);
        } catch (SecurityException ex) {
            failure("BLE write permission: " + ex.getMessage());
            return;
        }
        if (!toWrite.isEmpty()) scheduleWriter();
    }

    private void receive(byte[] data) {
        if (stopped) return;
        // Log parsed frames only. Raw GATT chunks may contain fragments of an
        // authentication key, including when target-info replies arrive late.
        for (QcyProtocol.Frame frame : parser.feed(data)) {
            Log.d(QcyApi.TAG, QcyProtocol.safeRxDiagnostic(frame));
            // Progress only on a matching RCSP reply, never on an optimistic cache.
            aiOffOnFrame(frame);
            if (frame.command && frame.wantsAnswer) {
                // Handle remote-generated RCSP commands as the original app does.
                queue(QcyProtocol.rcspAnswer(frame.opcode, frame.serial));
            }
            if (!frame.command && frame.opcode == QcyProtocol.RCSP_TARGET_INFO) {
                if (!deviceInfoPending || frame.serial != deviceInfoSerial) {
                    Log.w(QcyApi.TAG, "DEVICE_INFO late or unsolicited response ignored");
                    continue;
                }
                deviceInfoPending = false;
                deviceInfoSerial = -1;
                if (frame.status != 0) {
                    deviceInfoState = "error";
                    Log.w(QcyApi.TAG, "DEVICE_INFO RCSP error status=" + frame.status);
                } else {
                    lastDeviceInfo = QcyProtocol.decodeDeviceInfo(frame.payload);
                    deviceInfoState = lastDeviceInfo == null ? "invalid" : "ready";
                    if (lastDeviceInfo == null) {
                        Log.w(QcyApi.TAG, "DEVICE_INFO invalid or incomplete TLV response");
                    } else {
                        Log.i(QcyApi.TAG, "DEVICE_INFO " + lastDeviceInfo.diagnosticSummary());
                    }
                }
                publish();
                continue;
            }
            if (!frame.command && frame.opcode == QcyProtocol.RCSP_CUSTOM) {
                if (eqCopyTxWriteSerial >= 0 && frame.serial == eqCopyTxWriteSerial
                        && (!isCatalogTx() || Boolean.TRUE.equals(eqCopyTxBleAccepted))) {
                    eqCopyTxAckStatus = frame.status; // Observed ACK, not proof of EQ application.
                    if (isTuneTx() && frame.status != 0) {
                        eqCopyTxFail("write_unverified", "tune write returned a nonzero RCSP status");
                        continue;
                    }
                    publish();
                }
                if (frame.serial == switchWriteSerial && switchWriteItem >= 0) {
                    switchWriteAckStatus = frame.status; // May be null when device sends no write ACK.
                    publish();
                }
                if (frame.serial == switchReadSerial && frame.status != 0
                        && switchBusy()) {
                    switchWriteState = "verifying_after_reconnect".equals(switchWriteState)
                            ? "read_error_after_reconnect" : "read_error";
                    switchReadSerial = -1;
                    publish();
                }
            }
            if (!frame.command && frame.status != 0) {
                if (frame.opcode == QcyProtocol.RCSP_CUSTOM && frame.serial == eqReadSerial) {
                    eqReadState = "rcsp_error";
                    eqReadSerial = -1;
                    publish();
                }
                if (frame.opcode == QcyProtocol.RCSP_CUSTOM
                        && frame.serial == eqCapacitySerial) {
                    eqCapacitySerial = -1;
                    eqCapacityRcspStatus = frame.status;
                    eqCapacityState = "rcsp_error";
                    publish();
                }
                if (frame.opcode == QcyProtocol.RCSP_CUSTOM
                        && eqChannels.onError(frame.serial, frame.status)) {
                    Log.w(QcyApi.TAG, "EQ_CHANNEL rcsp_error serial=" + frame.serial
                            + " status=" + frame.status);
                    publish();
                }
                if (frame.opcode == QcyProtocol.RCSP_CUSTOM && frame.serial == eqCopyTxReadSerial
                        && eqCopyTxReadSerial >= 0) {
                    String copyPhase = eqCopyTxState;
                    String copyError = copyPhase.startsWith("checking") ? "read_error"
                            : copyPhase.equals("verifying_rollback") ? "rollback_unverified"
                            : copyPhase.equals("verifying_restore") ? "restore_unverified"
                            : "copy_unverified";
                    eqCopyTxFail(copyError, "EQ GET returned RCSP status " + frame.status);
                }
                if (frame.opcode == QcyProtocol.RCSP_CUSTOM && frame.serial == eqCopyReadSerial) {
                    eqCopyReadSerial = -1;
                    ++eqCopyToken;
                    eqCopyReject("rcsp_error", "target EQ request returned RCSP status " + frame.status);
                }
                if (ancTargetActive() && (frame.serial == ancTargetReadSerial
                        || frame.serial == ancTargetVerifySerial
                        || frame.serial == ancTargetWriteSerial)) {
                    ancTargetFinish("rcsp_error", false, "ANC response status=" + frame.status);
                }
                Log.w(QcyApi.TAG, "RCSP opcode=" + frame.opcode + " status=" + frame.status);
                continue;
            }
            if (frame.opcode == QcyProtocol.RCSP_CUSTOM) {
                if (strictEqTx() && !frame.command && frame.serial == eqCopyTxReadSerial) {
                    try {
                        if (eqStrictReadPacket != null)
                            throw new IllegalArgumentException("EQ response arrived before its GET was accepted");
                        QcyEqTune.requireReadPayload(frame.payload);
                    } catch (IllegalArgumentException ex) {
                        eqCopyTxFail("unexpected_readback", ex.getMessage());
                        continue;
                    }
                }
                for (QcyProtocol.Item item : QcyProtocol.items(frame.payload, false)) {
                    if (!frame.command && frame.serial == switchReadSerial
                            && item.id == switchWriteItem && item.value.length > 0
                            && ("read_pending".equals(switchWriteState)
                                || "verifying_after_reconnect".equals(switchWriteState))) {
                        boolean afterReconnect = "verifying_after_reconnect".equals(switchWriteState);
                        switchWriteReadbackRaw = QcyProtocol.u(item.value[0]);
                        switchWriteVerified = switchWriteReadbackRaw == QcyProtocol.u(
                                QcyProtocol.switchValue(switchWriteItem, Boolean.TRUE.equals(switchWriteRequested))[0]);
                        switchWriteState = switchWriteVerified
                                ? (afterReconnect ? "verified_after_reconnect" : "verified")
                                : (afterReconnect ? "mismatch_after_reconnect" : "mismatch");
                        switchReadSerial = -1;
                        publish();
                    }
                    boolean eqRequestReply = !frame.command && item.id == QcyProtocol.ITEM_EQ
                            && frame.serial == eqReadSerial;
                    if (!frame.command && (item.id == QcyProtocol.ITEM_EQ_LEFT
                            || item.id == QcyProtocol.ITEM_EQ_RIGHT)
                            && eqChannels.onReply(frame.serial, item.id, item.value,
                                    System.currentTimeMillis())) {
                        Log.i(QcyApi.TAG, "EQ_CHANNEL_READ item=0x" + Integer.toHexString(item.id)
                                + " bytes=" + item.value.length + " hex=" + QcyProtocol.hex(item.value));
                        publish();
                    }
                    if (!frame.command && item.id == QcyProtocol.ITEM_EQ_CAPACITY
                            && frame.serial == eqCapacitySerial) {
                        eqCapacityRaw = Arrays.copyOf(item.value, item.value.length);
                        eqCapacityReadMs = System.currentTimeMillis();
                        eqCapacityState = item.value.length == 1 ? "ready" : "unexpected_layout";
                        eqCapacitySerial = -1;
                        Log.i(QcyApi.TAG, "EQ_CAPACITY_READ item=0x44 bytes=" + item.value.length
                                + " hex=" + QcyProtocol.hex(item.value));
                        publish();
                    }
                    acceptItem(item);
                    if (eqRequestReply) {
                        eqReadState = lastEqState == null ? "unsupported_layout" : "ready";
                        eqReadSerial = -1;
                        publish();
                    }
                    if (!frame.command && item.id == QcyProtocol.ITEM_ANC)
                        ancTargetOnRead(frame.serial, item.value);
                    if (!frame.command && item.id == QcyProtocol.ITEM_EQ) {
                        eqProbeOnRead(frame.serial,item.value);
                        eqSetOnRead(frame.serial,item.value);
                        eqCopyOnRead(frame.serial,item.value);
                        eqCopyTxOnRead(frame.serial,item.value);
                    }
                }
            } else if (frame.opcode == QcyProtocol.RCSP_ADV_GET || frame.opcode == 0xc2) {
                for (Map.Entry<Integer,byte[]> entry : QcyProtocol.attributes(frame.payload).entrySet()) {
                    if (entry.getKey() == 0) updateBattery(entry.getValue());
                }
            }
        }
    }

    private static String eqDecimal(int value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value / 100.0);
    }

    private void acceptItem(QcyProtocol.Item item) {
        byte[] v = item.value;
        switch (item.id) {
            case QcyProtocol.ITEM_EQ:
                Log.i(QcyApi.TAG, "EQ_READ item=0x22 bytes=" + v.length
                        + " hex=" + QcyProtocol.hex(v));
                QcyProtocol.EqState eq = QcyProtocol.decodeEq(v);
                lastEqState = eq;
                lastEqRaw = eq == null ? null : Arrays.copyOf(v,v.length);
                if (eqEdit.observe(lastEqRaw)) markEqEditPlanInvalid("plan_invalidated");
                eqReadMs = eq == null ? 0 : System.currentTimeMillis();
                if (eq == null) {
                    Log.w(QcyApi.TAG, "EQ_DECODE unsupported payload length=" + v.length);
                    publish();
                    return;
                }
                Log.i(QcyApi.TAG, "EQ_STATE preset=" + eq.presetIndex + " master_db="
                        + eqDecimal(eq.masterGainCentiDb) + " filters=" + eq.filters.size());
                int band = 1;
                for (QcyProtocol.EqFilter f : eq.filters) {
                    Log.i(QcyApi.TAG, "EQ_FILTER band=" + band++ + " freq_hz=" + f.frequencyHz
                            + " gain_db=" + eqDecimal(f.gainCentiDb)
                            + " q=" + eqDecimal(f.qHundredths) + " type=" + f.type);
                }
                lastUpdate = System.currentTimeMillis();
                publish();
                return;
            case 0x17:
                if (v.length >= 3) {
                    noiseMode = QcyProtocol.noiseMode(v);
                    noiseScene = "anc".equals(noiseMode) ? sceneOf(QcyProtocol.u(v[1])) : "none";
                    noiseStrength = QcyProtocol.u(v[2]);
                    ancReadMs = System.currentTimeMillis();
                }
                break;
            case 0x2f: updateBattery(v); break;
            case 0x23: case 0x24: case 0x27: case 0x2a: case 0x10:
                if (v.length >= 1) {
                    int raw = QcyProtocol.u(v[0]);
                    switchRaw.put(item.id, raw);
                    switchReadTimes.put(item.id, System.currentTimeMillis());
                    Boolean decoded = QcyProtocol.decodeSwitch(raw);
                    if (decoded == null) switches.remove(item.id);
                    else switches.put(item.id, decoded);
                }
                break;
            default: return;
        }
        lastUpdate = System.currentTimeMillis();
        publish();
    }
    private String sceneOf(int i) {
        switch (i) {
            case 0: return "none";
            case 1: return "noisy";
            case 2: return "commuting";
            case 3: return "indoor";
            case 4: return "anti_wind";
            case 5: return "adaptive";
            default: return "unknown_" + i;
        }
    }
    private void updateBattery(byte[] data) {
        if (data == null || data.length < 3) return;
        left = QcyProtocol.battery(data[0]);
        right = QcyProtocol.battery(data[1]);
        theCase = QcyProtocol.battery(data[2]);
        batteryReadMs = System.currentTimeMillis();
        leftCharging = (QcyProtocol.u(data[0]) & 0x80) != 0;
        rightCharging = (QcyProtocol.u(data[1]) & 0x80) != 0;
        caseCharging = (QcyProtocol.u(data[2]) & 0x80) != 0;
        lastUpdate = System.currentTimeMillis();
        publish();
    }

    private static void putEqChannelStatus(JSONObject out, String prefix,
            QcyEqChannelProbe.Slot slot) throws JSONException {
        out.put(prefix + "_state", slot.state);
        out.put(prefix + "_raw_hex", slot.raw == null
                ? JSONObject.NULL : QcyProtocol.hex(slot.raw));
        out.put(prefix + "_bytes", slot.raw == null ? JSONObject.NULL : slot.raw.length);
        out.put(prefix + "_sha256", slot.raw == null
                ? JSONObject.NULL : QcyProtocol.sha256Hex(slot.raw));
        out.put(prefix + "_read_ms", slot.readMs == 0 ? JSONObject.NULL : slot.readMs);
        out.put(prefix + "_rcsp_status", slot.rcspStatus == null
                ? JSONObject.NULL : slot.rcspStatus);
    }

    JSONObject eqEditStatus() throws JSONException {
        JSONObject out = new JSONObject();
        out.put("connected", connected && !stopped);
        out.put("device_mac", pairedClassicAddress == null ? JSONObject.NULL : pairedClassicAddress);
        out.put("eq_snapshot_sha256", lastEqRaw == null ? JSONObject.NULL : QcyProtocol.sha256Hex(lastEqRaw));
        out.put("eq_read_state", eqReadState);
        out.put("supported_layout", "custom59");
        out.put("identity_supported", eqEditIdentity() != null);
        out.put("active_layout_supported", supportedEqEditSnapshot());
        out.put("busy", copyTransferActive() || eqEditLaneBusy());
        out.put("apply_enabled", eqEdit.pending() != null && !out.getBoolean("busy")
                && matchesPendingEqEdit());
        JSONObject ranges = new JSONObject();
        JSONArray peaking = new JSONArray();
        JSONArray shelf = new JSONArray();
        for (QcyEqEdit.Field field : QcyEqEdit.Field.values()) {
            JSONObject range = new JSONObject();
            range.put("min", field.min);
            range.put("max", field.max);
            range.put("unit", field.unit);
            ranges.put(field.token(), range);
            if (field.allowsType(2)) peaking.put(field.token());
            if (field.allowsType(5)) shelf.put(field.token());
        }
        out.put("ranges", ranges);
        out.put("type_2_fields", peaking);
        out.put("type_5_fields", shelf);
        out.put("other_type_fields", new JSONArray());
        out.put("master_band", 0);
        out.put("slot_switch_supported", false);
        if (QcyEqEdit.MODE.equals(eqCopyTxMode)) eqEditLastTransaction = eqEditTransactionStatus();
        out.put("transaction", nullable(eqEditLastTransaction));
        if (eqEditPreview != null) {
            JSONObject preview = new JSONObject();
            preview.put("target_mac", eqEditPreview.identity.mac);
            preview.put("slot", eqEditPreview.slot);
            preview.put("baseline_sha256", eqEditPreview.baselineSha);
            preview.put("candidate_sha256", eqEditPreview.candidateSha);
            preview.put("changed_offsets", new JSONArray(eqEditPreview.changedOffsets));
            JSONArray changes = new JSONArray();
            for (QcyEqEdit.Change change : eqEditPreview.changes) {
                JSONObject row = new JSONObject();
                row.put("band", change.band);
                row.put("field", change.field.token());
                row.put("unit", change.field.unit);
                row.put("before", change.before);
                row.put("after", change.after);
                changes.put(row);
            }
            preview.put("changes", changes);
            out.put("preview", preview);
        }
        return out;
    }

    private JSONObject eqEditTransactionStatus() throws JSONException {
        JSONObject tx = new JSONObject();
        tx.put("state", eqCopyTxState);
        tx.put("target_mac", nullable(eqCopyTxTargetMac));
        tx.put("slot", eqCopyTxPreset < 0 ? JSONObject.NULL : eqCopyTxPreset);
        tx.put("error", nullable(eqCopyTxError));
        tx.put("baseline_sha256", nullable(eqCopyTxExpectedHash));
        tx.put("candidate_sha256", nullable(eqCopyTxCandidateHash));
        tx.put("readback_sha256", nullable(eqCopyTxReadbackHash));
        tx.put("gatt_accepted", nullable(eqCopyTxBleAccepted));
        tx.put("ack", nullable(eqCopyTxAckStatus));
        tx.put("verified", nullable(eqCopyTxVerified));
        tx.put("applied", "applied".equals(eqCopyTxState));
        tx.put("restored", "restored".equals(eqCopyTxState) || "already_restored".equals(eqCopyTxState));
        return tx;
    }

    private JSONObject catalogTransactionStatus() throws JSONException {
        JSONObject tx = eqEditTransactionStatus();
        tx.put("profile_id", nullable(eqCatalogProfileId));
        tx.put("profile_name", nullable(eqCatalogProfile == null ? null : eqCatalogProfile.name()));
        tx.put("profile_revision", nullable(eqCatalogRevision));
        if (eqCatalogPartialSha != null) {
            JSONObject rollback = new JSONObject();
            rollback.put("readback_sha256", nullable(eqCopyTxReadbackHash));
            rollback.put("gatt_accepted", nullable(eqCopyTxBleAccepted));
            rollback.put("ack", nullable(eqCopyTxAckStatus));
            rollback.put("verified", nullable(eqCopyTxVerified));
            tx.put("rollback", rollback);
            tx.put("readback_sha256", eqCatalogPartialSha);
            tx.put("gatt_accepted", true);
            tx.put("ack", 0);
            tx.put("verified", false);
        }
        return tx;
    }

    JSONObject eqCatalogActivationStatus() throws JSONException {
        JSONObject out = new JSONObject();
        out.put("busy", copyTransferActive() || eqEditLaneBusy());
        out.put("transaction", nullable(eqCatalogLastTransaction));
        return out;
    }

    private boolean matchesPendingEqEdit() {
        return eqEdit.pending().identity.matches(eqEditIdentity());
    }

    private void markEqEditPlanInvalid(String state) {
        if (QcyEqEdit.MODE.equals(eqCopyTxMode) && "prepared".equals(eqCopyTxState)) {
            eqCopyTxState = state;
        } else if (eqEditLastTransaction != null && "prepared".equals(eqEditLastTransaction.optString("state"))) {
            try { eqEditLastTransaction.put("state", state); } catch (JSONException ignored) {}
        }
    }

    private boolean supportedEqEditSnapshot() {
        try {
            QcyEqCopy.requireCustom59(lastEqRaw);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static Object nullable(Object value) { return value == null ? JSONObject.NULL : value; }

    private JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("connected", connected && ready);
            // Last identified bonded BR/EDR address, even for disconnect events.
            o.put("device_mac", deviceIdentity.mac() == null
                    ? JSONObject.NULL : deviceIdentity.mac());
            o.put("connection_phase", reason);
            o.put("vendor_id", vendorId < 0 ? JSONObject.NULL : String.format("0x%04X", vendorId));
            o.put("anc_mode", noiseMode);
            o.put("anc_scene", noiseScene);
            o.put("anc_strength", noiseStrength);
            o.put("anc_read_ms", ancReadMs == 0 ? JSONObject.NULL : ancReadMs);
            o.put("anc_target_mac", ancTarget == null ? JSONObject.NULL : ancTarget.mac);
            o.put("anc_target_mode", ancTarget == null ? JSONObject.NULL : ancTarget.mode);
            o.put("anc_target_scene", ancTarget == null ? JSONObject.NULL : ancTarget.scene);
            o.put("anc_target_strength", ancTarget == null ? JSONObject.NULL : ancTarget.strength);
            o.put("anc_target_state", ancTargetState);
            o.put("anc_target_verified", ancTargetVerified == null ? JSONObject.NULL : ancTargetVerified);
            o.put("battery_left", left);
            o.put("battery_right", right);
            o.put("battery_case", theCase);
            o.put("battery_read_ms", batteryReadMs == 0 ? JSONObject.NULL : batteryReadMs);
            o.put("battery_left_charging", leftCharging);
            o.put("battery_right_charging", rightCharging);
            o.put("battery_case_charging", caseCharging);
            JSONObject rawSwitches = new JSONObject();
            JSONObject switchReadMs = new JSONObject();
            for (String key : new String[]{"ldac", "multipoint", "dynamic_eq", "wind_detection", "sleep_mode"}) {
                int item = switchItem(key);
                Boolean val = switches.get(item);
                o.put(key, val == null ? JSONObject.NULL : val);
                Integer raw = switchRaw.get(item);
                Long readAt = switchReadTimes.get(item);
                rawSwitches.put(key, raw == null ? JSONObject.NULL : raw);
                switchReadMs.put(key, readAt == null ? JSONObject.NULL : readAt);
            }
            o.put("switch_raw", rawSwitches);
            o.put("switch_read_ms", switchReadMs);
            o.put("firmware_info_state", deviceInfoState);
            o.put("firmware_version", lastDeviceInfo == null || lastDeviceInfo.versionCode == null
                    ? JSONObject.NULL : lastDeviceInfo.versionName());
            o.put("firmware_vid", lastDeviceInfo == null || lastDeviceInfo.vid == null
                    ? JSONObject.NULL : String.format(java.util.Locale.ROOT, "0x%04X", lastDeviceInfo.vid));
            o.put("firmware_pid", lastDeviceInfo == null || lastDeviceInfo.pid == null
                    ? JSONObject.NULL : String.format(java.util.Locale.ROOT, "0x%04X", lastDeviceInfo.pid));
            // Online compatibility checking is not yet implemented.
            o.put("firmware_update_status", "unknown");
            o.put("eq_preset_index", lastEqState == null ? JSONObject.NULL : lastEqState.presetIndex);
            o.put("eq_master_gain_db", lastEqState == null
                    ? JSONObject.NULL : lastEqState.masterGainCentiDb / 100.0);
            o.put("eq_filter_count", lastEqState == null ? JSONObject.NULL : lastEqState.filters.size());
            o.put("eq_snapshot_sha256", lastEqRaw == null ? JSONObject.NULL : QcyProtocol.sha256Hex(lastEqRaw));
            o.put("eq_raw_hex", lastEqRaw == null ? JSONObject.NULL : QcyProtocol.hex(lastEqRaw));
            o.put("eq_read_state", eqReadState);
            o.put("eq_read_ms", eqReadMs == 0 ? JSONObject.NULL : eqReadMs);
            o.put("eq_payload_bytes", lastEqRaw == null ? JSONObject.NULL : lastEqRaw.length);
            o.put("eq_capacity_probe_state", eqCapacityState);
            o.put("eq_capacity_probe_raw_hex", eqCapacityRaw == null
                    ? JSONObject.NULL : QcyProtocol.hex(eqCapacityRaw));
            o.put("eq_capacity_probe_bytes", eqCapacityRaw == null
                    ? JSONObject.NULL : eqCapacityRaw.length);
            o.put("eq_capacity_probe_raw_u8", eqCapacityRaw == null || eqCapacityRaw.length != 1
                    ? JSONObject.NULL : QcyProtocol.u(eqCapacityRaw[0]));
            o.put("eq_capacity_probe_read_ms", eqCapacityReadMs == 0
                    ? JSONObject.NULL : eqCapacityReadMs);
            o.put("eq_capacity_probe_rcsp_status", eqCapacityRcspStatus == null
                    ? JSONObject.NULL : eqCapacityRcspStatus);
            putEqChannelStatus(o, "eq_left_probe", eqChannels.left);
            putEqChannelStatus(o, "eq_right_probe", eqChannels.right);
            o.put("eq_copy_mode", eqCopyMode == null ? JSONObject.NULL : eqCopyMode);
            o.put("eq_copy_state", eqCopyState);
            o.put("eq_copy_error", eqCopyError == null ? JSONObject.NULL : eqCopyError);
            o.put("eq_copy_source_mac", eqCopySourceMac == null ? JSONObject.NULL : eqCopySourceMac);
            o.put("eq_copy_target_mac", eqCopyTargetMac == null ? JSONObject.NULL : eqCopyTargetMac);
            o.put("eq_copy_source_sha256", eqCopySourceHash == null ? JSONObject.NULL : eqCopySourceHash);
            o.put("eq_copy_target_sha256", eqCopyTargetHash == null ? JSONObject.NULL : eqCopyTargetHash);
            o.put("eq_copy_target_preset", eqCopyPlan == null ? JSONObject.NULL : eqCopyPlan.targetPreset);
            o.put("eq_copy_candidate_sha256", eqCopyPlan == null
                    ? JSONObject.NULL : eqCopyPlan.candidateSha256);
            o.put("eq_copy_backup_sha256", eqCopyBackupHash == null ? JSONObject.NULL : eqCopyBackupHash);
            boolean eqTransferReady = "prepared".equals(eqCopyState) && eqCopyPlan != null
                    && !copyTransferActive() && eqReadSerial < 0 && eqCapacitySerial < 0
                    && !eqProbeBusy() && !eqSetBusy() && !switchBusy()
                    && aiOffPhase == AI_IDLE && !ancTargetActive()
                    && toWrite.isEmpty() && eqWriteGuard();
            o.put("eq_copy_write_enabled", eqTransferReady && "custom59".equals(eqCopyMode));
            o.put("eq_87to59_write_enabled", eqTransferReady
                    && "default87_to_custom59".equals(eqCopyMode));
            o.put("eq_copy_tx_state", eqCopyTxState);
            o.put("eq_copy_tx_mode", eqCopyTxMode == null ? JSONObject.NULL : eqCopyTxMode);
            o.put("eq_tune_apply_enabled", eqTune.isPrepared() && eqWriteGuard() && eqTuneIdentity()
                    && !copyTransferActive());
            o.put("eq_tune_baseline_sha256", eqTune.isPrepared() ? QcyEqTune.BASE_SHA : JSONObject.NULL);
            o.put("eq_tune_candidate_sha256", eqTune.isPrepared() ? QcyEqTune.CANDIDATE_SHA : JSONObject.NULL);
            o.put("eq_copy_tx_error", eqCopyTxError == null ? JSONObject.NULL : eqCopyTxError);
            o.put("eq_copy_tx_target_mac", eqCopyTxTargetMac == null ? JSONObject.NULL : eqCopyTxTargetMac);
            o.put("eq_copy_tx_verified", eqCopyTxVerified == null ? JSONObject.NULL : eqCopyTxVerified);
            o.put("eq_copy_tx_ble_accepted", eqCopyTxBleAccepted == null
                    ? JSONObject.NULL : eqCopyTxBleAccepted);
            o.put("eq_copy_tx_ack_status", eqCopyTxAckStatus == null
                    ? JSONObject.NULL : eqCopyTxAckStatus);
            o.put("eq_copy_tx_readback_sha256", eqCopyTxReadbackHash == null
                    ? JSONObject.NULL : eqCopyTxReadbackHash);
            o.put("eq_edit", eqEditStatus());
            if (isCatalogTx()) eqCatalogLastTransaction = catalogTransactionStatus();
            boolean eqWriteAllowed = eqWriteGuard();
            o.put("eq_master_editable", QcyEqTelemetry.masterEditable(lastEqState, eqWriteAllowed));
            java.util.List<QcyEqTelemetry.Band> bands = QcyEqTelemetry.bands(lastEqState, eqWriteAllowed);
            if (bands == null) {
                o.put("eq_filters", JSONObject.NULL);
            } else {
                JSONArray eqFilters = new JSONArray();
                for (QcyEqTelemetry.Band band : bands) {
                    JSONObject f = new JSONObject();
                    f.put("index", band.index);
                    f.put("frequency_hz", band.frequencyHz);
                    f.put("gain_centi_db", band.gainCentiDb);
                    f.put("gain_db", band.gainDb());
                    f.put("q_hundredths", band.qHundredths);
                    f.put("q", band.q());
                    f.put("type", band.type);
                    f.put("editable", band.editable);
                    eqFilters.put(f);
                }
                o.put("eq_filters", eqFilters);
            }
            o.put("ai_off_state", aiOffState);
            o.put("ai_off_anc_verified", aiOffAncVerified == null ? JSONObject.NULL : aiOffAncVerified);
            o.put("ai_off_dynamic_eq_verified", aiOffDynamicEqVerified == null ? JSONObject.NULL : aiOffDynamicEqVerified);
            o.put("ai_off_anc_written", aiOffAncWritten);
            o.put("ai_off_dynamic_eq_written", aiOffDynamicEqWritten);
            o.put("switch_set_name", switchWriteName == null ? JSONObject.NULL : switchWriteName);
            o.put("switch_set_device_mac", switchWriteDeviceMac == null
                    ? JSONObject.NULL : switchWriteDeviceMac);
            o.put("switch_set_requested", switchWriteRequested == null ? JSONObject.NULL : switchWriteRequested);
            o.put("switch_set_state", switchWriteState);
            o.put("switch_set_ble_accepted", switchWriteBleAccepted == null ? JSONObject.NULL : switchWriteBleAccepted);
            o.put("switch_set_ack_status", switchWriteAckStatus == null ? JSONObject.NULL : switchWriteAckStatus);
            o.put("switch_set_readback_raw", switchWriteReadbackRaw == null ? JSONObject.NULL : switchWriteReadbackRaw);
            o.put("switch_set_verified", switchWriteVerified == null ? JSONObject.NULL : switchWriteVerified);
            // A later telemetry read can establish the *current* value, not prove
            // that a timed-out SET_SWITCH write caused that value.
            Boolean currentSwitch = switches.get(switchWriteItem);
            Long currentSwitchReadMs = switchReadTimes.get(switchWriteItem);
            boolean hasObservation = QcyEqTelemetry.hasCurrentSwitchObservation(
                    switchWriteDeviceMac, pairedClassicAddress, currentSwitch,
                    currentSwitchReadMs, switchWriteIssuedMs);
            o.put("switch_set_current_value", hasObservation ? currentSwitch : JSONObject.NULL);
            o.put("switch_set_current_read_ms", hasObservation ? currentSwitchReadMs : JSONObject.NULL);
            Boolean observedMatches = QcyEqTelemetry.observedSwitchMatches(
                    switchWriteDeviceMac, pairedClassicAddress, switchWriteRequested,
                    currentSwitch, currentSwitchReadMs, switchWriteIssuedMs);
            o.put("switch_set_current_matches_requested", observedMatches == null
                    ? JSONObject.NULL : observedMatches);
            o.put("switch_set_reconnect_checks", switchReconnectChecks);
            o.put("eq_set_state", eqSetState);
            o.put("eq_set_change_verified", eqSetChangeVerified == null ? JSONObject.NULL : eqSetChangeVerified);
            o.put("eq_probe_state", eqProbeState);
            o.put("eq_probe_change_verified", eqProbeChangeVerified == null ? JSONObject.NULL : eqProbeChangeVerified);
            o.put("eq_backup_available", storedEqBackup() != null);
            o.put("ble_mtu", negotiatedMtu);
            o.put("last_update_ms", lastUpdate);
            o.put("last_error", lastError);
        } catch (JSONException unexpected) { Log.e(QcyApi.TAG, "Cannot serialize status", unexpected); }
        return o;
    }
    private int switchItem(String key) {
        switch (key) {
            case "ldac": return 0x23;
            case "multipoint": return 0x24;
            case "dynamic_eq": return 0x27;
            case "wind_detection": return 0x2a;
            case "sleep_mode": return 0x10;
            default: return -1;
        }
    }
    private void publish() { listener.changed(status()); }
    private void failure(String message) { lastError = message; QcyApi.error(context, message); publish(); }
    private void cancelRetry() {
        if (retryScheduled) {
            handler.removeCallbacks(retryRunnable);
            retryScheduled = false;
        }
    }
    private void retry(long millis) {
        if (stopped) return;
        cancelRetry();
        retryScheduled = true;
        handler.postDelayed(retryRunnable, millis);
    }
    private void disconnect(String message) {
        Log.w(QcyApi.TAG, message);
        if (ancTargetActive()) {
            if ("writing".equals(ancTargetState) || "verifying".equals(ancTargetState)) {
                ancTargetFinish("unverified", null, "BLE disconnected after ANC write");
            } else {
                // A read-only request may be retried on the correct device within
                // its original TTL. An ANC write is never retried automatically.
                ancTargetState = "waiting";
                ancTargetReadSerial = -1;
            }
        }
        toWrite.clear();
        aiOffInterrupt();
        if (switchBusy()) {
            switchWriteState = "interrupted";
            switchWriteVerified = null;
        }
        switchWriteSerial = -1;
        switchReadSerial = -1;
        ++switchWriteToken;
        if (eqProbeBusy()) eqProbeState = "interrupted";
        if (eqSetBusy()) eqSetState = "interrupted";
        eqReadState = eqReadSerial >= 0 ? "interrupted" : "not_ready";
        eqReadSerial = -1;
        ++eqReadToken;
        eqReadMs = 0;
        invalidateEqCapacity(true);
        eqChannels.reset(true);
        invalidateEqCopy(true);
        eqCopyTxInterrupt(true);
        eqSetReadSerial = -1;
        ++eqSetToken;
        eqProbeReadSerial = -1;
        ++eqProbeToken;
        pairedClassicAddress = null;
        negotiatedMtu = 23;
        ancReadMs = 0;
        batteryReadMs = 0;
        switches.clear();
        switchRaw.clear();
        switchReadTimes.clear();
        deviceInfoPending = false;
        deviceInfoSerial = -1;
        ++deviceInfoAttempt;
        deviceInfoState = "unknown";
        lastDeviceInfo = null;
        lastEqState = null;
        lastEqRaw = null;
        writeCharacteristic = null;
        ready = false;
        connected = false;
        reason = "disconnected";
        BluetoothGatt was = gatt;
        gatt = null;
        if (was != null) {
            try { was.close(); } catch (Exception ignored) {}
        }
        publish();
        ++consecutiveConnectFailures;
        boolean classic = targetA2dpConnected();
        long delay = QcyBleRetryPolicy.connectionDelayMillis(classic, consecutiveConnectFailures);
        Log.i(QcyApi.TAG, "BLE RETRY: connection lost, failures=" + consecutiveConnectFailures
                + " target_a2dp=" + classic + " delay_ms=" + delay);
        retry(delay);
    }
    public void close() {
        if (ancTargetActive()) {
            ancTargetState = "interrupted";
            ancTargetVerified = null;
        }
        ++ancTargetToken;
        stopped = true;
        cancelRetry();
        stopScan();
        if (a2dpReceiverRegistered) {
            try { context.unregisterReceiver(a2dpReceiver); }
            catch (RuntimeException ex) { Log.w(QcyApi.TAG, "BLE RETRY: unregister A2DP receiver: " + ex); }
            a2dpReceiverRegistered = false;
        }
        closeA2dpProxy(a2dpProfile);
        a2dpProfile = null;
        ready = false;
        connected = false;
        reason = "stopped";
        ancReadMs = 0;
        batteryReadMs = 0;
        if (eqProbeBusy()) eqProbeState = "interrupted";
        if (eqSetBusy()) eqSetState = "interrupted";
        eqReadState = eqReadSerial >= 0 ? "interrupted" : "not_ready";
        eqReadSerial = -1;
        ++eqReadToken;
        eqReadMs = 0;
        invalidateEqCapacity(true);
        eqChannels.reset(true);
        invalidateEqCopy(true);
        eqCopyTxInterrupt(true);
        eqSetReadSerial = -1;
        ++eqSetToken;
        eqProbeReadSerial = -1;
        ++eqProbeToken;
        pairedClassicAddress = null;
        negotiatedMtu = 23;
        ancReadMs = 0;
        switches.clear();
        switchRaw.clear();
        switchReadTimes.clear();
        deviceInfoPending = false;
        deviceInfoSerial = -1;
        ++deviceInfoAttempt;
        deviceInfoState = "unknown";
        lastDeviceInfo = null;
        lastEqState = null;
        lastEqRaw = null;
        toWrite.clear();
        aiOffInterrupt();
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
        }
        gatt = null;
        handler.removeCallbacksAndMessages(null);
        publish();
    }
}
