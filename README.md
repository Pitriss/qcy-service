# QCY Service

A lightweight Android background service for **QCY MeloBuds A30** earbuds. It exposes Bluetooth controls and status through Android broadcast intents, so you can use the earbuds with **MacroDroid** or other automation apps. There is **no launcher UI**.

## Features

- Set ANC, transparency, or off on **any paired compatible A30 set**, selected by its classic Bluetooth MAC address.
- Read connection, ANC, battery (left/right/case), LDAC, and EQ preset status.
- Control supported switches such as LDAC and multipoint; inspect and manage EQ through guarded commands.
- Run as a foreground service with a persistent notification and best-effort restart after reboot.

**Compatibility:** Android 12+ (API 31+). Designed for the QCY MeloBuds A30 BLE family (`0x8076` / `0x807D`); other QCY models or protocol variants are not supported.

## Installation

Download the signed **universal APK** from [GitHub Releases](https://github.com/Pitriss/qcy-service/releases/latest). Since the app has no screen for requesting permissions or starting the service, initial setup is easiest with **ADB** (USB debugging enabled):

```bash
adb install -r qcy-srv-v0.1.0-universal.apk
adb shell pm grant cz.pitriss.qcysrv android.permission.BLUETOOTH_CONNECT
adb shell pm grant cz.pitriss.qcysrv android.permission.BLUETOOTH_SCAN
adb shell pm grant cz.pitriss.qcysrv android.permission.POST_NOTIFICATIONS # Android 13+
adb shell am start-foreground-service -n cz.pitriss.qcysrv/.QcyService
```

Pair your A30 earbuds in Android Bluetooth settings first. The service uses a foreground notification while running. Android battery restrictions can prevent automatic startup after reboot; startup is best-effort.

**Upgrading from a debug APK:** Debug and release APKs use different signing keys. If Android rejects installation due to a signature mismatch, back up any data you need before uninstalling the old debug build. Subsequent official releases use the same release signing key.

## Basic commands

When running from a checkout of this repository, `adb-test.sh` provides a convenient CLI:

```bash
bash ./adb-test.sh status
bash ./adb-test.sh refresh
bash ./adb-test.sh anc noisy 2
bash ./adb-test.sh transparency 3
bash ./adb-test.sh anc-target AA:BB:CC:DD:EE:FF anc 2 noisy
bash ./adb-test.sh anc-target AA:BB:CC:DD:EE:FF transparency 3
bash ./adb-test.sh eq
bash ./adb-test.sh switch ldac true
bash ./adb-test.sh stop
```

Replace `AA:BB:CC:DD:EE:FF` with the **paired device's classic Bluetooth MAC**, not its temporary BLE advertising address. Targeted ANC waits for the specified device and verifies the resulting mode; sending a broadcast alone does not prove that the earbuds applied it.

## MacroDroid integration

Use **Send Intent** as an explicit **Broadcast** to receiver `cz.pitriss.qcysrv/.CommandReceiver`:

| Field | Value |
| --- | --- |
| Action | `cz.pitriss.qcysrv.SET_ANC_FOR_DEVICE` |
| String extra `target_mac` | Paired A30 MAC, e.g. `AA:BB:CC:DD:EE:FF` |
| String extra `mode` | `anc`, `transparency`, or `off` |
| Integer extra `strength` | `2` for ANC Noisy High; `3` for Transparency 3 |
| String extra `scene` | `noisy` for ANC Noisy High; ignored for transparency |

The service **must already be running**. For incoming status updates, listen for broadcast action `cz.pitriss.qcysrv.STATUS_CHANGED`. Useful extras include `device_mac`, `connected`, `anc_text`, `battery_text`, `ldac_text`, and `eq_text`. You can request the cached state with `cz.pitriss.qcysrv.GET_STATUS`.

See [targeted ANC and MacroDroid setup](docs/anc-target-macrodroid.md), [multi-device status](docs/qcy-srv-v18-multi-pair-mac.md), and [battery/EQ status](docs/qcy-srv-v17-eq-battery-macrodroid.md) for details.

## Notes

- This is a Bluetooth control service, not an audio player or replacement for Android's audio connection.
- Only one BLE control connection is active at a time. Paired sets are controlled individually, not monitored simultaneously.
- The exported command receiver is intended for local automation and is not access-controlled. Install only on devices where you trust other apps with broadcast access.
