#!/usr/bin/env python3
"""Exercise the production receiver on JVM doubles and the CLI with stub ADB."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/cz/pitriss/qcysrv"
STUBS = {
    "android/content/BroadcastReceiver.java": """
package android.content;
public abstract class BroadcastReceiver {
    public String resultData;
    public boolean ordered = true;
    public boolean isOrderedBroadcast() { return ordered; }
    public void setResultData(String value) { resultData = value; }
    public abstract void onReceive(Context context, Intent intent);
}
""",
    "android/content/Intent.java": """
package android.content;
import java.util.HashMap;
import java.util.Map;
public class Intent {
    private String action;
    private final Map<String,Object> extras = new HashMap<>();
    public Intent(String action) { this.action = action; }
    public Intent(Context context, Class<?> cls) {}
    public String getAction() { return action; }
    public Intent setAction(String value) { action = value; return this; }
    public Intent putExtra(String key, Object value) { extras.put(key, value); return this; }
    public Intent putExtras(Map<String,Object> values) { extras.putAll(values); return this; }
    public Map<String,Object> getExtras() { return extras; }
    public int getIntExtra(String key, int fallback) { return fallback; }
    public boolean getBooleanExtra(String key, boolean fallback) { return fallback; }
    public Intent setPackage(String name) { return this; }
    public <T> T getParcelableExtra(String key) { return null; }
    public <T> T getParcelableExtra(String key, Class<T> type) { return null; }
    public boolean hasExtra(String key) { return extras.containsKey(key); }
    public String getStringExtra(String key) {
        return extras.get(key) instanceof String value ? value : null;
    }
}
""",
    "android/content/Context.java": """
package android.content;
import java.io.File;
public class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String BLUETOOTH_SERVICE = "bluetooth";
    public Intent lastBroadcast;
    public int serviceCalls;
    private File directory;
    private final SharedPreferences preferences = new SharedPreferences();
    public void setFilesDir(File directory) { this.directory = directory; }
    public Context(File directory) { this.directory = directory; }
    public Object getSystemService(String key) { return null; }
    public <T> T getSystemService(Class<T> type) { throw new AssertionError("unexpected service lookup"); }
    public Context getApplicationContext() { return this; }
    public int checkSelfPermission(String permission) { return 0; }
    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {}
    public void unregisterReceiver(BroadcastReceiver receiver) {}
    public File getFilesDir() { return directory; }
    public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
    public void sendBroadcast(Intent intent) { lastBroadcast = intent; }
    public boolean stopService(Intent intent) { ++serviceCalls; return true; }
    public void startForegroundService(Intent intent) { ++serviceCalls; }
}
""",
    "android/content/SharedPreferences.java": """
package android.content;
import java.util.HashMap;
import java.util.Map;
public class SharedPreferences {
    private final Map<String,String> values = new HashMap<>();
    public String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
    public SharedPreferences edit() { return this; }
    public SharedPreferences putString(String key, String value) { values.put(key, value); return this; }
    public void apply() {}
    public boolean commit() { return true; }
    public boolean contains(String key) { return values.containsKey(key); }
}
""",
    "android/util/Log.java": """
package android.util;
public class Log {
    public static void i(String tag, String message) {}
    public static void e(String tag, String message) {}
    public static void e(String tag, String message, Throwable error) {}
    public static void d(String tag, String message) {}
    public static void w(String tag, String message) {}
}
""",
    "org/json/JSONException.java": """
package org.json;
public class JSONException extends Exception {}
""",
    # A transport double for JSONObject API call assertions. Real wire JSON is
    # tested by the CLI fixture and platform signatures by Android compilation.
    "org/json/JSONObject.java": """
package org.json;
import java.util.HashMap;
import java.util.Map;
public class JSONObject {
    public static final Object NULL = new Object();
    private static final Map<String,Map<String,Object>> CACHE = new HashMap<>();
    private final Map<String,Object> values = new HashMap<>();
    public JSONObject() {}
    public JSONObject(Map<?,?> input) {
        input.forEach((key, value) -> values.put((String) key,
                value instanceof Map<?,?> object ? new JSONObject(object) : value));
    }
    public JSONObject(String json) throws JSONException {
        if (CACHE.containsKey(json)) values.putAll(CACHE.get(json));
        else if (!json.startsWith("{")) throw new JSONException();
    }
    public JSONObject put(String key, Object value) throws JSONException {
        if (value == null) values.remove(key);
        else values.put(key, value);
        return this;
    }
    public boolean getBoolean(String key) { return optBoolean(key); }
    public Object opt(String key) { return values.get(key); }
    public String optString(String key) { return optString(key, ""); }
    public String optString(String key, String fallback) { return values.get(key) instanceof String s ? s : fallback; }
    public boolean optBoolean(String key, boolean fallback) { return values.get(key) instanceof Boolean b ? b : fallback; }
    public boolean optBoolean(String key) { return optBoolean(key, false); }
    public long optLong(String key, long fallback) { return values.get(key) instanceof Number n ? n.longValue() : fallback; }
    public int optInt(String key, int fallback) { return values.get(key) instanceof Number n ? n.intValue() : fallback; }
    public JSONObject optJSONObject(String key) { return values.get(key) instanceof JSONObject j ? j : null; }
    public String getString(String key) throws JSONException {
        if (values.get(key) instanceof String s) return s;
        throw new JSONException();
    }
    public int getInt(String key) throws JSONException { return (int) getLong(key); }
    public long getLong(String key) throws JSONException {
        if (values.get(key) instanceof Number n) return n.longValue();
        throw new JSONException();
    }
    @Override public String toString() {
        String handle = "json:" + CACHE.size();
        CACHE.put(handle, new HashMap<>(values));
        return handle;
    }
}
""",
}


# Platform surface used by QcyGatt. Only the main-handler scheduler, GATT send
# recorder and history sync are active in these tests.
PLATFORM = {
    "android.app.Service": """
public class Service extends android.content.Context {
    public static final int START_STICKY = 1, START_NOT_STICKY = 2;
    public Service() { super(null); }
    public void onCreate() {}
    public void onDestroy() {}
    public int onStartCommand(android.content.Intent intent, int flags, int id) { return START_NOT_STICKY; }
    public android.os.IBinder onBind(android.content.Intent intent) { return null; }
    public void startForeground(int id, Notification note) {}
    public void startForeground(int id, Notification note, int type) {}
    public void stopSelf() {}
}""",
    "android.app.NotificationManager": """
public class NotificationManager {
    public static final int IMPORTANCE_LOW = 2;
    public void createNotificationChannel(NotificationChannel channel) {}
    public void notify(int id, Notification note) {}
}""",
    "android.app.NotificationChannel": """
public class NotificationChannel {
    public NotificationChannel(String id, CharSequence name, int importance) {}
}""",
    "android.app.Notification": """
public class Notification {
    public static class Builder {
        public Builder(android.content.Context c, String channel) {}
        public Builder setSmallIcon(int icon) { return this; }
        public Builder setContentTitle(CharSequence title) { return this; }
        public Builder setContentText(CharSequence text) { return this; }
        public Builder setOngoing(boolean ongoing) { return this; }
        public Builder setOnlyAlertOnce(boolean once) { return this; }
        public Notification build() { return new Notification(); }
    }
}""",
    "android.content.pm.ServiceInfo": """
public class ServiceInfo { public static final int FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE = 16; }""",
    "android.os.IBinder": "public interface IBinder {}",
    "android.R": "public class R { public static class drawable { public static int stat_notify_sync; } }",
    "android.Manifest": """
public class Manifest {
    public static class permission {
        public static final String BLUETOOTH_CONNECT = "connect", BLUETOOTH_SCAN = "scan";
    }
}""",
    "android.content.IntentFilter": "public class IntentFilter { public IntentFilter(String action) {} }",
    "android.content.pm.PackageManager": "public class PackageManager { public static final int PERMISSION_GRANTED = 0; }",
    "android.os.Build": "public class Build { public static class VERSION { public static int SDK_INT = 34; } }",
    "android.os.Looper": "public class Looper { public static Looper getMainLooper() { return new Looper(); } }",
    "android.os.Handler": """
import java.util.ArrayList;
import java.util.Comparator;
public class Handler {
    private record Task(Runnable action, long due) {}
    private final ArrayList<Task> tasks = new ArrayList<>();
    private long now;
    public Handler(Looper looper) {}
    public void post(Runnable action) { postDelayed(action, 0); }
    public void postDelayed(Runnable action, long delay) { tasks.add(new Task(action, now + delay)); }
    public void removeCallbacksAndMessages(Object token) { tasks.clear(); }
    public void removeCallbacks(Runnable action) { tasks.removeIf(task -> task.action == action); }
    public void advance(long duration) {
        long target = now + duration;
        while (!tasks.isEmpty()) {
            tasks.sort(Comparator.comparingLong(Task::due));
            Task first = tasks.get(0);
            if (first.due > target) break;
            now = first.due;
            tasks.remove(0).action.run();
        }
        now = target;
    }
}""",
    "android.bluetooth.BluetoothProfile": """
public interface BluetoothProfile {
    int A2DP = 2, STATE_CONNECTED = 2;
    String EXTRA_STATE = "state";
    interface ServiceListener {
        void onServiceConnected(int profile, BluetoothProfile proxy);
        void onServiceDisconnected(int profile);
    }
}""",
    "android.bluetooth.BluetoothA2dp": """
public class BluetoothA2dp implements BluetoothProfile {
    public static final String ACTION_CONNECTION_STATE_CHANGED = "changed";
    public java.util.List<BluetoothDevice> getConnectedDevices() { return java.util.List.of(); }
}""",
    "android.bluetooth.BluetoothManager": """
public class BluetoothManager { public BluetoothAdapter getAdapter() { return null; } }""",
    "android.bluetooth.BluetoothAdapter": """
public class BluetoothAdapter {
    public boolean isEnabled() { return false; }
    public android.bluetooth.le.BluetoothLeScanner getBluetoothLeScanner() { return null; }
    public java.util.Set<BluetoothDevice> getBondedDevices() { return java.util.Set.of(); }
    public boolean getProfileProxy(android.content.Context c, BluetoothProfile.ServiceListener l, int profile) {
        return false;
    }
    public void closeProfileProxy(int profile, BluetoothProfile proxy) {}
}""",
    "android.bluetooth.BluetoothDevice": """
public class BluetoothDevice {
    public static final int TRANSPORT_LE = 2;
    public static final String EXTRA_DEVICE = "device";
    public String getName() { return null; }
    public String getAddress() { return null; }
    public BluetoothGatt connectGatt(android.content.Context c, boolean auto, BluetoothGattCallback cb, int type) {
        return null;
    }
}""",
    "android.bluetooth.BluetoothGattCallback": """
public class BluetoothGattCallback {
    public void onConnectionStateChange(BluetoothGatt source, int status, int state) {}
    public void onMtuChanged(BluetoothGatt source, int mtu, int status) {}
    public void onServicesDiscovered(BluetoothGatt source, int status) {}
    public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor desc, int status) {}
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic ch, byte[] data) {}
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic ch) {}
}""",
    "android.bluetooth.BluetoothGattCharacteristic": """
public class BluetoothGattCharacteristic {
    public static final int WRITE_TYPE_NO_RESPONSE = 1;
    public java.util.UUID getUuid() { return null; }
    public BluetoothGattDescriptor getDescriptor(java.util.UUID uuid) { return null; }
    public byte[] getValue() { return null; }
    public void setValue(byte[] value) {}
    public void setWriteType(int type) {}
}""",
    "android.bluetooth.BluetoothGattDescriptor": """
public class BluetoothGattDescriptor {
    public static final byte[] ENABLE_NOTIFICATION_VALUE = {1, 0};
    public java.util.UUID getUuid() { return null; }
    public void setValue(byte[] value) {}
}""",
    "android.bluetooth.BluetoothGattService": """
public class BluetoothGattService {
    public BluetoothGattCharacteristic getCharacteristic(java.util.UUID uuid) { return null; }
}""",
    "android.bluetooth.BluetoothStatusCodes": "public class BluetoothStatusCodes { public static final int SUCCESS = 0; }",
    "android.bluetooth.BluetoothGatt": """
public class BluetoothGatt {
    public static final int GATT_SUCCESS = 0;
    public final java.util.List<byte[]> sent = new java.util.ArrayList<>();
    public boolean discoverServices() { return false; }
    public BluetoothGattService getService(java.util.UUID uuid) { return null; }
    public boolean setCharacteristicNotification(BluetoothGattCharacteristic ch, boolean enabled) { return true; }
    public int writeDescriptor(BluetoothGattDescriptor desc, byte[] value) { return 0; }
    public boolean writeDescriptor(BluetoothGattDescriptor desc) { return true; }
    public int writeCharacteristic(BluetoothGattCharacteristic ch, byte[] bytes, int type) {
        sent.add(bytes.clone());
        return 0;
    }
    public boolean writeCharacteristic(BluetoothGattCharacteristic ch) { throw new AssertionError("legacy SDK"); }
    public void disconnect() {}
    public void close() {}
}""",
    "android.bluetooth.le.ScanCallback": """
public class ScanCallback {
    public void onScanResult(int type, ScanResult result) {}
    public void onScanFailed(int code) {}
}""",
    "android.bluetooth.le.ScanFilter": """
public class ScanFilter {
    public static class Builder {
        public Builder setManufacturerData(int id, byte[] data) { return this; }
        public ScanFilter build() { return new ScanFilter(); }
    }
}""",
    "android.bluetooth.le.ScanSettings": """
public class ScanSettings {
    public static final int SCAN_MODE_LOW_LATENCY = 2, SCAN_MODE_BALANCED = 1;
    public static class Builder {
        public Builder setScanMode(int mode) { return this; }
        public ScanSettings build() { return new ScanSettings(); }
    }
}""",
    "android.bluetooth.le.ScanResult": """
public class ScanResult {
    public ScanRecord getScanRecord() { return null; }
    public android.bluetooth.BluetoothDevice getDevice() { return null; }
}""",
    "android.bluetooth.le.ScanRecord": """
public class ScanRecord { public byte[] getManufacturerSpecificData(int id) { return null; } }""",
    "android.bluetooth.le.BluetoothLeScanner": """
public class BluetoothLeScanner {
    public void startScan(java.util.List<ScanFilter> f, ScanSettings s, ScanCallback c) {}
    public void stopScan(ScanCallback c) {}
}""",
    "org.json.JSONArray": """
public class JSONArray {
    public JSONArray() {}
    public JSONArray(java.util.Collection<?> values) {}
    public JSONArray put(Object value) { return this; }
}""",
    "cz.pitriss.qcysrv.AndroidEqHistory": """
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;

final class AndroidEqHistory {
    static boolean failSync;
    static QcyEqEdit.History in(File directory) {
        return new QcyEqEdit.History(directory.toPath(), path -> {
            if (failSync) throw new IOException("injected snapshot directory sync");
            try (var dir = FileChannel.open(path, StandardOpenOption.READ)) { dir.force(true); }
        });
    }
}""",
}


def run_jvm(work):
    stubs = []
    platform = {}
    for qualname, body in PLATFORM.items():
        package, _, _ = qualname.rpartition(".")
        platform[qualname.replace(".", "/") + ".java"] = f"package {package};\n{body}"
    for name, content in (STUBS | platform).items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        stubs.append(path)
    sources = [APP / (name + ".java") for name in (
        "QcyProtocol", "QcyDeviceIdentity", "QcyEqCatalog", "QcyEqCatalogIntents",
        "QcyApi", "QcyAncText", "QcyAncTargetRequest", "QcyHumanStatus", "CommandReceiver",
        "QcyGatt", "QcyService", "QcyBleRetryPolicy", "QcyEqCopy", "QcyEq87to59", "QcyEqTune",
        "QcyEqEdit", "QcyEqChannelProbe", "QcyEqTelemetry", "EqTuneReceiver",
    )]
    classes = work / "classes"
    test = ROOT / "tests/EqCatalogSelfTest.java"
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", classes, *stubs, *sources, test], check=True)
    subprocess.run(["java", "-cp", classes, "cz.pitriss.qcysrv.EqCatalogSelfTest", work], check=True)


def run_cli(work):
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml")
    android = "{http://schemas.android.com/apk/res/android}"
    guarded = next(node for node in manifest.findall("./application/receiver")
                   if node.get(android + "name") == ".EqTuneReceiver")
    assert guarded.get(android + "permission") == "android.permission.DUMP"
    assert not guarded.findall("intent-filter"), "write receiver uses explicit intents"

    # Simulate ADB joining arguments before a remote POSIX shell splits them.
    adb = work / "adb"
    adb.write_text(
        f"#!{sys.executable}\n"
        "import json, shlex, sys\n"
        "assert sys.argv[1] == 'shell'\n"
        "argv = shlex.split(' '.join(sys.argv[2:]))\n"
        "assert argv[:3] == ['am','broadcast','-n']\n"
        "print('Broadcast completed: result=0, data=' + json.dumps({'receiver': argv[3], 'args': argv[4:]}))\n",
        encoding="utf-8",
    )
    adb.chmod(0o700)
    env = dict(os.environ, PATH=f"{work}:{os.environ['PATH']}")
    mac = "C4:33:96:15:0C:E3"
    prefix = ["bash", "./adb-test.sh", "eq-catalog"]
    for op, args, expected in (
        ("status", [], ["-a", "cz.pitriss.qcysrv.GET_STATUS", "--es", "catalog_mac", mac]),
        ("save-as", ["Basy 'večer' $(exit 4); echo x", "sha"],
         ["--es", "name", "Basy 'večer' $(exit 4); echo x", "--es", "sha256", "sha"]),
        ("delete", ["id", "rev", "sha", "imported"],
         ["--es", "id", "id", "--es", "revision", "rev", "--es", "sha256", "sha", "--es", "origin", "imported"]),
        ("apply", ["id"], ["--es", "id", "id"]),
    ):
        result = subprocess.run([*prefix, op, mac, *args], env=env, cwd=ROOT, check=True, capture_output=True)
        response = json.loads(result.stdout)
        assert response["receiver"] == "cz.pitriss.qcysrv/.CommandReceiver"
        wire = response["args"]
        if op != "status":
            expected = ["-a", "cz.pitriss.qcysrv.EQ_CATALOG", "--es", "operation", op, "--es", "device_mac", mac, *expected]
        assert wire == expected, wire
    bad = subprocess.run([*prefix, "delete", mac, "id"], env=env, cwd=ROOT, capture_output=True)
    assert bad.returncode == 2, bad
    for args, expected in (
        (["activate", mac, "id '$", "rev", "sha", "APPLY_CATALOG_EQ"],
         ["-a", "cz.pitriss.qcysrv.EQ_CATALOG_ACTIVATE", "--es", "target_mac", mac,
          "--es", "profile_id", "id '$", "--es", "profile_revision", "rev",
          "--es", "profile_sha256", "sha", "--es", "confirmation", "APPLY_CATALOG_EQ"]),
        (["activation-status"], ["-a", "cz.pitriss.qcysrv.EQ_CATALOG_ACTIVATION_STATUS"]),
    ):
        result = subprocess.run([*prefix, *args], env=env, cwd=ROOT, check=True, capture_output=True)
        assert json.loads(result.stdout) == {"receiver": "cz.pitriss.qcysrv/.EqTuneReceiver", "args": expected}
    for args in (["activate", mac, "id", "rev", "sha"], ["activate", mac, "id", "rev", "sha", "WRONG"],
                 ["activation-status", mac]):
        result = subprocess.run([*prefix, *args], env=env, cwd=ROOT, capture_output=True)
        assert result.returncode == 2 and not result.stdout
    print("EQ catalog ADB CLI routing and quoting tests passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="qcy-eq-catalog-tests-", dir=sys.argv[1]) as directory:
        run_jvm(Path(directory))
        run_cli(Path(directory))
