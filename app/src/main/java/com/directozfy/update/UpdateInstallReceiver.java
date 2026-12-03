package com.directozfy.update;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

/**
 * Recibe el estado de la sesión de {@link PackageInstaller}: abre la confirmación del sistema
 * cuando la pide y avisa a la UI si la instalación falla. Si tiene éxito, Android reinicia la app.
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {

    private static final String TAG = "UpdateInstall";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!UpdateInstaller.ACTION_STATUS.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                Intent confirm = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                        : legacyIntent(intent);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        context.startActivity(confirm);
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo abrir la confirmación del instalador", e);
                        UpdateInstaller.notifyFailure(UpdateInstaller.describe(e));
                    }
                }
                break;
            }
            case PackageInstaller.STATUS_SUCCESS:
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                // El usuario canceló la instalación: no es un error.
                break;
            default: {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Log.w(TAG, "Instalación fallida: " + status + " " + msg);
                UpdateInstaller.notifyFailure(msg != null && !msg.isEmpty() ? msg : "status " + status);
                break;
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static Intent legacyIntent(Intent intent) {
        return intent.getParcelableExtra(Intent.EXTRA_INTENT);
    }
}
