package com.directozfy.core.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/**
 * Cola de descargas del proceso (no de la actividad) y descarga de un stream a archivo, con pausa,
 * reanudación (Range) y cancelación. Dos descargas a la vez como máximo. La carpeta destino, las
 * etiquetas y la biblioteca son de cada app.
 *
 * <p>La cola es del proceso porque antes era de MainActivity y se apagaba con shutdownNow() al
 * recrearla: las tareas en espera se descartaban sin llamar a {@link #end} y la descarga quedaba
 * "en curso" para siempre.
 */
public final class DownloadQueue {

    private static final int BUFFER_SIZE = 8192;
    private static final int CONNECT_TIMEOUT = 15_000;
    private static final int READ_TIMEOUT = 60_000;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    /** Mensaje de error que indica que la descarga se canceló (no es un fallo). */
    public static final String CANCELLED = "__cancelled__";

    /** Estado de una descarga, para el gestor de descargas en curso. */
    public static final class Active {
        @NonNull public final String key;
        @NonNull public final String title;
        public volatile int percent = -2; // -2 = en espera, -1 = preparando (extrayendo la fuente)
        /** Pausada desde el gestor: la conexión se cierra y se retoma con Range al reanudar. */
        public volatile boolean paused = false;
        /** Cancelada desde el gestor: se borra lo descargado y no se guarda nada. */
        public volatile boolean cancelled = false;
        /** La tarea ya empezó (salió de la cola de espera). */
        volatile boolean started = false;

        Active(@NonNull String key, @NonNull String title) {
            this.key = key;
            this.title = title;
        }
    }

    /** La descarga se canceló desde el gestor. */
    public static final class Cancelled extends IOException {
        Cancelled() {
            super(CANCELLED);
        }
    }

    private static final Map<String, Active> ACTIVE = new LinkedHashMap<>();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "directo-zfy-download");
        t.setDaemon(true);
        return t;
    });
    private static volatile Runnable onEnd = () -> { };

    private DownloadQueue() {
    }

    /** Se llama al terminar cualquier descarga (la app invalida su caché de \"ya descargadas\"). */
    public static void setOnEnd(@NonNull Runnable r) {
        onEnd = r;
    }

    /** Encola una tarea de descarga (ver {@link #begin}/{@link #claim}/{@link #end}). */
    public static void execute(@NonNull Runnable task) {
        EXECUTOR.execute(task);
    }

    /** Registra una descarga; devuelve null si esa clave ya se está descargando. */
    @Nullable
    public static synchronized Active begin(@NonNull String key, @NonNull String title) {
        if (ACTIVE.containsKey(key)) return null;
        Active a = new Active(key, title);
        ACTIVE.put(key, a);
        return a;
    }

    /**
     * La tarea empieza: false si mientras esperaba se canceló (o la quitaron), y entonces no
     * debe hacer nada.
     */
    public static synchronized boolean claim(@NonNull Active a) {
        if (ACTIVE.get(a.key) != a || a.cancelled) {
            if (ACTIVE.get(a.key) == a) ACTIVE.remove(a.key);
            return false;
        }
        a.started = true;
        a.percent = -1;
        return true;
    }

    public static synchronized boolean isActive(@NonNull String key) {
        return ACTIVE.containsKey(key);
    }

    public static synchronized int activeCount() {
        return ACTIVE.size();
    }

    public static synchronized void setPercent(@NonNull String key, int percent) {
        Active a = ACTIVE.get(key);
        if (a != null) a.percent = percent;
    }

    /** Pausa o reanuda; devuelve el estado nuevo (true = en pausa). */
    public static synchronized boolean togglePause(@NonNull String key) {
        Active a = ACTIVE.get(key);
        if (a == null) return false;
        a.paused = !a.paused;
        return a.paused;
    }

    /** Cancela; si aún estaba en espera, sale ya de la lista (su tarea no hará nada). */
    public static synchronized void cancel(@NonNull String key) {
        Active a = ACTIVE.get(key);
        if (a == null) return;
        a.cancelled = true;
        if (!a.started) ACTIVE.remove(key);
    }

    public static synchronized boolean isCancelled(@NonNull String key) {
        Active a = ACTIVE.get(key);
        return a != null && a.cancelled;
    }

    @Nullable
    public static synchronized Active get(@Nullable String key) {
        return key == null ? null : ACTIVE.get(key);
    }

    /** Fin de la descarga: solo quita la entrada si sigue siendo esa misma. */
    public static void end(@NonNull Active a) {
        synchronized (DownloadQueue.class) {
            if (ACTIVE.get(a.key) == a) ACTIVE.remove(a.key);
        }
        onEnd.run();
    }

    @NonNull
    public static synchronized List<Active> getActive() {
        return new ArrayList<>(ACTIVE.values());
    }

    /** Espera mientras esté en pausa; lanza {@link Cancelled} si se cancela. */
    private static void waitWhilePaused(@Nullable Active a) throws Cancelled {
        if (a == null) return;
        while (a.paused && !a.cancelled) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancelled();
            }
        }
        if (a.cancelled) throw new Cancelled();
    }

    /**
     * Descarga {@code streamUrl} a {@code partial}. Una pausa cierra la conexión (si no, el servidor
     * la cortaría) y al reanudar se pide el resto con Range; si el servidor no admite Range, se
     * vuelve a empezar desde cero. Bloquea: llamar desde la cola.
     *
     * @param state      la descarga registrada con {@link #begin}, o null si no se gestiona
     * @param onProgress porcentaje 0-100 (solo cuando cambia)
     * @throws Cancelled si se canceló
     * @throws IOException "HTTP &lt;código&gt;" si el servidor no responde 200/206, o fallo de red/disco
     */
    public static void downloadStream(@NonNull String streamUrl, @NonNull File partial,
                                      @Nullable Active state, @NonNull IntConsumer onProgress)
            throws IOException {
        HttpURLConnection conn = null;
        try {
            long total = -1;
            long downloaded = 0;
            int lastPercent = -1;
            while (true) {
                waitWhilePaused(state);
                conn = (HttpURLConnection) new URL(streamUrl).openConnection();
                conn.setConnectTimeout(CONNECT_TIMEOUT);
                conn.setReadTimeout(READ_TIMEOUT);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                if (downloaded > 0) conn.setRequestProperty("Range", "bytes=" + downloaded + "-");
                conn.connect();

                int code = conn.getResponseCode();
                if (code != 200 && code != 206) {
                    throw new IOException("HTTP " + code);
                }
                if (downloaded > 0 && code == 200) downloaded = 0; // sin Range: desde el principio
                long length = conn.getContentLength();
                if (total < 0 && length > 0) total = downloaded + length;

                boolean pausedNow = false;
                try (InputStream in = new BufferedInputStream(conn.getInputStream(), BUFFER_SIZE);
                     OutputStream out = new FileOutputStream(partial, downloaded > 0)) {
                    byte[] buf = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        if (state != null && state.cancelled) throw new Cancelled();
                        out.write(buf, 0, read);
                        downloaded += read;
                        if (total > 0) {
                            int percent = (int) (downloaded * 100 / total);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                onProgress.accept(percent);
                            }
                        }
                        if (state != null && state.paused) {
                            pausedNow = true;
                            break;
                        }
                    }
                }
                conn.disconnect();
                conn = null;
                if (!pausedNow) break;
            }
            if (state != null && state.cancelled) throw new Cancelled();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
