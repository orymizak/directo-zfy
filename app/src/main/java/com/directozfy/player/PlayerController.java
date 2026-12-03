package com.directozfy.player;

import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.directozfy.model.Song;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;

/**
 * Puente entre la Activity y MusicService.
 * La Activity no toca ExoPlayer directamente: pide al MediaController
 * que reproduzca la cola, pause, avance o retroceda.
 */
public class PlayerController {

    public interface Listener {
        void onStateChanged(boolean isPlaying, @Nullable Song current, long positionMs, long durationMs);
        void onError(String message);
    }

    private final Context context;
    private final Listener listener;
    private ListenableFuture<MediaController> controllerFuture;
    private MediaController controller;
    private List<Song> queue = new ArrayList<>();

    public PlayerController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void connect() {
        SessionToken token = new SessionToken(
                context, new ComponentName(context, MusicService.class));
        controllerFuture = new MediaController.Builder(context, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
                controller.addListener(new Player.Listener() {
                    @Override
                    public void onPlaybackStateChanged(int state) {
                        notifyState();
                    }

                    @Override
                    public void onIsPlayingChanged(boolean isPlaying) {
                        notifyState();
                    }

                    @Override
                    public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
                        notifyState();
                    }

                    @Override
                    public void onPlayerError(PlaybackException error) {
                        String detail = error.getMessage();
                        listener.onError("No se pudo reproducir"
                                + (detail != null && !detail.isEmpty() ? ": " + detail : ""));
                        notifyState();
                    }
                });
                restoreQueueFromSession();
                notifyState();
            } catch (Exception e) {
                listener.onError("No se pudo conectar al reproductor: " + e.getMessage());
            }
        }, ContextCompat.getMainExecutor(context));
    }

    /**
     * Si la actividad se recreó (cambio de idioma, volver a la app) la reproducción sigue
     * en el servicio pero la cola local está vacía: se reconstruye desde los MediaItem.
     */
    private void restoreQueueFromSession() {
        if (controller == null || !queue.isEmpty()) return;
        int count = controller.getMediaItemCount();
        for (int i = 0; i < count; i++) {
            MediaItem item = controller.getMediaItemAt(i);
            MediaMetadata md = item.mediaMetadata;
            Uri uri = item.localConfiguration != null ? item.localConfiguration.uri : Uri.EMPTY;
            boolean remote = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
            long id;
            try {
                id = Long.parseLong(item.mediaId);
            } catch (NumberFormatException e) {
                id = uri.hashCode();
            }
            queue.add(new Song(id,
                    md.title == null ? null : md.title.toString(),
                    md.artist == null ? null : md.artist.toString(),
                    md.albumTitle == null ? null : md.albumTitle.toString(),
                    0L, uri, remote ? "online" : "local",
                    md.artworkUri == null ? null : md.artworkUri.toString()));
        }
    }

    public void disconnect() {
        if (controller != null) {
            controller.release();
            controller = null;
        }
        if (controllerFuture != null) {
            controllerFuture.cancel(true);
            controllerFuture = null;
        }
    }

    public boolean isConnected() {
        return controller != null;
    }

    /** ¿Terminó la reproducción (no queda nada por delante)? Una pausa voluntaria no cuenta. */
    public boolean isEnded() {
        return controller != null && controller.getPlaybackState() == androidx.media3.common.Player.STATE_ENDED;
    }

    public boolean isPlaying() {
        return controller != null && controller.isPlaying();
    }

    /** Reproduce la lista desde la posición indicada. */
    public void playQueue(List<Song> songs, int startIndex) {
        if (controller == null || songs == null || songs.isEmpty()) return;
        int safeIndex = Math.max(0, Math.min(startIndex, songs.size() - 1));
        queue = new ArrayList<>(songs);
        List<MediaItem> items = new ArrayList<>(songs.size());
        for (Song song : songs) {
            items.add(buildMediaItem(song));
        }
        controller.setMediaItems(items, safeIndex, 0);
        controller.prepare();
        controller.play();
    }

    /** Actualiza los datos mostrados en cola si una canción fue enriquecida en segundo plano. */
    public void updateSongMetadata(@NonNull Song updated) {
        for (int i = 0; i < queue.size(); i++) {
            Song existing = queue.get(i);
            if (existing.equals(updated)) {
                queue.set(i, updated);
                if (controller != null && i < controller.getMediaItemCount()
                        && i == controller.getCurrentMediaItemIndex()) {
                    notifyState();
                }
            }
        }
    }

    @NonNull
    private static MediaItem buildMediaItem(@NonNull Song song) {
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
                .setAlbumTitle(song.album);
        if (song.artworkUrl != null && !song.artworkUrl.isEmpty()) {
            try {
                meta.setArtworkUri(Uri.parse(song.artworkUrl));
            } catch (Exception ignored) {
                // Ignorar URI de portada inválida.
            }
        }
        return new MediaItem.Builder()
                .setUri(song.uri)
                .setMediaId(String.valueOf(song.id))
                .setMediaMetadata(meta.build())
                .build();
    }

    public void togglePlayPause() {
        if (controller == null) return;
        if (controller.isPlaying()) {
            controller.pause();
        } else {
            controller.play();
        }
    }

    public void pause() {
        if (controller != null) controller.pause();
    }

    /** Volumen de la reproducción (0–1), p. ej. para el fundido del temporizador. */
    public void setVolume(float volume) {
        if (controller != null) controller.setVolume(Math.max(0f, Math.min(1f, volume)));
    }

    /** Cierra la reproducción: detiene y vacía la cola. */
    public void stopAndClear() {
        if (controller == null) return;
        controller.stop();
        controller.clearMediaItems();
        queue.clear();
        notifyState();
    }

    public int getQueueSize() {
        return queue.size();
    }

    /** Inserta la canción justo después de la actual (o la reproduce si no hay cola). */
    public void playNext(@NonNull Song song) {
        if (controller == null) return;
        if (queue.isEmpty() || controller.getMediaItemCount() == 0) {
            playQueue(java.util.Collections.singletonList(song), 0);
            return;
        }
        int at = Math.min(controller.getCurrentMediaItemIndex() + 1, queue.size());
        queue.add(at, song);
        controller.addMediaItem(at, buildMediaItem(song));
    }

    /** Añade la canción al final de la cola (o la reproduce si no hay cola). */
    public void addToQueue(@NonNull Song song) {
        if (controller == null) return;
        if (queue.isEmpty() || controller.getMediaItemCount() == 0) {
            playQueue(java.util.Collections.singletonList(song), 0);
            return;
        }
        queue.add(song);
        controller.addMediaItem(buildMediaItem(song));
    }

    /** Prepara una cola guardada sin empezar a reproducir. */
    public void restoreQueue(@NonNull List<Song> songs, int index, long positionMs) {
        if (controller == null || songs.isEmpty()) return;
        int safe = Math.max(0, Math.min(index, songs.size() - 1));
        queue = new ArrayList<>(songs);
        List<MediaItem> items = new ArrayList<>(songs.size());
        for (Song s : songs) items.add(buildMediaItem(s));
        controller.setMediaItems(items, safe, Math.max(0L, positionMs));
        controller.prepare();
        notifyState();
    }

    public void next() {
        if (controller != null && controller.hasNextMediaItem()) {
            controller.seekToNextMediaItem();
        }
    }

    /** Salta a la posición indicada de la cola actual. */
    public void seekToQueueIndex(int index) {
        if (controller == null) return;
        if (index < 0 || index >= controller.getMediaItemCount()) return;
        controller.seekTo(index, 0);
        controller.play();
    }

    public void previous() {
        if (controller != null && controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem();
        }
    }

    public void seekTo(long positionMs) {
        if (controller != null) {
            controller.seekTo(positionMs);
        }
    }

    /** Avanza/retrocede 10 segundos. */
    public void seekRelative(long deltaMs) {
        if (controller != null) {
            long pos = controller.getCurrentPosition() + deltaMs;
            long dur = controller.getDuration();
            if (dur > 0) pos = Math.min(pos, dur);
            controller.seekTo(Math.max(0, pos));
        }
    }

    /** Alterna entre los modos de repetición: OFF → ALL → ONE → OFF. */
    public int toggleRepeatMode() {
        if (controller == null) return Player.REPEAT_MODE_OFF;
        int current = controller.getRepeatMode();
        int next;
        switch (current) {
            case Player.REPEAT_MODE_OFF:
                next = Player.REPEAT_MODE_ALL;
                break;
            case Player.REPEAT_MODE_ALL:
                next = Player.REPEAT_MODE_ONE;
                break;
            default:
                next = Player.REPEAT_MODE_OFF;
                break;
        }
        controller.setRepeatMode(next);
        return next;
    }

    public int getRepeatMode() {
        return controller != null ? controller.getRepeatMode() : Player.REPEAT_MODE_OFF;
    }

    /** Alterna el modo aleatorio. */
    public boolean toggleShuffle() {
        if (controller == null) return false;
        boolean next = !controller.getShuffleModeEnabled();
        controller.setShuffleModeEnabled(next);
        return next;
    }

    public boolean isShuffleEnabled() {
        return controller != null && controller.getShuffleModeEnabled();
    }

    /** Devuelve la cola actual. */
    @NonNull
    public List<Song> getQueue() {
        return new ArrayList<>(queue);
    }

    public int getQueuePosition() {
        return controller != null ? controller.getCurrentMediaItemIndex() : -1;
    }

    public void notifyState() {
        if (controller == null) {
            listener.onStateChanged(false, null, 0, 0);
            return;
        }
        Song current = null;
        int index = controller.getCurrentMediaItemIndex();
        if (index >= 0 && index < queue.size()) {
            current = queue.get(index);
        }
        long duration = controller.getDuration();
        if (duration < 0) duration = current != null ? current.durationMs : 0;
        listener.onStateChanged(controller.isPlaying(), current,
                controller.getCurrentPosition(), duration);
    }

    @Nullable
    public Uri getCurrentUri() {
        if (controller == null) return null;
        int index = controller.getCurrentMediaItemIndex();
        if (index >= 0 && index < queue.size()) return queue.get(index).uri;
        return null;
    }

    @Nullable
    public Song getCurrentSong() {
        if (controller == null) return null;
        int index = controller.getCurrentMediaItemIndex();
        if (index >= 0 && index < queue.size()) return queue.get(index);
        return null;
    }

    /** La canción que sonará después (respeta aleatorio y repetir), o null. */
    @Nullable
    public Song getNextSong() {
        if (controller == null) return null;
        int next = controller.getNextMediaItemIndex();
        if (next < 0 || next >= queue.size() || next == controller.getCurrentMediaItemIndex()) return null;
        return queue.get(next);
    }

    public long getCurrentPositionMs() {
        return controller != null ? controller.getCurrentPosition() : 0L;
    }

    public long getDurationMs() {
        if (controller == null) return 0L;
        long d = controller.getDuration();
        return d < 0 ? 0L : d;
    }
}
