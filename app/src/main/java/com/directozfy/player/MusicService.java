package com.directozfy.player;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.OptIn;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import com.directozfy.settings.AppSettings;

/**
 * Servicio de reproducción con Media3.
 * Mantiene el ExoPlayer vivo fuera de la Activity: al salir a la
 * pantalla principal del TV, la música sigue sonando y la notificación
 * de "reproduciendo" la gestiona MediaSessionService.
 *
 * Transición suave (Configuración › Reproductor, desactivada por defecto): en los últimos N s
 * de una canción el volumen baja hasta 0 y la siguiente entra subiendo en N/2 s. Es un fundido
 * de salida + entrada con un solo reproductor (las canciones no se solapan: un fundido cruzado
 * real necesitaría dos reproductores).
 */
public class MusicService extends MediaSessionService {

    private static final String STREAM_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private static final long FADE_TICK_MS = 100L;

    private MediaSession mediaSession;
    @Nullable private ExoPlayer exo;
    @Nullable private AppSettings settings;
    private final Handler fadeHandler = new Handler(Looper.getMainLooper());
    /** El volumen lo está moviendo el fundido (para devolverlo a 1 al salir de él). */
    private boolean fading = false;
    /** Momento (uptime) en que empezó la canción actual tras un cambio automático; 0 = no entra con fundido. */
    private long fadeInStart = 0L;

    private final Runnable fadeTick = new Runnable() {
        @Override
        public void run() {
            applyFade();
            fadeHandler.postDelayed(this, FADE_TICK_MS);
        }
    };

    @OptIn(markerClass = UnstableApi.class)
    @Override
    public void onCreate() {
        super.onCreate();
        settings = new AppSettings(this);

        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent(STREAM_USER_AGENT)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(15_000);

        DefaultDataSource.Factory dataSourceFactory =
                new DefaultDataSource.Factory(this, httpFactory);

        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build();

        ExoPlayer player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                .setAudioAttributes(audioAttributes, true)
                .build();
        exo = player;
        player.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
                // Solo al pasar sola a la siguiente (no al elegir otra o al buscar): entra subiendo.
                boolean auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                        || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
                fadeInStart = auto && fadeSeconds() > 0 ? android.os.SystemClock.uptimeMillis() : 0L;
                if (!auto) restoreVolume();
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                fadeHandler.removeCallbacks(fadeTick);
                if (isPlaying) fadeHandler.post(fadeTick);
            }
        });

        mediaSession = new MediaSession.Builder(this, player)
                .setId("directo-zfy")
                .build();
    }

    private int fadeSeconds() {
        return settings == null ? 0 : settings.getCrossfadeSeconds();
    }

    /** Volumen según la posición: baja al final (si hay siguiente) y sube al empezar. */
    private void applyFade() {
        ExoPlayer p = exo;
        if (p == null) return;
        int secs = fadeSeconds();
        if (secs <= 0) {
            restoreVolume();
            return;
        }
        float target = 1f;
        long fadeOutMs = secs * 1000L;
        long dur = p.getDuration();
        long pos = p.getCurrentPosition();
        boolean hasNext = p.hasNextMediaItem() || p.getRepeatMode() == Player.REPEAT_MODE_ONE;
        // Canciones cortas: el fundido nunca ocupa más de un tercio de la canción.
        if (dur != C.TIME_UNSET && dur > 0) fadeOutMs = Math.min(fadeOutMs, dur / 3);
        if (hasNext && dur != C.TIME_UNSET && dur > 0 && fadeOutMs > 0) {
            long left = dur - pos;
            if (left < fadeOutMs) target = Math.min(target, Math.max(0f, left / (float) fadeOutMs));
        }
        if (fadeInStart > 0) {
            long fadeInMs = Math.max(1000L, secs * 500L);
            long since = android.os.SystemClock.uptimeMillis() - fadeInStart;
            if (since < fadeInMs) target = Math.min(target, since / (float) fadeInMs);
            else fadeInStart = 0L;
        }
        if (target < 0.999f) {
            fading = true;
            // Curva cuadrática: suena más natural que una recta.
            p.setVolume(target * target);
        } else {
            restoreVolume();
        }
    }

    /** Fuera del fundido: volumen normal (solo si lo había cambiado el fundido). */
    private void restoreVolume() {
        if (!fading) return;
        fading = false;
        if (exo != null) exo.setVolume(1f);
    }

    @Nullable
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
        return mediaSession;
    }

    @Override
    public void onDestroy() {
        fadeHandler.removeCallbacks(fadeTick);
        exo = null;
        if (mediaSession != null) {
            mediaSession.getPlayer().release();
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }
}
