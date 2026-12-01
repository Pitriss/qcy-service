#!/usr/bin/env python3
"""Exercise the production receiver on JVM doubles and the CLI with stub ADB."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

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
    public Intent lastBroadcast;
    public int serviceCalls;
    private final File directory;
    private final SharedPreferences preferences = new SharedPreferences();
    public Context(File directory) { this.directory = directory; }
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
}
""",
    "android/util/Log.java": """
package android.util;
public class Log {
    public static void i(String tag, String message) {}
    public static void e(String tag, String message) {}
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
    "cz/pitriss/qcysrv/QcyService.java": """
package cz.pitriss.qcysrv;
import android.content.Intent;
import org.json.JSONObject;
final class QcyService {
    static boolean running;
    static JSONObject liveStatus;
    static JSONObject catalogLiveStatus() { return running ? liveStatus : null; }
    static int dispatches;
    static boolean isRunning() { return running; }
    static boolean dispatchToRunning(Intent intent) { ++dispatches; return false; }
}
""",
}


def run_jvm(work):
    stubs = []
    for name, content in STUBS.items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        stubs.append(path)
    sources = [APP / (name + ".java") for name in (
        "QcyProtocol", "QcyDeviceIdentity", "QcyEqCatalog", "QcyEqCatalogIntents",
        "QcyApi", "QcyAncText", "QcyAncTargetRequest", "QcyHumanStatus", "CommandReceiver",
    )]
    classes = work / "classes"
    test = ROOT / "tests/EqCatalogSelfTest.java"
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", classes, *stubs, *sources, test], check=True)
    subprocess.run(["java", "-cp", classes, "cz.pitriss.qcysrv.EqCatalogSelfTest", work], check=True)


def run_cli(work):
    # Simulate ADB joining arguments before a remote POSIX shell splits them.
    adb = work / "adb"
    adb.write_text(
        f"#!{sys.executable}\n"
        "import json, shlex, sys\n"
        "assert sys.argv[1] == 'shell'\n"
        "argv = shlex.split(' '.join(sys.argv[2:]))\n"
        "assert argv[:4] == ['am','broadcast','-n','cz.pitriss.qcysrv/.CommandReceiver']\n"
        "print('Broadcast completed: result=0, data=' + json.dumps({'args': argv[4:]}))\n",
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
        wire = json.loads(result.stdout)["args"]
        if op != "status":
            expected = ["-a", "cz.pitriss.qcysrv.EQ_CATALOG", "--es", "operation", op, "--es", "device_mac", mac, *expected]
        assert wire == expected, wire
    bad = subprocess.run([*prefix, "delete", mac, "id"], env=env, cwd=ROOT, capture_output=True)
    assert bad.returncode == 2, bad
    print("EQ catalog ADB CLI routing and quoting tests passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="qcy-eq-catalog-tests-", dir=sys.argv[1]) as directory:
        run_jvm(Path(directory))
        run_cli(Path(directory))
