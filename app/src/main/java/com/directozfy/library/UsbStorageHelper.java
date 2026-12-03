package com.directozfy.library;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Detección segura de unidades USB y almacenamiento externo removible montado,
 * sin confundirlo con el almacenamiento interno o emulado.
 */
public final class UsbStorageHelper {

    private UsbStorageHelper() {
    }

    /** Devuelve true si existe al menos una unidad removible no emulada montada. */
    public static boolean hasMountedRemovableStorage(@NonNull Context context) {
        return !getMountedRemovableVolumes(context).isEmpty();
    }

    /** Lista los volúmenes externos removibles actualmente montados. */
    @NonNull
    public static List<StorageVolume> getMountedRemovableVolumes(@NonNull Context context) {
        List<StorageVolume> result = new ArrayList<>();
        StorageManager storageManager =
                (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
        if (storageManager == null) {
            return result;
        }
        try {
            List<StorageVolume> volumes = storageManager.getStorageVolumes();
            if (volumes == null) {
                return result;
            }
            for (StorageVolume volume : volumes) {
                if (volume != null && isMountedRemovableVolume(
                        volume.isRemovable(), volume.isEmulated(), volume.getState())) {
                    result.add(volume);
                }
            }
        } catch (RuntimeException ignored) {
            // Algunos dispositivos pueden lanzar excepciones internas al consultar volúmenes en transición.
        }
        return result;
    }

    /** Regla pura y verificable para distinguir almacenamiento removible montado de almacenamiento interno/emulado. */
    public static boolean isMountedRemovableVolume(boolean removable,
                                                   boolean emulated,
                                                   @Nullable String state) {
        if (!removable || emulated || state == null) {
            return false;
        }
        return Environment.MEDIA_MOUNTED.equals(state)
                || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state);
    }

    /**
     * Construye un Intent seguro para abrir el selector SAF únicamente si hay una unidad
     * removible montada y existe una actividad que resuelva el selector en el dispositivo.
     */
    @Nullable
    public static Intent createOpenDocumentTreeIntent(@NonNull Context context) {
        List<StorageVolume> volumes = getMountedRemovableVolumes(context);
        if (volumes.isEmpty()) {
            return null;
        }

        Intent intent = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                intent = volumes.get(0).createOpenDocumentTreeIntent();
            } catch (RuntimeException ignored) {
                intent = null;
            }
        }
        if (intent == null) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);

        if (intent.resolveActivity(context.getPackageManager()) == null) {
            return null;
        }
        return intent;
    }

    /** Comprueba si la aplicación conserva permiso persistente de lectura sobre el árbol SAF. */
    public static boolean hasPersistedReadPermission(@NonNull Context context, @Nullable Uri treeUri) {
        if (treeUri == null) {
            return false;
        }
        try {
            ContentResolver resolver = context.getContentResolver();
            List<UriPermission> permissions = resolver.getPersistedUriPermissions();
            for (UriPermission perm : permissions) {
                if (perm != null && treeUri.equals(perm.getUri()) && perm.isReadPermission()) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
    }
}
