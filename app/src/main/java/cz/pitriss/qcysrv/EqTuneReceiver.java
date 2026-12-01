package cz.pitriss.qcysrv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Explicit ADB entry point protected by the manifest's DUMP permission. */
public final class EqTuneReceiver extends BroadcastReceiver {
    static final String PREPARE = QcyApi.PREFIX + "EQ_TUNE_PREPARE";
    static final String APPLY = QcyApi.PREFIX + "EQ_TUNE_APPLY";
    static final String RESTORE = QcyApi.PREFIX + "EQ_TUNE_RESTORE";

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!PREPARE.equals(action) && !APPLY.equals(action) && !RESTORE.equals(action)) return;
        QcyService.handleEqTune(context, intent);
    }
}
