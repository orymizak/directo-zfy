package com.directozfy.update;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.directozfy.BuildConfig;
import com.directozfy.R;
import com.directozfy.settings.AppSettings;
import com.directozfy.ui.Modals;
import com.directozfy.ui.Notice;
import com.directozfy.ui.QrCodes;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Aviso de nueva versión: comprobación al abrir, búsqueda manual y flujo de instalación. */
public final class UpdatePrompt {

    private static final String TAG = "UpdatePrompt";
    private static final int NOTES_MAX_CHARS = 1200;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-update");
        t.setDaemon(true);
        return t;
    });
    /** Evita comprobaciones o descargas simultáneas. */
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private UpdatePrompt() {
    }

    /** Comprobación silenciosa al abrir: respeta el ajuste, el intervalo y la versión omitida. */
    public static void checkOnLaunch(@NonNull Activity activity) {
        AppSettings settings = new AppSettings(activity);
        UpdateInstaller.cleanup(activity.getApplicationContext());
        if (!settings.isUpdateAutoCheck()) return;
        long now = System.currentTimeMillis();
        if (now - settings.getUpdateLastCheck() < UpdateChecker.AUTO_INTERVAL_MS) return;
        if (!BUSY.compareAndSet(false, true)) return;
        EXECUTOR.execute(() -> {
            try {
                UpdateChecker.Release release = UpdateChecker.fetchLatest();
                settings.setUpdateLastCheck(System.currentTimeMillis());
                if (release == null || !UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)) return;
                if (release.version.equals(settings.getUpdateSkippedVersion())) return;
                ui(activity, () -> show(activity, release));
            } catch (Exception e) {
                // Sin red o GitHub no disponible: se reintenta en la próxima apertura.
                Log.i(TAG, "Comprobación de actualizaciones fallida: " + UpdateInstaller.describe(e));
            } finally {
                BUSY.set(false);
            }
        });
    }

    /** Búsqueda pedida por el usuario: siempre consulta y siempre responde algo. */
    public static void checkNow(@NonNull Activity activity) {
        if (!BUSY.compareAndSet(false, true)) return;
        Notice.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
        AppSettings settings = new AppSettings(activity);
        EXECUTOR.execute(() -> {
            try {
                UpdateChecker.Release release = UpdateChecker.fetchLatest();
                settings.setUpdateLastCheck(System.currentTimeMillis());
                if (release == null || !UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                    ui(activity, () -> Notice.makeText(activity,
                            activity.getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_LONG).show());
                    return;
                }
                ui(activity, () -> show(activity, release));
            } catch (Exception e) {
                ui(activity, () -> Notice.makeText(activity,
                        activity.getString(R.string.update_check_failed, UpdateInstaller.describe(e)),
                        Toast.LENGTH_LONG).show());
            } finally {
                BUSY.set(false);
            }
        });
    }

    /** Modal con la versión nueva, sus novedades y las acciones. */
    public static void show(@NonNull Activity activity, @NonNull UpdateChecker.Release release) {
        if (gone(activity)) return;
        Modals.Frame f = Modals.custom(activity, activity.getString(R.string.update_available_title, release.version));
        LinearLayout body = f.body();

        boolean installable = release.isInstallable();
        TextView intro = f.text(activity.getString(installable ? R.string.update_available_body
                : R.string.update_manual_body, BuildConfig.VERSION_NAME), 15, R.color.text);
        intro.setLineSpacing(f.dp(3), 1f);
        body.addView(intro);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (!release.notes.isEmpty()) {
            LinearLayout notesCol = new LinearLayout(activity);
            notesCol.setOrientation(LinearLayout.VERTICAL);
            notesCol.addView(f.text(activity.getString(R.string.update_notes_title), 15, R.color.accent));
            String notes = release.notes.length() > NOTES_MAX_CHARS
                    ? release.notes.substring(0, NOTES_MAX_CHARS) + "…" : release.notes;
            TextView notesView = f.text(notes, 13, R.color.text2);
            notesView.setLineSpacing(f.dp(2), 1f);
            ScrollView sv = new ScrollView(activity);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(notesView);
            notesCol.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, f.dp(150)));
            row.addView(notesCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        if (!installable) {
            ImageView qr = new ImageView(activity);
            qr.setImageBitmap(QrCodes.create(release.pageUrl, f.dp(150)));
            qr.setContentDescription(release.pageUrl);
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(f.dp(150), f.dp(150));
            qlp.setMarginStart(f.dp(16));
            qlp.gravity = Gravity.CENTER_VERTICAL;
            row.addView(qr, qlp);
        }
        if (row.getChildCount() > 0) {
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = f.dp(14);
            body.addView(row, rlp);
        }

        TextView status = f.text("", 14, R.color.accent);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = f.dp(12);
        status.setVisibility(android.view.View.GONE);
        body.addView(status, slp);

        AppSettings settings = new AppSettings(activity);
        Button skip = f.addStart(activity.getString(R.string.update_skip));
        skip.setOnClickListener(v -> {
            settings.setUpdateSkippedVersion(release.version);
            f.dismiss();
        });
        Button later = f.addEnd(activity.getString(installable ? R.string.update_later : R.string.close));
        later.setOnClickListener(v -> f.dismiss());
        Button update = null;
        if (installable) {
            update = f.addEnd(activity.getString(R.string.update_now));
            Button updateButton = update;
            update.setOnClickListener(v -> startInstall(activity, release, f, status, skip, updateButton));
        }
        f.show(installable && release.notes.isEmpty() ? 520 : 640);
        f.focus(update != null ? update : later);
    }

    private static void startInstall(@NonNull Activity activity, @NonNull UpdateChecker.Release release,
                                     @NonNull Modals.Frame f, @NonNull TextView status,
                                     @NonNull Button skip, @NonNull Button update) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            status.setVisibility(android.view.View.VISIBLE);
            status.setText(R.string.update_permission);
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception e) {
                // Sin esa pantalla de Ajustes: el instalador del sistema pedirá el permiso él mismo.
                Log.i(TAG, "Ajustes de fuentes desconocidas no disponibles: " + UpdateInstaller.describe(e));
                runInstall(activity, release, f, status, skip, update);
            }
            return;
        }
        runInstall(activity, release, f, status, skip, update);
    }

    private static void runInstall(@NonNull Activity activity, @NonNull UpdateChecker.Release release,
                                   @NonNull Modals.Frame f, @NonNull TextView status,
                                   @NonNull Button skip, @NonNull Button update) {
        if (!BUSY.compareAndSet(false, true)) return;
        update.setEnabled(false);
        skip.setEnabled(false);
        status.setVisibility(android.view.View.VISIBLE);
        status.setText(activity.getString(R.string.update_downloading, 0));
        UpdateInstaller.setStatusListener(message -> ui(activity, () ->
                Modals.message(activity, activity.getString(R.string.update_available_title, release.version),
                        activity.getString(R.string.update_error_install, message))));
        EXECUTOR.execute(() -> {
            try {
                File apk = UpdateInstaller.downloadAndVerify(activity.getApplicationContext(), release,
                        new UpdateInstaller.Progress() {
                            @Override
                            public void onDownload(int percent) {
                                ui(activity, () -> status.setText(
                                        activity.getString(R.string.update_downloading, Math.max(0, percent))));
                            }

                            @Override
                            public void onVerifying() {
                                ui(activity, () -> status.setText(R.string.update_verifying));
                            }
                        });
                ui(activity, () -> status.setText(R.string.update_installing));
                UpdateInstaller.install(activity.getApplicationContext(), apk);
                ui(activity, f::dismiss);
            } catch (UpdateInstaller.UpdateException e) {
                Log.w(TAG, "Actualización fallida (" + e.failure + "): " + e.getMessage(), e);
                String msg;
                switch (e.failure) {
                    case CHECKSUM:
                        msg = activity.getString(R.string.update_error_checksum);
                        break;
                    case SIGNATURE:
                        msg = activity.getString(R.string.update_error_signature);
                        break;
                    case DOWNLOAD:
                        msg = activity.getString(R.string.update_error_download, e.getMessage());
                        break;
                    default:
                        msg = activity.getString(R.string.update_error_install, e.getMessage());
                        break;
                }
                ui(activity, () -> {
                    status.setText(msg);
                    update.setEnabled(true);
                    skip.setEnabled(true);
                    f.focus(update);
                });
            } finally {
                BUSY.set(false);
            }
        });
    }

    private static void ui(@NonNull Activity activity, @NonNull Runnable r) {
        activity.runOnUiThread(() -> {
            if (!gone(activity)) r.run();
        });
    }

    private static boolean gone(@NonNull Activity activity) {
        return activity.isFinishing() || activity.isDestroyed();
    }
}
