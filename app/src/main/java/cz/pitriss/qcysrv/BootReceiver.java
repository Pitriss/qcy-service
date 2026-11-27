package cz.pitriss.qcysrv;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;

/** Best-effort startup after reboot. Android and OEM power policies can prevent it. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        if (c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            Log.w(QcyApi.TAG, "BOOT: Bluetooth permission missing");
            return;
        }
        try {
            c.startForegroundService(new Intent(c, QcyService.class).setAction(QcyApi.START));
        } catch (RuntimeException ex) {
            Log.w(QcyApi.TAG, "BOOT: service start denied", ex);
        }
    }
}
