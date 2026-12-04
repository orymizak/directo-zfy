package com.directozfy.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.directozfy.R;
import com.directozfy.data.PlaylistManager;

import java.util.ArrayList;
import java.util.List;

/** Lista de playlists ("Nueva playlist" es un botón junto a la lupa). */
public class PlaylistAdapter extends RecyclerView.Adapter<PlaylistAdapter.ViewHolder> {

    public interface Listener {
        void onPlaylistClick(@NonNull PlaylistManager.Playlist playlist);
        void onPlaylistLongClick(@NonNull PlaylistManager.Playlist playlist);
        /** ▶: reproduce la playlist desde el principio y abre el reproductor. */
        void onPlay(@NonNull PlaylistManager.Playlist playlist);
        /** ⬇: visibilidad, icono y color (verde si ya está toda descargada). */
        void bindDownload(@NonNull PlaylistManager.Playlist playlist, @NonNull ImageButton button);
        void onDownload(@NonNull PlaylistManager.Playlist playlist, @NonNull ImageButton button);
    }

    /** Vuelve a pintar ⬇ de las filas visibles, sin re-enlazarlas (no pierde el foco). */
    public void refreshButtons(@NonNull RecyclerView list) {
        for (int i = 0; i < list.getChildCount(); i++) {
            RecyclerView.ViewHolder h = list.getChildViewHolder(list.getChildAt(i));
            if (!(h instanceof ViewHolder)) continue;
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= items.size()) continue;
            listener.bindDownload(items.get(pos), ((ViewHolder) h).download);
        }
    }

    private final List<PlaylistManager.Playlist> items = new ArrayList<>();
    private final Listener listener;

    public PlaylistAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void setPlaylists(@NonNull List<PlaylistManager.Playlist> playlists) {
        items.clear();
        items.addAll(playlists);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_album, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder h, int position) {
        TextScroll.bindRow(h.itemView, h.title, h.subtitle);
        PlaylistManager.Playlist p = items.get(position);
        h.index.setText(String.valueOf(position + 1));
        h.title.setText(p.name);
        // Playlist de Spotify aún sin abrir: el número que da la cuenta.
        int count = p.entries.isEmpty() && p.remoteLength > 0 ? p.remoteLength : p.entries.size();
        h.subtitle.setText(count == 1
                ? h.itemView.getContext().getString(R.string.count_one_song)
                : h.itemView.getContext().getString(R.string.playlist_songs_count, count));
        h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ThumbnailLoader.getInstance().load(h.itemView.getContext(), h.thumb,
                p.firstThumbnail(), R.drawable.ic_album_art);
        h.itemView.setOnClickListener(v -> listener.onPlaylistClick(p));
        h.itemView.setOnLongClickListener(v -> {
            listener.onPlaylistLongClick(p);
            return true;
        });
        // Playlist vacía: sin ▶ ni ⬇ (no harían nada).
        boolean any = !p.entries.isEmpty() || p.remoteLength > 0;
        h.play.setVisibility(any ? View.VISIBLE : View.GONE);
        if (any) listener.bindDownload(p, h.download);
        else h.download.setVisibility(View.GONE);
        h.play.setOnClickListener(v -> listener.onPlay(p));
        h.download.setOnClickListener(v -> listener.onDownload(p, h.download));
        RowKeys.bind(h.itemView, h.play, h.download);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView index;
        final ImageView thumb;
        final TextView title;
        final TextView subtitle;
        final ImageButton play;
        final ImageButton download;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            index = itemView.findViewById(R.id.row_index);
            thumb = itemView.findViewById(R.id.album_thumb);
            title = itemView.findViewById(R.id.album_title);
            subtitle = itemView.findViewById(R.id.album_subtitle);
            play = itemView.findViewById(R.id.playlist_play);
            download = itemView.findViewById(R.id.playlist_download);
        }
    }
}
