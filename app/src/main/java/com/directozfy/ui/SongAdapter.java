package com.directozfy.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.directozfy.R;
import com.directozfy.model.Song;

import java.util.ArrayList;
import java.util.List;

public class SongAdapter extends RecyclerView.Adapter<SongAdapter.ViewHolder> {

    public interface OnSongClickListener {
        void onSongClick(int position);
    }

    public interface OnSongLongClickListener {
        void onSongLongClick(int position);
    }

    private final List<Song> songs = new ArrayList<>();
    private final OnSongClickListener listener;
    private OnSongLongClickListener longClickListener;
    private int playingPosition = -1;

    /**
     * Botón rápido de la fila, decidido por la pantalla: ⭐ por defecto; en Configuración se
     * elige otra acción del menú (salvo en "Canciones").
     */
    public interface QuickButton {
        /** Icono, color y descripción del botón rápido para esa canción. */
        void bind(@NonNull Song song, @NonNull ImageButton button);
        void onClick(@NonNull Song song, @NonNull ImageButton button);
    }

    private QuickButton quick;

    public void setQuickButton(QuickButton q) {
        this.quick = q;
    }

    /** Vuelve a pintar el botón rápido de las filas visibles, sin re-enlazarlas (no pierde el foco). */
    public void refreshButtons(@NonNull RecyclerView list) {
        if (quick == null) return;
        for (int i = 0; i < list.getChildCount(); i++) {
            RecyclerView.ViewHolder h = list.getChildViewHolder(list.getChildAt(i));
            if (!(h instanceof ViewHolder)) continue;
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= songs.size()) continue;
            quick.bind(songs.get(pos), ((ViewHolder) h).favorite);
        }
    }

    public SongAdapter(OnSongClickListener listener) {
        this.listener = listener;
    }

    public void setOnLongClickListener(OnSongLongClickListener l) {
        this.longClickListener = l;
    }

    public void setSongs(List<Song> newSongs) {
        songs.clear();
        if (newSongs != null) songs.addAll(newSongs);
        playingPosition = -1;
        notifyDataSetChanged();
    }

    public void updateSong(@NonNull Song updated) {
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).equals(updated)) {
                songs.set(i, updated);
                notifyItemChanged(i);
                return;
            }
        }
    }

    public void setPlayingPosition(int position) {
        if (playingPosition == position) {
            return;
        }
        int old = playingPosition;
        playingPosition = position;
        if (old >= 0 && old < songs.size()) notifyItemChanged(old);
        if (playingPosition >= 0 && playingPosition < songs.size()) notifyItemChanged(playingPosition);
    }

    public Song getSong(int position) {
        return songs.get(position);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_song, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Song song = songs.get(position);
        holder.index.setText(String.valueOf(position + 1));
        holder.title.setText(song.displayTitle());
        holder.subtitle.setText(song.displaySubtitle());
        holder.duration.setText(song.formatDuration());
        // Sin carátula conocida: usar la del propio archivo (MediaStore) si es contenido local.
        String art = song.artworkUrl;
        if (art == null && !song.isOnline() && "content".equals(song.uri.getScheme())) {
            art = song.uri.toString();
        }
        ThumbnailLoader.getInstance().load(
                holder.itemView.getContext(),
                holder.thumb,
                art,
                R.drawable.ic_music);
        if (quick != null) quick.bind(song, holder.favorite);
        holder.favorite.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos >= songs.size() || quick == null) return;
            // En sitio, sin re-enlazar la fila (se perdía el foco).
            quick.onClick(songs.get(pos), holder.favorite);
        });
        RowKeys.setRowSelected(holder.itemView, position == playingPosition, holder.favorite, holder.more);
        holder.more.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && longClickListener != null) {
                longClickListener.onSongLongClick(pos);
            }
        });
        RowKeys.bind(holder.itemView, holder.favorite, holder.more);
        TextScroll.bindRow(holder.itemView, holder.title, holder.subtitle);

        holder.itemView.setOnClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();

            if (adapterPosition == RecyclerView.NO_POSITION) {
                return;
            }

            listener.onSongClick(adapterPosition);
        });
        holder.itemView.setOnLongClickListener(v -> {
            int adapterPosition = holder.getBindingAdapterPosition();
            if (adapterPosition == RecyclerView.NO_POSITION) return false;
            if (longClickListener != null) {
                longClickListener.onSongLongClick(adapterPosition);
                return true;
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return songs.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView index;
        final ImageView thumb;
        final TextView title;
        final TextView subtitle;
        final TextView duration;
        final ImageButton favorite;
        final ImageButton more;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            index = itemView.findViewById(R.id.row_index);
            thumb = itemView.findViewById(R.id.song_thumb);
            title = itemView.findViewById(R.id.song_title);
            subtitle = itemView.findViewById(R.id.song_subtitle);
            duration = itemView.findViewById(R.id.song_duration);
            favorite = itemView.findViewById(R.id.song_favorite);
            more = itemView.findViewById(R.id.song_more);
        }
    }
}
